package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads and writes the quiz tables from V16.
 *
 * <p>Which quizzes a viewer may see is decided in the one query that lists
 * them, as for people: the service's own quizzes for everybody, the viewer's
 * own, and, when the viewer may reach other people, those of authors who are
 * not hidden, whose profile others may see (not "only me"), and with no block
 * either way. Takers and the average leave out the author's own go.
 */
@Repository
public class QuizStore {

    /** One question as stored; {@code correct} indexes {@code options}. */
    public record Question(String text, List<String> options, int correct) {
    }

    /** How hard a quiz is, as its author or its players say. */
    public enum Difficulty { EASY, MEDIUM, HARD }

    /** How the quizzes of a list are ordered, within one language: see {@link QuizStore#visible}. */
    public enum Sort {
        /** The service's own first, then the most taken: the order before #151. */
        DEFAULT,
        /** Best rated first, by an average pulled towards {@link #PRIOR_STARS} while few have rated. */
        TOP,
        /** Most taken first. */
        POPULAR,
        /** Newest first. */
        NEW
    }

    /** The average a quiz starts from, and how many ratings that is worth, for {@link Sort#TOP}. */
    static final double PRIOR_STARS = 3.5;
    static final int PRIOR_WEIGHT = 5;
    /** Players' verdicts it takes before the apps show them. */
    static final int VERDICT_MIN = 3;
    /** A quiz this badly rated by this many is hidden from everybody but its author. */
    static final int LOW_RATING_MIN = 10;
    static final double LOW_RATING_STARS = 1.5;
    /** Fewer questions left showing than this, and the quiz is hidden too. */
    static final int SHOWN_MIN = 3;

    /**
     * A quiz as a viewer sees it in a list: who wrote it (null for the
     * service's own), how people did and rated it, and how the viewer did.
     *
     * @param titleId          the local title, when the catalogue has it
     * @param questions        the questions showing (flagged ones hidden)
     * @param playerDifficulty what most players said, once {@link #VERDICT_MIN} have
     * @param upToSeason       a series quiz about seasons 1 to this; null for all
     * @param ahead            the viewer tracks the title and has not watched as far as the quiz goes
     * @param hidden           hidden by players' flags or ratings (only its author still sees it)
     */
    public record Summary(long id, Long authorId, String authorHandle, String authorName, TitleType titleType,
                          long tmdbId, String titleName, Long titleId, int questions, int takers,
                          Double averageScore, Integer yourScore, Integer yourTotal, Instant createdAt,
                          Difficulty difficulty, Integer upToSeason, int ratings, Double averageStars,
                          Difficulty playerDifficulty, Integer yourStars, Difficulty yourDifficulty,
                          boolean ahead, boolean hidden, Instant updatedAt) {

        public boolean official() {
            return authorId == null;
        }
    }

    // Columns are named so the outer query can filter and sort on them.
    private static final String SUMMARY = """
            SELECT * FROM (
            SELECT q.id, q.author_id, p.handle, p.name, q.title_type, q.tmdb_id, q.title_name, q.language,
                   t.id AS title_id,
                   qc.shown, att.n AS takers, att.avg AS average_score,
                   mine.score AS your_score, mine.total AS your_total, q.created_at, q.updated_at,
                   q.difficulty, q.up_to_season, rs.n AS ratings, rs.avg AS average_stars,
                   CASE WHEN pd.n >= :verdictMin THEN pd.d END AS player_difficulty,
                   my.stars AS your_stars, my.difficulty AS your_difficulty,
                   (q.hidden_at IS NOT NULL OR qc.shown < :shownMin
                    OR (rs.n >= :lowRatingMin AND rs.avg <= :lowRatingStars)) AS hidden,
                   (t.id IS NOT NULL AND EXISTS (
                       SELECT 1 FROM watchlist_item wi
                       WHERE wi.user_id = :viewer AND wi.title_id = t.id AND wi.status <> 'COMPLETED'
                         AND (q.title_type = 'MOVIE' OR EXISTS (
                             SELECT 1 FROM episode e
                             WHERE e.title_id = t.id AND e.season_number >= 1
                               AND (q.up_to_season IS NULL OR e.season_number <= q.up_to_season)
                               AND e.air_date <= current_date
                               AND NOT EXISTS (SELECT 1 FROM episode_watch w
                                               WHERE w.user_id = :viewer AND w.episode_id = e.id))))) AS ahead
            FROM quiz q
            LEFT JOIN social_profile p ON p.user_id = q.author_id
            LEFT JOIN social_sanction s ON s.user_id = q.author_id
            LEFT JOIN quiz_attempt mine ON mine.quiz_id = q.id AND mine.user_id = :viewer
            LEFT JOIN quiz_rating my ON my.quiz_id = q.id AND my.user_id = :viewer
            LEFT JOIN title t ON t.tmdb_id = q.tmdb_id AND t.title_type = q.title_type
            CROSS JOIN LATERAL (SELECT count(*) FILTER (WHERE qq.hidden_at IS NULL) AS shown
                                FROM quiz_question qq WHERE qq.quiz_id = q.id) qc
            CROSS JOIN LATERAL (SELECT count(*) AS n, avg(a.score::float8 / a.total) AS avg
                                FROM quiz_attempt a
                                WHERE a.quiz_id = q.id AND a.user_id IS DISTINCT FROM q.author_id) att
            CROSS JOIN LATERAL (SELECT count(r.stars) AS n, avg(r.stars)::float8 AS avg
                                FROM quiz_rating r
                                WHERE r.quiz_id = q.id AND r.user_id IS DISTINCT FROM q.author_id) rs
            LEFT JOIN LATERAL (SELECT r.difficulty AS d, sum(count(*)) OVER () AS n
                               FROM quiz_rating r
                               WHERE r.quiz_id = q.id AND r.difficulty IS NOT NULL
                                 AND r.user_id IS DISTINCT FROM q.author_id
                               GROUP BY r.difficulty
                               ORDER BY count(*) DESC, (r.difficulty = 'MEDIUM') DESC, r.difficulty
                               LIMIT 1) pd ON true
            WHERE q.removed_at IS NULL
              AND (q.author_id IS NULL
                   OR (p.user_id IS NOT NULL
                       AND (q.author_id = :viewer
                            OR (:others AND s.hidden_at IS NULL AND p.visibility <> 'ONLY_ME'
                                AND NOT EXISTS (SELECT 1 FROM user_block b
                                                WHERE (b.blocker_id = :viewer AND b.blocked_id = q.author_id)
                                                   OR (b.blocker_id = q.author_id AND b.blocked_id = :viewer))))))
            ) x
            WHERE (NOT x.hidden OR x.author_id = :viewer)
            """;

    private static final RowMapper<Summary> ROW = (rs, row) -> new Summary(
            rs.getLong("id"),
            (Long) rs.getObject("author_id"),
            rs.getString("handle"),
            rs.getString("name"),
            TitleType.valueOf(rs.getString("title_type")),
            rs.getLong("tmdb_id"),
            rs.getString("title_name"),
            (Long) rs.getObject("title_id"),
            rs.getInt("shown"),
            rs.getInt("takers"),
            (Double) rs.getObject("average_score"),
            (Integer) rs.getObject("your_score"),
            (Integer) rs.getObject("your_total"),
            rs.getTimestamp("created_at").toInstant(),
            Difficulty.valueOf(rs.getString("difficulty")),
            (Integer) rs.getObject("up_to_season"),
            rs.getInt("ratings"),
            (Double) rs.getObject("average_stars"),
            difficulty(rs.getString("player_difficulty")),
            rs.getObject("your_stars") == null ? null : rs.getInt("your_stars"),
            difficulty(rs.getString("your_difficulty")),
            rs.getBoolean("ahead"),
            rs.getBoolean("hidden"),
            rs.getTimestamp("updated_at") == null ? null : rs.getTimestamp("updated_at").toInstant());

    private static Difficulty difficulty(String value) {
        return value == null ? null : Difficulty.valueOf(value);
    }

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public QuizStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    private static MapSqlParameterSource viewer(long viewerId, boolean others) {
        return new MapSqlParameterSource()
                .addValue("viewer", viewerId)
                .addValue("others", others)
                .addValue("verdictMin", VERDICT_MIN)
                .addValue("shownMin", SHOWN_MIN)
                .addValue("lowRatingMin", LOW_RATING_MIN)
                .addValue("lowRatingStars", LOW_RATING_STARS);
    }

    /**
     * Quizzes the viewer may see, about one title when {@code titleType} is
     * given, of one difficulty when {@code difficulty} is (what players say,
     * once enough have, else what the author said).
     *
     * <p>Those in the viewer's language come first, then the English ones,
     * then the rest (#551): questions somebody cannot read are no quiz for
     * them, however well rated. {@code sort} orders each of the three.
     *
     * @param others   whether the viewer may see quizzes other people wrote
     * @param language the language the viewer's app is showing, as a primary
     *                 subtag, e.g. {@code de}
     */
    public List<Summary> visible(long viewerId, boolean others, TitleType titleType, Long tmdbId,
                                 Difficulty difficulty, Sort sort, String language, int limit, int offset) {
        MapSqlParameterSource args = viewer(viewerId, others);
        StringBuilder sql = new StringBuilder(SUMMARY);
        if (titleType != null) {
            sql.append(" AND x.title_type = :titleType AND x.tmdb_id = :tmdbId");
            args.addValue("titleType", titleType.name()).addValue("tmdbId", tmdbId);
        }
        if (difficulty != null) {
            sql.append(" AND coalesce(x.player_difficulty, x.difficulty) = :difficulty");
            args.addValue("difficulty", difficulty.name());
        }
        sql.append(" ORDER BY CASE x.language WHEN :language THEN 0 WHEN 'en' THEN 1 ELSE 2 END,");
        args.addValue("language", language);
        sql.append(switch (sort == null ? Sort.DEFAULT : sort) {
            case DEFAULT -> " (x.author_id IS NULL) DESC, x.takers DESC, x.id DESC";
            case TOP -> " (coalesce(x.average_stars, 0) * x.ratings + :prior * :priorWeight)"
                    + " / (x.ratings + :priorWeight) DESC, x.takers DESC, x.id DESC";
            case POPULAR -> " x.takers DESC, x.id DESC";
            case NEW -> " x.id DESC";
        });
        args.addValue("prior", PRIOR_STARS).addValue("priorWeight", PRIOR_WEIGHT);
        sql.append(" LIMIT :limit OFFSET :offset");
        args.addValue("limit", limit).addValue("offset", offset);
        return named.query(sql.toString(), args, ROW);
    }

    public Optional<Summary> visible(long viewerId, boolean others, long quizId) {
        return named.query(SUMMARY + " AND x.id = :quizId", viewer(viewerId, others).addValue("quizId", quizId), ROW)
                .stream().findFirst();
    }

    /**
     * One question as a player or its author sees it.
     *
     * @param hidden    hidden by players' flags; only the author is shown it
     * @param openFlags flags not yet settled, for the author
     */
    public record Stored(long id, String text, List<String> options, int correct, boolean hidden, int openFlags) {

        public Question question() {
            return new Question(text, options, correct);
        }
    }

    /** All of a quiz's questions, hidden ones too, in order. */
    public List<Stored> stored(long quizId) {
        return jdbc.query("""
                        SELECT qq.id, qq.text, qq.options, qq.correct, qq.hidden_at IS NOT NULL,
                               (SELECT count(DISTINCT f.user_id) FROM quiz_flag f
                                WHERE f.question_id = qq.id AND f.resolved_at IS NULL)
                        FROM quiz_question qq WHERE qq.quiz_id = ? ORDER BY qq.position""",
                (rs, row) -> new Stored(rs.getLong(1), rs.getString(2),
                        Arrays.asList((String[]) rs.getArray(3).getArray()), rs.getInt(4), rs.getBoolean(5),
                        rs.getInt(6)),
                quizId);
    }

    public List<Question> questions(long quizId) {
        return jdbc.query("SELECT text, options, correct FROM quiz_question WHERE quiz_id = ? ORDER BY position",
                (rs, row) -> new Question(rs.getString(1), Arrays.asList((String[]) rs.getArray(2).getArray()),
                        rs.getInt(3)),
                quizId);
    }

    /** Saves a quiz a user wrote; returns its id. */
    public long create(long authorId, TitleType titleType, long tmdbId, String titleName, String language,
                       Difficulty difficulty, Integer upToSeason, List<Question> questions, Instant now) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement statement = con.prepareStatement("""
                            INSERT INTO quiz (author_id, title_type, tmdb_id, title_name, language, created_at,
                                              difficulty, up_to_season)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, authorId);
            statement.setString(2, titleType.name());
            statement.setLong(3, tmdbId);
            statement.setString(4, titleName);
            statement.setString(5, language);
            statement.setTimestamp(6, Timestamp.from(now));
            statement.setString(7, difficulty.name());
            statement.setObject(8, upToSeason, java.sql.Types.INTEGER);
            return statement;
        }, key);
        long id = ((Number) key.getKeys().get("id")).longValue();
        insertQuestions(id, questions);
        return id;
    }

    /**
     * Brings one of the service's own quizzes in line with its definition:
     * creates it, or replaces its questions when they have changed. Scores
     * already recorded stay.
     */
    public void upsertOfficial(String key, TitleType titleType, long tmdbId, String titleName, String language,
                               Difficulty difficulty, List<Question> questions, Instant now) {
        Long id = jdbc.queryForList("SELECT id FROM quiz WHERE official_key = ?", Long.class, key)
                .stream().findFirst().orElse(null);
        if (id == null) {
            id = jdbc.queryForObject("""
                            INSERT INTO quiz (official_key, title_type, tmdb_id, title_name, language, created_at,
                                              difficulty)
                            VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id""",
                    Long.class, key, titleType.name(), tmdbId, titleName, language, Timestamp.from(now),
                    difficulty.name());
            insertQuestions(id, questions);
            return;
        }
        // removed_at cleared: a key back in the file brings its quiz back.
        // A moderator takes one of these down by taking it out of the file.
        jdbc.update("""
                        UPDATE quiz SET title_type = ?, tmdb_id = ?, title_name = ?, language = ?, difficulty = ?,
                                        removed_at = NULL
                        WHERE id = ?""",
                titleType.name(), tmdbId, titleName, language, difficulty.name(), id);
        if (!questions(id).equals(questions)) {
            // Fresh rows: the flags on the old questions go with them.
            jdbc.update("DELETE FROM quiz_question WHERE quiz_id = ?", id);
            insertQuestions(id, questions);
            jdbc.update("UPDATE quiz_flag SET resolved_at = ? WHERE quiz_id = ? AND resolved_at IS NULL",
                    Timestamp.from(now), id);
            jdbc.update("UPDATE quiz SET hidden_at = NULL WHERE id = ?", id);
        }
    }

    /** Takes down the service's own quizzes whose key is not in {@code keys}; returns how many. */
    public int removeOfficialExcept(List<String> keys, Instant now) {
        return jdbc.update(con -> {
            PreparedStatement statement = con.prepareStatement("""
                    UPDATE quiz SET removed_at = ?
                    WHERE official_key IS NOT NULL AND removed_at IS NULL AND NOT (official_key = ANY (?))""");
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setArray(2, con.createArrayOf("varchar", keys.toArray()));
            return statement;
        });
    }

    private void insertQuestions(long quizId, List<Question> questions) {
        insertQuestions(quizId, questions, 0);
    }

    private void insertQuestions(long quizId, List<Question> questions, int from) {
        for (int i = from; i < questions.size(); i++) {
            Question question = questions.get(i);
            int position = i;
            jdbc.update(con -> {
                PreparedStatement statement = con.prepareStatement(
                        "INSERT INTO quiz_question (quiz_id, position, text, options, correct) VALUES (?, ?, ?, ?, ?)");
                Array options = con.createArrayOf("varchar", question.options().toArray());
                statement.setLong(1, quizId);
                statement.setInt(2, position);
                statement.setString(3, question.text());
                statement.setArray(4, options);
                statement.setInt(5, question.correct());
                return statement;
            });
        }
    }

    /** Serialises the start-up sync between instances starting at once; held to the end of the transaction. */
    public void lockOfficial() {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(7461029381)");
    }

    /** The score of the viewer's first go, if they have had one. */
    public Optional<Integer> firstScore(long userId, long quizId) {
        return jdbc.queryForList("SELECT score FROM quiz_attempt WHERE user_id = ? AND quiz_id = ?",
                Integer.class, userId, quizId).stream().findFirst();
    }

    /** Records a first go; a later one changes nothing. True when this was the first. */
    public boolean attempt(long userId, long quizId, int score, int total, Instant now) {
        return jdbc.update("""
                        INSERT INTO quiz_attempt (user_id, quiz_id, score, total, created_at)
                        VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
                userId, quizId, score, total, Timestamp.from(now)) > 0;
    }

    /** Deletes one of the author's own; anybody else's id does nothing. */
    public void delete(long authorId, long quizId) {
        jdbc.update("DELETE FROM quiz WHERE id = ? AND author_id = ?", quizId, authorId);
    }

    /** Quizzes the author has written since {@code since}, for the daily cap. */
    public int createdSince(long authorId, Instant since) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM quiz WHERE author_id = ? AND created_at >= ?",
                Integer.class, authorId, Timestamp.from(since));
        return count == null ? 0 : count;
    }

    // ---- editing (#151) -----------------------------------------------------

    /** What an author's edit did. */
    public enum Edit {
        /** Not the author's quiz, or taken down. */
        NOT_FOUND,
        /** Saved as it already was. */
        UNCHANGED,
        /** Only how hard the author says it is changed: nothing a flag was about. */
        DIFFICULTY,
        /** Questions or seasons changed. */
        CHANGED
    }

    /**
     * Replaces an author's quiz, question by question: one left as it was
     * keeps its flags; one that changed is a new question, its flags settled
     * and shown again.
     */
    public Edit update(long authorId, long quizId, Difficulty difficulty, Integer upToSeason,
                       List<Question> questions, Instant now) {
        // Locks the quiz row: flags filed meanwhile wait (see lockQuiz).
        List<Map<String, Object>> current = jdbc.queryForList("""
                        SELECT difficulty, up_to_season FROM quiz
                        WHERE id = ? AND author_id = ? AND removed_at IS NULL FOR UPDATE""",
                quizId, authorId);
        if (current.isEmpty()) {
            return Edit.NOT_FOUND;
        }
        List<Stored> before = stored(quizId);
        boolean sameContent = java.util.Objects.equals(upToSeason, current.get(0).get("up_to_season"))
                && before.stream().map(Stored::question).toList().equals(questions);
        boolean sameDifficulty = difficulty.name().equals(current.get(0).get("difficulty"));
        if (sameContent && sameDifficulty) {
            return Edit.UNCHANGED;
        }
        if (sameContent) {
            jdbc.update("UPDATE quiz SET difficulty = ?, updated_at = ? WHERE id = ?",
                    difficulty.name(), Timestamp.from(now), quizId);
            return Edit.DIFFICULTY;
        }
        jdbc.update("UPDATE quiz SET difficulty = ?, up_to_season = ?, updated_at = ? WHERE id = ?",
                difficulty.name(), upToSeason, Timestamp.from(now), quizId);
        for (int i = 0; i < Math.min(before.size(), questions.size()); i++) {
            Stored old = before.get(i);
            Question q = questions.get(i);
            if (old.question().equals(q)) {
                continue;
            }
            int position = i;
            jdbc.update(con -> {
                PreparedStatement statement = con.prepareStatement("""
                        UPDATE quiz_question SET text = ?, options = ?, correct = ?, hidden_at = NULL
                        WHERE quiz_id = ? AND position = ?""");
                statement.setString(1, q.text());
                statement.setArray(2, con.createArrayOf("varchar", q.options().toArray()));
                statement.setInt(3, q.correct());
                statement.setLong(4, quizId);
                statement.setInt(5, position);
                return statement;
            });
            resolveQuestionFlags(old.id(), now);
        }
        jdbc.update("DELETE FROM quiz_question WHERE quiz_id = ? AND position >= ?", quizId, questions.size());
        insertQuestions(quizId, questions, before.size());
        return Edit.CHANGED;
    }

    /**
     * Locks a quiz's row to the end of the transaction, so that flags on it
     * are counted one after another and none is missed at the threshold.
     */
    public void lockQuiz(long quizId) {
        jdbc.queryForList("SELECT 1 FROM quiz WHERE id = ? FOR UPDATE", quizId);
    }

    private void resolveQuestionFlags(long questionId, Instant now) {
        jdbc.update("UPDATE quiz_flag SET resolved_at = ? WHERE question_id = ? AND resolved_at IS NULL",
                Timestamp.from(now), questionId);
    }

    /**
     * Settles the flags on the quiz as a whole that its author can fix by
     * changing it: unmarked spoilers and "something else". A wrong title,
     * a copy, offensive and spam no edit can fix; a moderator settles those.
     */
    public void resolveFixableQuizFlags(long quizId, Instant now) {
        jdbc.update("""
                        UPDATE quiz_flag SET resolved_at = ?
                        WHERE quiz_id = ? AND question_id IS NULL AND resolved_at IS NULL
                          AND reason IN ('SPOILER', 'OTHER')""",
                Timestamp.from(now), quizId);
    }

    // ---- ratings (#151) -----------------------------------------------------

    /** Sets the player's verdict; a null half is left as it was. */
    public void rate(long userId, long quizId, Integer stars, Difficulty difficulty, Instant now) {
        jdbc.update("""
                        INSERT INTO quiz_rating (user_id, quiz_id, stars, difficulty, updated_at)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (user_id, quiz_id) DO UPDATE
                        SET stars = coalesce(EXCLUDED.stars, quiz_rating.stars),
                            difficulty = coalesce(EXCLUDED.difficulty, quiz_rating.difficulty),
                            updated_at = EXCLUDED.updated_at""",
                userId, quizId, stars, difficulty == null ? null : difficulty.name(), Timestamp.from(now));
    }

    // ---- flags (#151) -------------------------------------------------------

    /** The reason a player gives for a flag. Which fit a quiz and which a question is QuizService's. */
    public enum FlagReason { WRONG_ANSWER, UNCLEAR, SPOILER, OFFENSIVE, SPAM, WRONG_TITLE, DUPLICATE, OTHER }

    /** The question of this quiz with this id, if there is one. */
    public Optional<Stored> question(long quizId, long questionId) {
        return stored(quizId).stream().filter(q -> q.id() == questionId).findFirst();
    }

    /** Files a flag; false when the player already has one open on the same quiz or question. */
    public boolean flag(long userId, long quizId, Long questionId, FlagReason reason, String note, Instant now) {
        return jdbc.update("""
                        INSERT INTO quiz_flag (user_id, quiz_id, question_id, reason, note, created_at)
                        VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
                userId, quizId, questionId, reason.name(), note, Timestamp.from(now)) > 0;
    }

    /** Flags one player filed since {@code since}, to stop one person flooding them. */
    public int flagsSince(long userId, Instant since) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM quiz_flag WHERE user_id = ? AND created_at >= ?",
                Integer.class, userId, Timestamp.from(since));
        return count == null ? 0 : count;
    }

    /**
     * Hides or shows a question again by the number of different players
     * with an open flag on it. Flags of the author themselves do not count.
     */
    public void settleQuestion(long questionId, int hideAt, Instant now) {
        jdbc.update("""
                        UPDATE quiz_question qq SET hidden_at = CASE WHEN n.c >= ? THEN coalesce(qq.hidden_at, ?) END
                        FROM (SELECT count(DISTINCT f.user_id) AS c FROM quiz_flag f JOIN quiz q ON q.id = f.quiz_id
                              WHERE f.question_id = ? AND f.resolved_at IS NULL
                                AND f.user_id IS DISTINCT FROM q.author_id) n
                        WHERE qq.id = ?""",
                hideAt, Timestamp.from(now), questionId, questionId);
    }

    /** As {@link #settleQuestion}, for flags on the quiz as a whole. */
    public void settleQuiz(long quizId, int hideAt, Instant now) {
        jdbc.update("""
                        UPDATE quiz q SET hidden_at = CASE WHEN n.c >= ? THEN coalesce(q.hidden_at, ?) END
                        FROM (SELECT count(DISTINCT f.user_id) AS c FROM quiz_flag f JOIN quiz q2 ON q2.id = f.quiz_id
                              WHERE f.quiz_id = ? AND f.question_id IS NULL AND f.resolved_at IS NULL
                                AND f.user_id IS DISTINCT FROM q2.author_id) n
                        WHERE q.id = ?""",
                hideAt, Timestamp.from(now), quizId, quizId);
    }

    /** Open flags on the quiz as a whole, by reason, for its author. */
    public java.util.Map<FlagReason, Integer> openQuizFlags(long quizId) {
        java.util.Map<FlagReason, Integer> out = new java.util.EnumMap<>(FlagReason.class);
        jdbc.query("""
                        SELECT reason, count(DISTINCT user_id) FROM quiz_flag
                        WHERE quiz_id = ? AND question_id IS NULL AND resolved_at IS NULL GROUP BY reason""",
                rs -> {
                    out.put(FlagReason.valueOf(rs.getString(1)), rs.getInt(2));
                }, quizId);
        return out;
    }

    /** The most given reason of the open flags on each question of a quiz, for its author. */
    public java.util.Map<Long, FlagReason> topQuestionReasons(long quizId) {
        java.util.Map<Long, FlagReason> out = new java.util.HashMap<>();
        jdbc.query("""
                        SELECT DISTINCT ON (question_id) question_id, reason FROM quiz_flag
                        WHERE quiz_id = ? AND question_id IS NOT NULL AND resolved_at IS NULL
                        GROUP BY question_id, reason
                        ORDER BY question_id, count(*) DESC, reason""",
                rs -> {
                    out.put(rs.getLong(1), FlagReason.valueOf(rs.getString(2)));
                }, quizId);
        return out;
    }
}

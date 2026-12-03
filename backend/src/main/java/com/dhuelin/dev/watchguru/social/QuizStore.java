package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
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

    /**
     * A quiz as a viewer sees it in a list: who wrote it (null for the
     * service's own), how people did, and how the viewer did on their first go.
     *
     * @param titleId the local title, when the catalogue has it
     */
    public record Summary(long id, Long authorId, String authorHandle, String authorName, TitleType titleType,
                          long tmdbId, String titleName, Long titleId, int questions, int takers,
                          Double averageScore, Integer yourScore, Integer yourTotal, Instant createdAt) {

        public boolean official() {
            return authorId == null;
        }
    }

    private static final String SUMMARY = """
            SELECT q.id, q.author_id, p.handle, p.name, q.title_type, q.tmdb_id, q.title_name, t.id,
                   (SELECT count(*) FROM quiz_question qq WHERE qq.quiz_id = q.id),
                   (SELECT count(*) FROM quiz_attempt a
                    WHERE a.quiz_id = q.id AND a.user_id IS DISTINCT FROM q.author_id),
                   (SELECT avg(a.score::float8 / a.total) FROM quiz_attempt a
                    WHERE a.quiz_id = q.id AND a.user_id IS DISTINCT FROM q.author_id),
                   mine.score, mine.total, q.created_at
            FROM quiz q
            LEFT JOIN social_profile p ON p.user_id = q.author_id
            LEFT JOIN social_sanction s ON s.user_id = q.author_id
            LEFT JOIN quiz_attempt mine ON mine.quiz_id = q.id AND mine.user_id = ?
            LEFT JOIN title t ON t.tmdb_id = q.tmdb_id AND t.title_type = q.title_type
            WHERE q.removed_at IS NULL
              AND (q.author_id IS NULL
                   OR (p.user_id IS NOT NULL
                       AND (q.author_id = ?
                            OR (? AND s.hidden_at IS NULL AND p.visibility <> 'ONLY_ME'
                                AND NOT EXISTS (SELECT 1 FROM user_block b
                                                WHERE (b.blocker_id = ? AND b.blocked_id = q.author_id)
                                                   OR (b.blocker_id = q.author_id AND b.blocked_id = ?))))))
            """;

    private static final RowMapper<Summary> ROW = (rs, row) -> new Summary(
            rs.getLong(1),
            (Long) rs.getObject(2),
            rs.getString(3),
            rs.getString(4),
            TitleType.valueOf(rs.getString(5)),
            rs.getLong(6),
            rs.getString(7),
            (Long) rs.getObject(8),
            rs.getInt(9),
            rs.getInt(10),
            (Double) rs.getObject(11),
            (Integer) rs.getObject(12),
            (Integer) rs.getObject(13),
            rs.getTimestamp(14).toInstant());

    private final JdbcTemplate jdbc;

    public QuizStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Quizzes the viewer may see, about one title when {@code titleType} is
     * given: the service's own first, then the most taken, then the newest.
     *
     * @param others whether the viewer may see quizzes other people wrote
     */
    public List<Summary> visible(long viewerId, boolean others, TitleType titleType, Long tmdbId,
                                 int limit, int offset) {
        List<Object> args = new ArrayList<>(List.of(viewerId, viewerId, others, viewerId, viewerId));
        StringBuilder sql = new StringBuilder(SUMMARY);
        if (titleType != null) {
            sql.append(" AND q.title_type = ? AND q.tmdb_id = ?");
            args.add(titleType.name());
            args.add(tmdbId);
        }
        sql.append(" ORDER BY (q.author_id IS NULL) DESC, 10 DESC, q.id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), ROW, args.toArray());
    }

    public Optional<Summary> visible(long viewerId, boolean others, long quizId) {
        return jdbc.query(SUMMARY + " AND q.id = ?", ROW, viewerId, viewerId, others, viewerId, viewerId, quizId)
                .stream().findFirst();
    }

    public List<Question> questions(long quizId) {
        return jdbc.query("SELECT text, options, correct FROM quiz_question WHERE quiz_id = ? ORDER BY position",
                (rs, row) -> new Question(rs.getString(1), Arrays.asList((String[]) rs.getArray(2).getArray()),
                        rs.getInt(3)),
                quizId);
    }

    /** Saves a quiz a user wrote; returns its id. */
    public long create(long authorId, TitleType titleType, long tmdbId, String titleName, String language,
                       List<Question> questions, Instant now) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement statement = con.prepareStatement("""
                            INSERT INTO quiz (author_id, title_type, tmdb_id, title_name, language, created_at)
                            VALUES (?, ?, ?, ?, ?, ?)""",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, authorId);
            statement.setString(2, titleType.name());
            statement.setLong(3, tmdbId);
            statement.setString(4, titleName);
            statement.setString(5, language);
            statement.setTimestamp(6, Timestamp.from(now));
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
                               List<Question> questions, Instant now) {
        Long id = jdbc.queryForList("SELECT id FROM quiz WHERE official_key = ?", Long.class, key)
                .stream().findFirst().orElse(null);
        if (id == null) {
            id = jdbc.queryForObject("""
                            INSERT INTO quiz (official_key, title_type, tmdb_id, title_name, language, created_at)
                            VALUES (?, ?, ?, ?, ?, ?) RETURNING id""",
                    Long.class, key, titleType.name(), tmdbId, titleName, language, Timestamp.from(now));
            insertQuestions(id, questions);
            return;
        }
        // removed_at cleared: a key back in the file brings its quiz back.
        // A moderator takes one of these down by taking it out of the file.
        jdbc.update("""
                        UPDATE quiz SET title_type = ?, tmdb_id = ?, title_name = ?, language = ?, removed_at = NULL
                        WHERE id = ?""",
                titleType.name(), tmdbId, titleName, language, id);
        if (!questions(id).equals(questions)) {
            jdbc.update("DELETE FROM quiz_question WHERE quiz_id = ?", id);
            insertQuestions(id, questions);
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
        for (int i = 0; i < questions.size(); i++) {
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
}

package com.dhuelin.dev.watchguru.tracking.export;

import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * "Export my data" (#329): everything a user put into Watch Guru, as a ZIP of
 * CSV files, the right to data portability (GDPR Art. 20).
 *
 * <p>{@code history.csv} uses the columns of this app's own import format
 * (docs/IMPORT.md) first, so an export can be imported again here, and its
 * {@code title,year,imdb_id,watched_at,rating} are what Letterboxd and Trakt
 * read too. Built from the user's own rows only: other people appear only as
 * the public handles of the accounts they follow or that follow them.
 */
@Service
public class DataExport {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public DataExport(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The ZIP's bytes. Read in one transaction, so the files agree. */
    @Transactional(readOnly = true)
    public byte[] export(AppUser user) {
        long id = user.getId();
        ZoneId zone = zone(user.getTimeZone());
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            add(zip, "README.txt", readme(user));
            add(zip, "account.csv", account(id));
            add(zip, "history.csv", history(id, zone));
            add(zip, "episodes.csv", episodes(id, zone));
            add(zip, "library.csv", library(id));
            add(zip, "lists.csv", lists(id));
            add(zip, "favourites.csv", favourites(id));
            add(zip, "taste.csv", taste(id));
            add(zip, "following.csv", follows(id, true));
            add(zip, "followers.csv", follows(id, false));
            add(zip, "recommendations_sent.csv", recommendations(id));
            add(zip, "quizzes.csv", quizzes(id));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** The title columns every file shares, in the import format's order. */
    private static final String TITLE_COLUMNS = """
            t.primary_title AS title,
            EXTRACT(YEAR FROM COALESCE(t.release_date, t.first_air_date))::int AS year,
            t.title_type, t.imdb_id, t.tmdb_id""";

    private String account(long id) {
        return csv(List.of("account_id", "email", "display_name", "region", "language", "time_zone", "created_at",
                        "handle", "name"),
                """
                SELECT u.id, u.email, u.display_name, u.region, u.language, u.time_zone, u.created_at,
                       p.handle, p.name
                FROM app_user u LEFT JOIN social_profile p ON p.user_id = u.id
                WHERE u.id = ?""",
                rs -> List.of(str(rs.getLong(1)), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), instant(rs, 7), nz(rs.getString(8)), nz(rs.getString(9))),
                id);
    }

    private String history(long id, ZoneId zone) {
        return csv(List.of("title", "year", "type", "imdb_id", "season", "episode", "watched_at", "rating",
                        "tmdb_id", "watched_at_utc", "rewatch", "mood", "note", "source"),
                """
                SELECT %s, e.season_number, e.episode_number, w.watched_at, w.rating,
                       w.rewatch, w.mood, w.note, w.origin
                FROM watch_event w
                JOIN title t ON t.id = w.title_id
                LEFT JOIN episode e ON e.id = w.episode_id
                WHERE w.user_id = ?
                ORDER BY w.watched_at, w.id""".formatted(TITLE_COLUMNS),
                rs -> {
                    Instant at = rs.getTimestamp("watched_at").toInstant();
                    return List.of(rs.getString("title"), intOrBlank(rs, "year"), type(rs.getString("title_type")),
                            nz(rs.getString("imdb_id")), intOrBlank(rs, "season_number"),
                            intOrBlank(rs, "episode_number"), at.atZone(zone).toLocalDate().toString(),
                            intOrBlank(rs, "rating"), str(rs.getLong("tmdb_id")), at.toString(),
                            str(rs.getBoolean("rewatch")), lower(rs.getString("mood")), nz(rs.getString("note")),
                            lower(rs.getString("origin")));
                },
                id);
    }

    /** Episodes marked watched, with or without a date: series progress. */
    private String episodes(long id, ZoneId zone) {
        return csv(List.of("title", "year", "type", "imdb_id", "season", "episode", "watched_at", "rating",
                        "tmdb_id", "times_watched"),
                """
                SELECT %s, e.season_number, e.episode_number, ew.watched_at, ew.user_rating, ew.watch_count
                FROM episode_watch ew
                JOIN episode e ON e.id = ew.episode_id
                JOIN title t ON t.id = ew.title_id
                WHERE ew.user_id = ?
                ORDER BY t.primary_title, e.season_number, e.episode_number""".formatted(TITLE_COLUMNS),
                rs -> {
                    Timestamp at = rs.getTimestamp("watched_at");
                    return List.of(rs.getString("title"), intOrBlank(rs, "year"), type(rs.getString("title_type")),
                            nz(rs.getString("imdb_id")), str(rs.getInt("season_number")),
                            str(rs.getInt("episode_number")),
                            at == null ? "" : at.toInstant().atZone(zone).toLocalDate().toString(),
                            decimal(rs, "user_rating"), str(rs.getLong("tmdb_id")), str(rs.getInt("watch_count")));
                },
                id);
    }

    private String library(long id) {
        return csv(List.of("title", "year", "type", "imdb_id", "status", "rating", "tmdb_id", "favourite", "notes",
                        "added_at", "started_at", "completed_at"),
                """
                SELECT %s, i.status, i.user_rating, i.favorite, i.notes, i.added_at, i.started_at, i.completed_at
                FROM watchlist_item i JOIN title t ON t.id = i.title_id
                WHERE i.user_id = ?
                ORDER BY i.added_at, i.id""".formatted(TITLE_COLUMNS),
                rs -> List.of(rs.getString("title"), intOrBlank(rs, "year"), type(rs.getString("title_type")),
                        nz(rs.getString("imdb_id")), lower(rs.getString("status")), decimal(rs, "user_rating"),
                        str(rs.getLong("tmdb_id")), str(rs.getBoolean("favorite")), nz(rs.getString("notes")),
                        instant(rs, "added_at"), instant(rs, "started_at"), instant(rs, "completed_at")),
                id);
    }

    private String lists(long id) {
        return csv(List.of("list", "list_description", "position", "title", "year", "type", "imdb_id", "tmdb_id",
                        "note", "added_at"),
                """
                SELECT l.name, l.description, li.position, %s, li.note, li.added_at
                FROM user_list l
                JOIN user_list_item li ON li.list_id = l.id
                JOIN title t ON t.id = li.title_id
                WHERE l.user_id = ?
                ORDER BY l.created_at, l.id, li.position""".formatted(TITLE_COLUMNS),
                rs -> List.of(rs.getString("name"), nz(rs.getString("description")), str(rs.getInt("position") + 1),
                        rs.getString("title"), intOrBlank(rs, "year"), type(rs.getString("title_type")),
                        nz(rs.getString("imdb_id")), str(rs.getLong("tmdb_id")), nz(rs.getString("note")),
                        instant(rs, "added_at")),
                id);
    }

    private String favourites(long id) {
        return csv(List.of("position", "title", "year", "type", "imdb_id", "tmdb_id"),
                """
                SELECT f.position, %s
                FROM favourite_title f JOIN title t ON t.id = f.title_id
                WHERE f.user_id = ?
                ORDER BY f.position""".formatted(TITLE_COLUMNS),
                rs -> List.of(str(rs.getInt("position") + 1), rs.getString("title"), intOrBlank(rs, "year"),
                        type(rs.getString("title_type")), nz(rs.getString("imdb_id")), str(rs.getLong("tmdb_id"))),
                id);
    }

    /** The swipes of the taste setup ("Not interested" included). */
    private String taste(long id) {
        return csv(List.of("title", "type", "tmdb_id", "verdict", "swiped_at"),
                """
                SELECT title, title_type, tmdb_id, verdict, swiped_at
                FROM taste_swipe WHERE user_id = ?
                ORDER BY swiped_at""",
                rs -> List.of(nz(rs.getString("title")), type(rs.getString("title_type")),
                        str(rs.getLong("tmdb_id")), lower(rs.getString("verdict")), instant(rs, "swiped_at")),
                id);
    }

    /**
     * The other person's handle, as the app itself would show it: not for an
     * account a moderator hid, and not across a block in either direction
     * (SocialStore's rules), so the export reveals nobody the app hides.
     */
    private static final String VISIBLE_OTHER = """
            NOT EXISTS (SELECT 1 FROM social_sanction s WHERE s.user_id = p.user_id AND s.hidden_at IS NOT NULL)
            AND NOT EXISTS (SELECT 1 FROM user_block b
                            WHERE (b.blocker_id = ? AND b.blocked_id = p.user_id)
                               OR (b.blocker_id = p.user_id AND b.blocked_id = ?))""";

    /** Whom this user follows, or who follows them: public handles only. */
    private String follows(long id, boolean following) {
        String mine = following ? "follower_id" : "followee_id";
        String other = following ? "followee_id" : "follower_id";
        return csv(List.of("handle", "status", "since"),
                """
                SELECT p.handle, f.status, COALESCE(f.accepted_at, f.created_at) AS since
                FROM follow f JOIN social_profile p ON p.user_id = f.%s
                WHERE f.%s = ? AND %s
                ORDER BY since""".formatted(other, mine, VISIBLE_OTHER),
                rs -> List.of(rs.getString("handle"), lower(rs.getString("status")), instant(rs, "since")),
                id, id, id);
    }

    /** Titles this user recommended to others, with their note. */
    private String recommendations(long id) {
        return csv(List.of("to", "title", "year", "type", "imdb_id", "tmdb_id", "note", "sent_at"),
                """
                SELECT COALESCE(p.handle, '') AS handle, %s, r.note, r.created_at
                FROM recommendation r
                JOIN title t ON t.id = r.title_id
                LEFT JOIN social_profile p ON p.user_id = r.recipient_id AND %s
                WHERE r.sender_id = ?
                ORDER BY r.created_at""".formatted(TITLE_COLUMNS, VISIBLE_OTHER),
                rs -> List.of(rs.getString("handle"), rs.getString("title"), intOrBlank(rs, "year"),
                        type(rs.getString("title_type")), nz(rs.getString("imdb_id")), str(rs.getLong("tmdb_id")),
                        nz(rs.getString("note")), instant(rs, "created_at")),
                id, id, id);
    }

    /** Quizzes this user wrote, one row per question, the right answer marked. */
    private String quizzes(long id) {
        return csv(List.of("quiz", "title", "type", "tmdb_id", "language", "created_at", "removed_at", "question_no",
                        "question", "option_1", "option_2", "option_3", "option_4", "correct_option"),
                """
                SELECT q.id, q.title_name, q.title_type, q.tmdb_id, q.language, q.created_at, q.removed_at,
                       qq.position, qq.text, qq.options, qq.correct
                FROM quiz q JOIN quiz_question qq ON qq.quiz_id = q.id
                WHERE q.author_id = ?
                ORDER BY q.created_at, q.id, qq.position""",
                rs -> {
                    String[] options = (String[]) rs.getArray("options").getArray();
                    var row = new ArrayList<>(List.of(str(rs.getLong("id")), rs.getString("title_name"),
                            type(rs.getString("title_type")), str(rs.getLong("tmdb_id")), rs.getString("language"),
                            instant(rs, "created_at"), instant(rs, "removed_at"),
                            str(rs.getInt("position") + 1), rs.getString("text")));
                    for (int i = 0; i < 4; i++) row.add(i < options.length ? options[i] : "");
                    row.add(str(rs.getInt("correct") + 1));
                    return row;
                },
                id);
    }

    private String readme(AppUser user) {
        return """
                Your Watch Guru data, exported %s.

                history.csv     Every viewing with its date, rating, mood and note. Uses
                                Watch Guru's import columns first (title, year, type,
                                imdb_id, season, episode, watched_at, rating), so it can be
                                imported again, or into apps that read the same columns.
                episodes.csv    Episodes marked watched, also those without a date.
                library.csv     Watchlist and library: status, rating, notes, dates.
                lists.csv       Your lists, one row per title, in your order.
                favourites.csv  Your four favourites.
                taste.csv       Your answers in the taste setup.
                following.csv   The accounts you follow (their handles).
                followers.csv   The accounts that follow you (their handles).
                recommendations_sent.csv  Titles you recommended, with your note.
                quizzes.csv     The quizzes you wrote, one row per question.
                account.csv     Your account: email, name, region, language, time zone.

                Dates in watched_at are in your time zone (%s); every other time
                is UTC. Ratings are out of 10.

                Questions: support@moonwiselabs.com
                """.formatted(Instant.now(clock).truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
                user.getTimeZone());
    }

    // --- CSV -----------------------------------------------------------------

    @FunctionalInterface
    private interface Row {
        List<String> read(ResultSet rs) throws SQLException;
    }

    private String csv(List<String> header, String sql, Row row, Object... args) {
        var lines = new ArrayList<String>();
        lines.add(line(header));
        jdbc.query(sql, rs -> {
            lines.add(line(row.read(rs)));
        }, args);
        return String.join("\r\n", lines) + "\r\n";
    }

    /** RFC 4180: a field with a comma, quote or line break is quoted. */
    static String line(List<String> fields) {
        var out = new StringBuilder();
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) out.append(',');
            String field = fields.get(i) == null ? "" : fields.get(i);
            // A leading = + - @ (or tab, return) would run as a formula in a
            // spreadsheet (OWASP CSV injection). The importer strips the quote.
            if (!field.isEmpty() && "=+-@\t\r".indexOf(field.charAt(0)) >= 0 && !field.matches("-?\\d+(\\.\\d+)?")) {
                field = "'" + field;
            }
            if (field.contains(",") || field.contains("\"") || field.contains("\n") || field.contains("\r")) {
                out.append('"').append(field.replace("\"", "\"\"")).append('"');
            } else {
                out.append(field);
            }
        }
        return out.toString();
    }

    private static void add(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        // A byte order mark, so Excel reads the UTF-8 titles right.
        zip.write(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static ZoneId zone(String id) {
        try {
            return ZoneId.of(id);
        } catch (DateTimeException | NullPointerException e) {
            return ZoneOffset.UTC;
        }
    }

    private static String type(String titleType) {
        return "TV_SERIES".equals(titleType) ? "series" : "movie";
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(java.util.Locale.ROOT);
    }

    private static String str(Object value) {
        return String.valueOf(value);
    }

    private static String intOrBlank(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? "" : String.valueOf(value);
    }

    private static String decimal(ResultSet rs, String column) throws SQLException {
        var value = rs.getBigDecimal(column);
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    private static String instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? "" : at.toInstant().toString();
    }

    private static String instant(ResultSet rs, int column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? "" : at.toInstant().toString();
    }
}

package com.dhuelin.dev.watchguru.stats;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The true usage figures from the database (#322), for the owner only.
 *
 * <p>Firebase Analytics only counts people who agreed to analytics, so it
 * undercounts; these numbers count every account. They are totals and weekly
 * counts, never a row about one person: no ids, names, emails or titles.
 *
 * <p>"Active" means the app renewed its session: every app launch does that,
 * and a refresh token is kept until a week after it expires (30 days), so the
 * last 30 days are always there to count.
 */
@Service
public class UsageStats {

    /** Weeks in the weekly table, the current one included. */
    static final int WEEKS = 8;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public UsageStats(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Snapshot(
            Instant generatedAt,
            Accounts accounts,
            Active active,
            Features features,
            List<Week> weeks) {
    }

    public record Accounts(long total, long newLast7Days, long newLast30Days, Map<String, Long> bySignIn) {
    }

    public record Active(long last1Day, long last7Days, long last30Days) {
    }

    public record Features(
            long tasteSetupFinished,
            long friendsProfiles,
            long acceptedFollows,
            long customLists,
            Map<String, Long> connectionsByService,
            Map<String, Long> syncRunsLast7DaysByStatus) {
    }

    /**
     * One ISO week (Monday, UTC). Watched counts are watch events, split by how
     * they were made; {@code loggedByHand} is the people behind the manual ones,
     * counted by when the server saved the viewing, not by when they watched.
     * Setting a title to Watched writes no viewing (#168), so it does not count.
     */
    public record Week(
            LocalDate weekOf, long signUps, long active, long loggedByHand, Map<String, Long> watchedByOrigin) {
    }

    @Transactional(readOnly = true)
    public Snapshot snapshot() {
        Instant now = clock.instant();
        return new Snapshot(now, accounts(now), active(now), features(now), weeks(now));
    }

    private Accounts accounts(Instant now) {
        Map<String, Long> bySignIn = new LinkedHashMap<>();
        jdbc.query("""
                SELECT CASE
                         WHEN auth_issuer LIKE '%apple.com%' THEN 'apple'
                         WHEN auth_issuer LIKE '%google.com%' THEN 'google'
                         WHEN auth_issuer IS NULL THEN 'none'
                         ELSE 'other'
                       END AS kind, count(*)
                FROM app_user GROUP BY kind ORDER BY kind
                """, rs -> {
            bySignIn.put(rs.getString(1), rs.getLong(2));
        });
        return new Accounts(
                count("SELECT count(*) FROM app_user"),
                count("SELECT count(*) FROM app_user WHERE created_at >= ?", ago(now, 7)),
                count("SELECT count(*) FROM app_user WHERE created_at >= ?", ago(now, 30)),
                bySignIn);
    }

    private Active active(Instant now) {
        return new Active(activeSince(ago(now, 1)), activeSince(ago(now, 7)), activeSince(ago(now, 30)));
    }

    private long activeSince(java.sql.Timestamp since) {
        return count("SELECT count(DISTINCT user_id) FROM refresh_token WHERE issued_at >= ?", since);
    }

    private Features features(Instant now) {
        return new Features(
                count("SELECT count(*) FROM taste_profile WHERE onboarded_at IS NOT NULL"),
                count("SELECT count(*) FROM social_profile"),
                count("SELECT count(*) FROM follow WHERE status = 'ACCEPTED'"),
                count("SELECT count(*) FROM user_list"),
                grouped("""
                        SELECT s.slug, count(*) FROM linked_streaming_account a
                        JOIN streaming_service s ON s.id = a.streaming_service_id
                        GROUP BY s.slug ORDER BY s.slug
                        """),
                grouped("""
                        SELECT status, count(*) FROM sync_run WHERE started_at >= ?
                        GROUP BY status ORDER BY status
                        """, ago(now, 7)));
    }

    private List<Week> weeks(Instant now) {
        LocalDate monday = LocalDate.ofInstant(now, ZoneOffset.UTC)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        // One pass over the table for all weeks; Postgres weeks start on Monday too.
        Map<String, Long> byHand = grouped("""
                SELECT to_char(date_trunc('week', created_at AT TIME ZONE 'UTC'), 'YYYY-MM-DD'), count(DISTINCT user_id)
                FROM watch_event WHERE origin = 'MANUAL' AND created_at >= ?
                GROUP BY 1
                """, java.sql.Timestamp.from(monday.minusWeeks(WEEKS - 1).atStartOfDay(ZoneOffset.UTC).toInstant()));
        List<Week> weeks = new ArrayList<>();
        for (int i = WEEKS - 1; i >= 0; i--) {
            LocalDate start = monday.minusWeeks(i);
            var from = java.sql.Timestamp.from(start.atStartOfDay(ZoneOffset.UTC).toInstant());
            var to = java.sql.Timestamp.from(start.plusWeeks(1).atStartOfDay(ZoneOffset.UTC).toInstant());
            weeks.add(new Week(
                    start,
                    count("SELECT count(*) FROM app_user WHERE created_at >= ? AND created_at < ?", from, to),
                    // Tokens are deleted a week after they expire, so only
                    // the last few weeks are complete; older weeks read low.
                    count("SELECT count(DISTINCT user_id) FROM refresh_token WHERE issued_at >= ? AND issued_at < ?",
                            from, to),
                    byHand.getOrDefault(start.toString(), 0L),
                    grouped("""
                            SELECT lower(origin), count(*) FROM watch_event
                            WHERE created_at >= ? AND created_at < ?
                            GROUP BY origin ORDER BY origin
                            """, from, to)));
        }
        return weeks;
    }

    private static java.sql.Timestamp ago(Instant now, int days) {
        return java.sql.Timestamp.from(now.minus(days, ChronoUnit.DAYS));
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    private Map<String, Long> grouped(String sql, Object... args) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            out.put(rs.getString(1), rs.getLong(2));
        }, args);
        return out;
    }
}

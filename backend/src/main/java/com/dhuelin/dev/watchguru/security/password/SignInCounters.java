package com.dhuelin.dev.watchguru.security.password;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Counts per address and per client what email sign-in limits (#404): codes sent and failed
 * password sign-ins. Kept in the database, so a deploy does not hand out a
 * new allowance.
 *
 * <p>A counter runs for a window that starts with its first hit. The key is
 * a hash of what is counted for whom, so that no address stands in the
 * table. It hides little of a network address, of which there are few enough
 * to try them all: rows go within two days, and no key of one is logged.
 */
@Component
class SignInCounters {

    /** The longest window anything here is counted over. */
    static final Duration LONGEST = Duration.ofHours(24);

    /** How far a counter has got in its window, and when that window began. */
    record Count(int hits, Instant windowStart) {

        /** How long until the window is over. */
        Duration left(Duration window, Instant now) {
            Duration left = Duration.between(now, windowStart.plus(window));
            return left.isNegative() ? Duration.ZERO : left;
        }
    }

    private final JdbcClient jdbc;

    SignInCounters(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What the counter stands at; nothing, when its window is over. */
    Count read(String key, Duration window, Instant now) {
        return jdbc.sql("SELECT hits, window_start FROM sign_in_counter WHERE counter_key = ? AND window_start > ?")
                .params(key, Timestamp.from(now.minus(window)))
                .query((rs, i) -> new Count(rs.getInt(1), rs.getTimestamp(2).toInstant()))
                .optional().orElseGet(() -> new Count(0, now));
    }

    /** Counts one; a window that is over starts again with it. */
    Count hit(String key, Duration window, Instant now) {
        Timestamp open = Timestamp.from(now.minus(window));
        return jdbc.sql("""
                        INSERT INTO sign_in_counter AS c (counter_key, hits, window_start) VALUES (?, 1, ?)
                        ON CONFLICT (counter_key) DO UPDATE SET
                            hits = CASE WHEN c.window_start > ? THEN c.hits + 1 ELSE 1 END,
                            window_start = CASE WHEN c.window_start > ? THEN c.window_start
                                                ELSE EXCLUDED.window_start END
                        RETURNING hits, window_start""")
                .params(key, Timestamp.from(now), open, open)
                .query((rs, i) -> new Count(rs.getInt(1), rs.getTimestamp(2).toInstant()))
                .single();
    }

    void clear(List<String> keys) {
        if (!keys.isEmpty()) {
            jdbc.sql("DELETE FROM sign_in_counter WHERE counter_key IN (:keys)").param("keys", keys).update();
        }
    }

    /**
     * Clears out counters that began longer ago than the longest window, so
     * every window is over by then. One that a request holds at that moment
     * is left for the next run.
     */
    int purge(Instant now) {
        return jdbc.sql("""
                        DELETE FROM sign_in_counter WHERE counter_key IN (
                            SELECT counter_key FROM sign_in_counter WHERE window_start < ?
                            FOR UPDATE SKIP LOCKED)""")
                .param(Timestamp.from(now.minus(LONGEST))).update();
    }
}

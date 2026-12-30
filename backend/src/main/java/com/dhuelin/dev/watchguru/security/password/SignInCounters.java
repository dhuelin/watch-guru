package com.dhuelin.dev.watchguru.security.password;

import com.dhuelin.dev.watchguru.config.AuthProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

/**
 * Counts per address and per client what email sign-in limits (#404): codes sent and failed
 * password sign-ins. Kept in the database, so a deploy does not hand out a
 * new allowance.
 *
 * <p>A counter runs for a window that starts with its first hit, and is
 * cleared out within about an hour of its end. The key says what is counted
 * for whom under a secret of the server's, so that the table alone tells
 * neither an email address nor a network address, of which there are few
 * enough to try them all.
 */
@Component
class SignInCounters {

    /** The longest window anything here is counted over; when a row without an end of its own is over. */
    private static final Duration LONGEST = Duration.ofHours(24);

    private static final String HMAC = "HmacSHA256";

    /** How far a counter has got in its window, and when that window began. */
    record Count(int hits, Instant windowStart) {

        /** How long until the window is over. */
        Duration left(Duration window, Instant now) {
            Duration left = Duration.between(now, windowStart.plus(window));
            return left.isNegative() ? Duration.ZERO : left;
        }
    }

    private final JdbcClient jdbc;
    private final SecretKeySpec secret;

    SignInCounters(JdbcClient jdbc, AuthProperties auth) {
        this.jdbc = jdbc;
        // A key of its own, made from the session secret: what signs tokens
        // signs nothing else. Another session secret starts every count again.
        this.secret = new SecretKeySpec(
                hmac(new SecretKeySpec(auth.session().secret().getBytes(StandardCharsets.UTF_8), HMAC),
                        "sign-in-counter"), HMAC);
    }

    /**
     * The key of a counter.
     *
     * @param what the name of the limit
     * @param whom the address, the client or both
     */
    String key(String what, String whom) {
        return HexFormat.of().formatHex(hmac(secret, what + "\n" + whom));
    }

    private static byte[] hmac(SecretKeySpec key, String text) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(key);
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Every Java has " + HMAC, e);
        }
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
                        INSERT INTO sign_in_counter AS c (counter_key, hits, window_start, window_end) VALUES (?, 1, ?, ?)
                        ON CONFLICT (counter_key) DO UPDATE SET
                            hits = CASE WHEN c.window_start > ? THEN c.hits + 1 ELSE 1 END,
                            window_start = CASE WHEN c.window_start > ? THEN c.window_start
                                                ELSE EXCLUDED.window_start END,
                            window_end = CASE WHEN c.window_start > ? THEN COALESCE(c.window_end, EXCLUDED.window_end)
                                              ELSE EXCLUDED.window_end END
                        RETURNING hits, window_start""")
                .params(key, Timestamp.from(now), Timestamp.from(now.plus(window)), open, open, open)
                .query((rs, i) -> new Count(rs.getInt(1), rs.getTimestamp(2).toInstant()))
                .single();
    }

    void clear(List<String> keys) {
        if (!keys.isEmpty()) {
            jdbc.sql("DELETE FROM sign_in_counter WHERE counter_key IN (:keys)").param("keys", keys).update();
        }
    }

    /**
     * Clears out counters whose window is over. One that a request holds at
     * that moment is left for the next run.
     */
    int purge(Instant now) {
        return jdbc.sql("""
                        DELETE FROM sign_in_counter WHERE counter_key IN (
                            SELECT counter_key FROM sign_in_counter
                            WHERE window_end < ? OR (window_end IS NULL AND window_start < ?)
                            FOR UPDATE SKIP LOCKED)""")
                .params(Timestamp.from(now), Timestamp.from(now.minus(LONGEST))).update();
    }
}

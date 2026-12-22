package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.stats.UsageStats;
import io.swagger.v3.oas.annotations.Hidden;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Usage totals for the owner (#322), read with {@code tools/stats.sh}.
 *
 * <p>Not part of the app API: no app account can read it, it is left out of
 * the OpenAPI spec, and it answers only a request that carries the key from
 * the {@code WATCH_GURU_ADMIN_STATS_KEY} secret. The key goes in its own
 * header, not {@code Authorization}, which the sign-in filter would try to
 * read as a session. Without a key of at least 32 characters configured, or
 * with a wrong one, it answers 404, the same either way.
 */
@Hidden
@RestController
public class AdminStatsController {

    static final String KEY_HEADER = "X-Watch-Guru-Admin-Key";
    private static final int MIN_KEY_LENGTH = 32;

    private final UsageStats stats;
    private final byte[] key;

    public AdminStatsController(UsageStats stats, @Value("${watch-guru.admin.stats-key:}") String key) {
        this.stats = stats;
        this.key = key == null || key.length() < MIN_KEY_LENGTH ? null : sha256(key);
    }

    @GetMapping(path = "/api/v1/admin/stats", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<UsageStats.Snapshot> stats(@RequestHeader(name = KEY_HEADER, required = false) String given) {
        if (key == null || given == null
                // Digests, so the comparison does not reveal the key's length.
                || !MessageDigest.isEqual(key, sha256(given))) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(stats.snapshot());
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every JDK", e);
        }
    }
}

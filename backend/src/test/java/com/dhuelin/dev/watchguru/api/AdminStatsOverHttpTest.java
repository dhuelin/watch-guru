package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.stats.UsageStats;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Owner-only usage totals (#322): the key opens them, nothing else does. */
@SpringBootTest(properties = "watch-guru.admin.stats-key=" + AdminStatsOverHttpTest.KEY)
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class AdminStatsOverHttpTest {

    static final String KEY = "test-admin-stats-key-0123456789abcdef";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("the key gets totals and eight weeks, never a row about one person")
    void keyGetsTotals() throws Exception {
        users.save(new AppUser("stats-" + System.nanoTime() + "@example.com", "Stats"));

        mvc.perform(get("/api/v1/admin/stats").header(AdminStatsController.KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.accounts.total").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.accounts.newLast7Days").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.active.last30Days").isNumber())
                .andExpect(jsonPath("$.features.connectionsByService").isMap())
                .andExpect(jsonPath("$.weeks", hasSize(8)))
                .andExpect(jsonPath("$.weeks[7].loggedByHand").isNumber())
                .andExpect(jsonPath("$..email").doesNotExist());
    }

    @Test
    @DisplayName("people who logged by hand count once a week, synced and imported viewings do not")
    void countsPeopleWhoLoggedByHand() {
        // Two years back, so other tests' rows in the shared database stay out of these weeks.
        Instant tuesday = Instant.parse("2024-06-11T12:00:00Z");
        var stats = new UsageStats(jdbc, Clock.fixed(tuesday, ZoneOffset.UTC));
        long title = jdbc.queryForObject("""
                INSERT INTO title (tmdb_id, title_type, primary_title) VALUES (?, 'MOVIE', 'Stats film') RETURNING id
                """, Long.class, System.nanoTime() % 1_000_000_000L);
        long twice = user();
        long once = user();
        long synced = user();
        event(twice, title, "MANUAL", "2024-06-10T00:00:00Z");
        event(twice, title, "MANUAL", "2024-06-11T08:00:00Z");
        event(once, title, "MANUAL", "2024-06-11T09:00:00Z");
        event(synced, title, "STREAMING_SYNC", "2024-06-11T09:00:00Z");
        event(synced, title, "FILE_IMPORT", "2024-06-11T09:00:00Z");
        event(once, title, "MANUAL", "2024-06-09T23:59:59Z");

        var weeks = stats.snapshot().weeks();

        assertThat(weeks.get(7).weekOf()).hasToString("2024-06-10");
        assertThat(weeks.get(7).loggedByHand()).isEqualTo(2);
        assertThat(weeks.get(7).watchedByOrigin()).containsEntry("manual", 3L);
        assertThat(weeks.get(6).loggedByHand()).isEqualTo(1);
        assertThat(weeks.get(5).loggedByHand()).isZero();
    }

    private long user() {
        return users.save(new AppUser("stats-hand-" + System.nanoTime() + "@example.com", "Hand")).getId();
    }

    private void event(long user, long title, String origin, String createdAt) {
        jdbc.update("""
                INSERT INTO watch_event (user_id, title_id, watched_at, origin, created_at)
                VALUES (?, ?, ?::timestamptz, ?, ?::timestamptz)
                """, user, title, createdAt, origin, createdAt);
    }

    @Test
    @DisplayName("without the key it is a 404, even for a signed-in account")
    void otherwiseNotFound() throws Exception {
        AppUser user = users.save(new AppUser("stats-user-" + System.nanoTime() + "@example.com", "User"));
        String bearer = "Bearer " + tokens.issue(user, Instant.now()).token();

        mvc.perform(get("/api/v1/admin/stats")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/admin/stats").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/admin/stats").header(AdminStatsController.KEY_HEADER, KEY + "x"))
                .andExpect(status().isNotFound());
    }
}

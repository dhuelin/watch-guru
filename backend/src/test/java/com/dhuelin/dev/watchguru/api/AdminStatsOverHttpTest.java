package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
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
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;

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
                .andExpect(jsonPath("$..email").doesNotExist());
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

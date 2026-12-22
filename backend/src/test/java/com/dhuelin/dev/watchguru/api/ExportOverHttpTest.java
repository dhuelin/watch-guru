package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Export my data (#329): the user's own rows, nobody else's, as importable CSV. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class ExportOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private JdbcTemplate jdbc;

    private AppUser user;
    private AppUser other;
    private String bearer;
    private Title film;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("export-" + seed + "@example.com", "Exporter"));
        other = users.save(new AppUser("export-other-" + seed + "@example.com", "Other"));
        film = titles.save(new Title(9_300_000L + seed % 100_000, TitleType.MOVIE, "Fargo, \"the film\" " + seed));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        Timestamp at = Timestamp.from(Instant.parse("2024-01-15T20:00:00Z"));
        jdbc.update("INSERT INTO watch_event (user_id, title_id, watched_at, rating, note) VALUES (?, ?, ?, 8, '=cmd')",
                user.getId(), film.getId(), at);
        jdbc.update("INSERT INTO watch_event (user_id, title_id, watched_at) VALUES (?, ?, ?)",
                other.getId(), film.getId(), at);
        jdbc.update("INSERT INTO watchlist_item (user_id, title_id, status, user_rating) VALUES (?, ?, 'COMPLETED', 8.5)",
                user.getId(), film.getId());
    }

    private Map<String, String> unzip(byte[] bytes) throws Exception {
        Map<String, String> files = new HashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                files.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8).replace("\uFEFF", ""));
            }
        }
        return files;
    }

    @Test
    @DisplayName("exports the user's own history and library in the import format, and nobody else's")
    void exportsOwnData() throws Exception {
        byte[] body = mvc.perform(get("/api/v1/me/export").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/zip"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn().getResponse().getContentAsByteArray();

        Map<String, String> files = unzip(body);
        assertThat(files).containsKeys("README.txt", "account.csv", "history.csv", "episodes.csv", "library.csv",
                "lists.csv", "favourites.csv", "taste.csv", "following.csv", "followers.csv");

        String[] history = files.get("history.csv").split("\r\n");
        assertThat(history[0]).startsWith("title,year,type,imdb_id,season,episode,watched_at,rating");
        assertThat(history).hasSize(2);
        assertThat(history[1]).startsWith("\"" + film.getPrimaryTitle().replace("\"", "\"\"") + "\",,movie,,,,2024-01-15,8,");
        // A note that would run as a spreadsheet formula is defused.
        assertThat(history[1]).contains(",'=cmd,");

        assertThat(files.get("library.csv")).contains(",completed,8.5,");
        assertThat(files.get("account.csv")).contains(user.getEmail()).doesNotContain(other.getEmail());
    }

    @Test
    @DisplayName("allows one export every few minutes")
    void rateLimited() throws Exception {
        mvc.perform(get("/api/v1/me/export").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/me/export").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    @Test
    @DisplayName("needs a signed-in user")
    void needsSignIn() throws Exception {
        mvc.perform(get("/api/v1/me/export")).andExpect(status().isUnauthorized());
    }
}

package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.support.TestIds;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public web profiles (#258): a page exists only when its owner turns it on,
 * shows only what they chose, and every other case is the same 404.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class PublicProfileOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private JdbcTemplate jdbc;

    private String seed;
    private String alice;
    private String handle;

    @BeforeEach
    void setUp() {
        seed = Long.toString(System.nanoTime() % 100_000_000L, 36);
        AppUser user = users.save(new AppUser("web-" + seed + "@example.com", "Alice Legal-Name"));
        alice = "Bearer " + tokens.issue(user, Instant.now()).token();
        handle = "web_" + seed;
    }

    private ResultActions save(String visibility, Boolean webProfile, Boolean shareWatching) throws Exception {
        StringBuilder body = new StringBuilder("{\"handle\":\"%s\",\"name\":\"Alice\",\"visibility\":\"%s\",\"acceptedGuidelinesVersion\":2"
                .formatted(handle, visibility));
        if (webProfile != null) {
            body.append(",\"webProfile\":").append(webProfile);
        }
        if (shareWatching != null) {
            body.append(",\"shareWatching\":").append(shareWatching);
        }
        return mvc.perform(put("/api/v1/social/me")
                .header(HttpHeaders.AUTHORIZATION, alice)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.append('}').toString()));
    }

    /** Anonymous: no Authorization header at all, as a browser or a Worker asks. */
    private ResultActions page(String h) throws Exception {
        return mvc.perform(get("/api/v1/public/profiles/" + h));
    }

    private long title(String name, String type, boolean adult) {
        return jdbc.queryForObject("""
                        INSERT INTO title (tmdb_id, title_type, primary_title, adult)
                        VALUES (?, ?, ?, ?) RETURNING id""",
                Long.class, TestIds.next(), type, name, adult);
    }

    private void watched(long titleId, Duration ago) {
        jdbc.update("""
                        INSERT INTO watch_event (user_id, title_id, watched_at, origin, created_at)
                        SELECT user_id, ?, ?, 'MANUAL', now() FROM social_profile WHERE handle = ?""",
                titleId, Timestamp.from(Instant.now().minus(ago)), handle);
    }

    private void favourite(long titleId, int position) {
        jdbc.update("""
                        INSERT INTO favourite_title (user_id, title_id, position)
                        SELECT user_id, ?, ? FROM social_profile WHERE handle = ?""",
                titleId, position, handle);
    }

    @Test
    @DisplayName("no page until the owner turns it on; saving without the setting leaves it as it was")
    void optIn() throws Exception {
        save("EVERYONE", null, null).andExpect(status().isOk()).andExpect(jsonPath("$.webProfile").value(false));
        page(handle).andExpect(status().isNotFound());

        save("EVERYONE", true, null).andExpect(jsonPath("$.webProfile").value(true));
        page(handle)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")))
                .andExpect(jsonPath("$.handle").value(handle))
                .andExpect(jsonPath("$.name").value("Alice"))
                .andExpect(jsonPath("$.stats.films").value(0))
                .andExpect(jsonPath("$.recent", hasSize(0)))
                // The account's own name never shows.
                .andExpect(content -> org.assertj.core.api.Assertions
                        .assertThat(content.getResponse().getContentAsString()).doesNotContain("Legal-Name"));
        page(handle.toUpperCase()).andExpect(status().isOk());

        save("EVERYONE", null, null).andExpect(jsonPath("$.webProfile").value(true));
        save("EVERYONE", false, null).andExpect(jsonPath("$.webProfile").value(false));
        page(handle).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Only me, a moderator's hide and an unknown handle are all the same 404")
    void privateIsNotFound() throws Exception {
        save("EVERYONE", true, null).andExpect(status().isOk());
        save("ONLY_ME", null, null).andExpect(jsonPath("$.webProfile").value(false));
        page(handle).andExpect(status().isNotFound());

        save("APPROVED", true, null).andExpect(jsonPath("$.webProfile").value(true));
        page(handle).andExpect(status().isOk());
        jdbc.update("""
                        INSERT INTO social_sanction (user_id, hidden_at, created_at)
                        SELECT user_id, now(), now() FROM social_profile WHERE handle = ?""", handle);
        page(handle).andExpect(status().isNotFound());
        jdbc.update("""
                        UPDATE social_sanction SET hidden_at = NULL, banned_at = now()
                        WHERE user_id = (SELECT user_id FROM social_profile WHERE handle = ?)""", handle);
        page(handle).andExpect(status().isNotFound());

        page("nobody_" + seed).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("shows favourites without adult titles, and recent watching only when shared with everyone")
    void content() throws Exception {
        save("EVERYONE", true, null).andExpect(status().isOk());
        long film = title("Heat " + seed, "MOVIE", false);
        long adult = title("Adult " + seed, "MOVIE", true);
        favourite(film, 0);
        favourite(adult, 1);
        watched(film, Duration.ofHours(1));

        page(handle)
                .andExpect(jsonPath("$.favourites", hasSize(1)))
                .andExpect(jsonPath("$.favourites[0].title").value("Heat " + seed))
                .andExpect(jsonPath("$.stats.films").value(1))
                // Watched before sharing was on: not shown.
                .andExpect(jsonPath("$.recent", hasSize(0)));

        save("EVERYONE", null, true).andExpect(jsonPath("$.shareWatching").value(true));
        jdbc.update("UPDATE social_profile SET share_watching_since = ? WHERE handle = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(2))), handle);
        page(handle)
                .andExpect(jsonPath("$.recent", hasSize(1)))
                .andExpect(jsonPath("$.recent[0].title").value("Heat " + seed))
                .andExpect(jsonPath("$.recent[0].watchedOn").exists())
                .andExpect(jsonPath("$.recent[0].episodeCount").value(0));

        // Followers only: the web page shows no watching, since not everyone could follow.
        save("APPROVED", null, null).andExpect(status().isOk());
        page(handle).andExpect(status().isOk()).andExpect(jsonPath("$.recent", hasSize(0)));
    }
}

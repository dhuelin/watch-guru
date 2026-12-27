package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.TestIds;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The favourite four: saved in order, replaced whole, validated, private to the user. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class FavouritesOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private String bearer;
    private String otherBearer;
    private Title a;
    private Title b;
    private Title c;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        AppUser user = users.save(new AppUser("fav-" + seed + "@example.com", "Fav"));
        AppUser other = users.save(new AppUser("fav-other-" + seed + "@example.com", "Other"));
        a = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Alpha " + seed));
        b = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Beta " + seed));
        c = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Gamma " + seed));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        otherBearer = "Bearer " + tokens.issue(other, Instant.now()).token();
    }

    private String body(long... ids) {
        StringBuilder json = new StringBuilder("{\"titleIds\":[");
        for (int i = 0; i < ids.length; i++) {
            json.append(i == 0 ? "" : ",").append(ids[i]);
        }
        return json.append("]}").toString();
    }

    @Test
    @DisplayName("an empty list for a new account")
    void emptyAtFirst() throws Exception {
        mvc.perform(get("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("saves in the chosen order and replaces the whole list")
    void savesInOrderAndReplaces() throws Exception {
        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(b.getId(), a.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].titleId").value(b.getId()))
                .andExpect(jsonPath("$[0].titleType").value("TV_SERIES"))
                .andExpect(jsonPath("$[1].titleId").value(a.getId()));

        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(c.getId())))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].titleId").value(c.getId()));

        // Somebody else's list is untouched.
        mvc.perform(get("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("refuses more than four, duplicates and unknown titles")
    void validates() throws Exception {
        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(a.getId(), a.getId())))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(a.getId(), b.getId(), c.getId(), 1, 2)))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(Long.MAX_VALUE)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("names come in the request's language, like the library's")
    void translatedNames() throws Exception {
        jdbc.update("insert into title_translation (title_id, language, primary_title, fetched_at) values (?, 'de', ?, now())",
                a.getId(), "Alpha auf Deutsch");
        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(a.getId())))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de-DE"))
                .andExpect(jsonPath("$[0].title").value("Alpha auf Deutsch"));
        mvc.perform(get("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en-US"))
                .andExpect(jsonPath("$[0].title").value(a.getPrimaryTitle()));
    }

    @Test
    @DisplayName("an empty list clears them, and a deleted title drops out")
    void clearsAndFollowsDeletes() throws Exception {
        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(a.getId(), b.getId())))
                .andExpect(status().isOk());
        titles.deleteById(a.getId());
        mvc.perform(get("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].titleId").value(b.getId()));

        mvc.perform(put("/api/v1/me/favourites").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("needs a signed-in user")
    void needsAuth() throws Exception {
        mvc.perform(get("/api/v1/me/favourites")).andExpect(status().isUnauthorized());
    }
}

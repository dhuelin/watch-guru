package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.jayway.jsonpath.JsonPath;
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
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What the API does with a viewing dated on a day still to come (#611). */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class FutureDatesOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private SeasonRepository seasons;
    @Autowired
    private EpisodeRepository episodes;

    private String bearer;
    private Episode pilot;
    private Title film;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        AppUser user = users.save(new AppUser("future-" + seed + "@example.com", "Review"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Future film " + seed));
        Title series = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Future show " + seed));
        Season one = seasons.save(new Season(series, 1));
        Episode episode = new Episode(one, 1);
        episode.setName("Pilot");
        episode.setAirDate(LocalDate.of(2020, 1, 1));
        pilot = episodes.save(episode);
    }

    private String body(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder call,
                        String json, int status) throws Exception {
        return mvc.perform(call.header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().is(status))
                .andReturn().getResponse().getContentAsString();
    }

    private void newestIsNow() throws Exception {
        String history = mvc.perform(get("/api/v1/me/history").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(Instant.parse(JsonPath.read(history, "$[0].watchedAt")))
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    @DisplayName("a mark from a phone whose clock is ahead counts as now, and is not refused")
    void markCountsAsNow() throws Exception {
        String ahead = Instant.now().plus(400, ChronoUnit.DAYS).toString();
        String mark = "{\"episodeId\":" + pilot.getId() + ",\"clientRef\":\"ahead\",\"watchedAt\":\"" + ahead + "\"}";

        body(post("/api/v1/me/watch-events/episode"), mark, 201);
        // Sent once more, as the queue does: still one viewing.
        body(post("/api/v1/me/watch-events/episode"), mark, 201);

        newestIsNow();
    }

    @Test
    @DisplayName("so do a film and a season")
    void otherMarksCountAsNow() throws Exception {
        String ahead = "\"watchedAt\":\"" + Instant.now().plus(400, ChronoUnit.DAYS) + "\"}";

        String logged = body(post("/api/v1/me/watch-events/movie"),
                "{\"titleId\":" + film.getId() + "," + ahead, 201);
        assertThat(Instant.parse(JsonPath.read(logged, "$.watchedAt")))
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/me/watch-events/{id}", ((Number) JsonPath.read(logged, "$.id")).longValue())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().is2xxSuccessful());

        body(post("/api/v1/me/watch-events/episodes/season"),
                "{\"titleId\":" + pilot.getTitle().getId() + ",\"seasonNumber\":1," + ahead, 200);
        newestIsNow();
    }

    @Test
    @DisplayName("up to an episode counts as now too")
    void upToCountsAsNow() throws Exception {
        body(post("/api/v1/me/watch-events/episodes/up-to"), "{\"episodeId\":" + pilot.getId()
                + ",\"watchedAt\":\"" + Instant.now().plus(400, ChronoUnit.DAYS) + "\"}", 200);
        newestIsNow();
    }

    @Test
    @DisplayName("correcting an entry to a day still to come is refused and changes nothing")
    void correctionIsRefused() throws Exception {
        String logged = body(post("/api/v1/me/watch-events/episode"), "{\"episodeId\":" + pilot.getId() + "}", 201);
        long id = ((Number) JsonPath.read(logged, "$.id")).longValue();

        body(patch("/api/v1/me/watch-events/{id}", id),
                "{\"watchedAt\":\"" + Instant.now().plus(3, ChronoUnit.DAYS) + "\"}", 400);
        newestIsNow();

        // Later today is not: the pickers send midday of the chosen day.
        body(patch("/api/v1/me/watch-events/{id}", id),
                "{\"watchedAt\":\"" + Instant.now().plus(3, ChronoUnit.HOURS) + "\"}", 200);
    }
}

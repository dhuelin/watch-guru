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
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class EpisodeReviewOverHttpTest {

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

    @Autowired
    private WatchEventRepository events;
    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private JdbcTemplate jdbc;

    private String bearer;
    private String otherBearer;
    private Episode pilot;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        AppUser user = users.save(new AppUser("review-" + seed + "@example.com", "Review"));
        AppUser other = users.save(new AppUser("review-other-" + seed + "@example.com", "Other"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        otherBearer = "Bearer " + tokens.issue(other, Instant.now()).token();
        Title series = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Review show " + seed));
        Season one = seasons.save(new Season(series, 1));
        Episode episode = new Episode(one, 1);
        episode.setName("Pilot");
        episode.setAirDate(LocalDate.of(2020, 1, 1));
        pilot = episodes.save(episode);
    }

    private void watch(String who) throws Exception {
        mvc.perform(post("/api/v1/me/watch-events/episode").header(HttpHeaders.AUTHORIZATION, who)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"episodeId\":" + pilot.getId() + "}"))
                .andExpect(status().isCreated());
    }

    private org.springframework.test.web.servlet.ResultActions review(String who, String json) throws Exception {
        return mvc.perform(put("/api/v1/me/watch-events/episodes/{id}/review", pilot.getId())
                .header(HttpHeaders.AUTHORIZATION, who)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    @Test
    @DisplayName("rates, sets a mood and a note on the latest viewing, and shows them in the history")
    void reviewsLatestViewing() throws Exception {
        watch(bearer);
        review(bearer, "{\"rating\":9,\"mood\":\"MIND_BLOWN\",\"note\":\"  What an ending  \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.episodeId").value(pilot.getId()))
                .andExpect(jsonPath("$.rating").value(9))
                .andExpect(jsonPath("$.mood").value("MIND_BLOWN"))
                .andExpect(jsonPath("$.note").value("What an ending"));

        mvc.perform(get("/api/v1/me/history").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$[0].rating").value(9))
                .andExpect(jsonPath("$[0].mood").value("MIND_BLOWN"));

        // Replaces all three: what is left out is cleared.
        review(bearer, "{\"rating\":4,\"note\":\" \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rating").value(4))
                .andExpect(jsonPath("$.mood").doesNotExist())
                .andExpect(jsonPath("$.note").doesNotExist());
    }

    @Test
    @DisplayName("a mark taken back with undo=true leaves no unwatched mark, an unwatching does (#479)")
    void undoOverHttp() throws Exception {
        String episode = "/api/v1/me/watch-events/episodes/" + pilot.getId();
        watch(bearer);
        remove(episode + "?undo=true");
        watch(bearer);
        Integer event = JsonPath.read(history(), "$[0].id");
        remove("/api/v1/me/watch-events/" + event + "?undo=true");
        assertThat(marks()).isZero();

        watch(bearer);
        remove(episode);
        assertThat(marks()).isEqualTo(1);
    }

    private void remove(String path) throws Exception {
        mvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isNoContent());
        assertThat(JsonPath.<List<?>>read(history(), "$")).isEmpty();
    }

    private Integer marks() {
        return jdbc.queryForObject("select count(*) from unwatched_mark where episode_id = ?",
                Integer.class, pilot.getId());
    }

    @Test
    @DisplayName("a rewatch is reviewed on its own, not on the first viewing")
    void rewatchIsSeparate() throws Exception {
        watch(bearer);
        review(bearer, "{\"rating\":6}").andExpect(status().isOk());
        watch(bearer);
        review(bearer, "{\"rating\":10}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rewatch").value(true));
    }

    @Test
    @DisplayName("an older viewing is reviewed by its own id, and only by its owner")
    void oneEntryOfTheHistory() throws Exception {
        watch(bearer);
        Integer first = JsonPath.read(history(), "$[0].id");
        watch(bearer);
        review(bearer, "{\"rating\":10}").andExpect(status().isOk());

        reviewEntry(otherBearer, first, "{\"rating\":1}").andExpect(status().isNotFound());
        reviewEntry(bearer, first, "{\"rating\":11}").andExpect(status().isBadRequest());
        reviewEntry(bearer, first, "{\"rating\":6,\"mood\":\"TENSE\",\"note\":\"First time\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(first))
                .andExpect(jsonPath("$.rating").value(6))
                .andExpect(jsonPath("$.mood").value("TENSE"))
                .andExpect(jsonPath("$.note").value("First time"));

        List<Integer> ratings = JsonPath.read(history(), "$[*].rating");
        assertThat(ratings).containsExactlyInAnyOrder(10, 6);
    }

    @Test
    @DisplayName("a new date and a new note saved at the same moment are both kept")
    void keepsWhatAnotherRequestSaved() throws Exception {
        watch(bearer);
        Integer id = JsonPath.read(history(), "$[0].id");
        Instant moved = Instant.parse("2026-01-02T20:00:00Z");

        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            WatchEvent read = events.findById(id.longValue()).orElseThrow();
            // Another request reads and commits before this one writes.
            CompletableFuture.runAsync(() -> {
                try {
                    reviewEntry(bearer, id, "{\"rating\":6,\"note\":\"Kept\"}").andExpect(status().isOk());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).join();
            read.setWatchedAt(moved);
        });

        WatchEvent saved = events.findById(id.longValue()).orElseThrow();
        assertThat(saved.getWatchedAt()).isEqualTo(moved);
        assertThat(saved.getNote()).isEqualTo("Kept");
        assertThat(saved.getRating().intValue()).isEqualTo(6);
    }

    private String history() throws Exception {
        return mvc.perform(get("/api/v1/me/history").header(HttpHeaders.AUTHORIZATION, bearer))
                .andReturn().getResponse().getContentAsString();
    }

    private org.springframework.test.web.servlet.ResultActions reviewEntry(String who, Integer id, String json)
            throws Exception {
        return mvc.perform(put("/api/v1/me/watch-events/{id}/review", id)
                .header(HttpHeaders.AUTHORIZATION, who)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    @Test
    @DisplayName("refuses ratings outside 1 to 10, long notes, unknown moods, and episodes not watched")
    void validates() throws Exception {
        watch(bearer);
        review(bearer, "{\"rating\":11}").andExpect(status().isBadRequest());
        review(bearer, "{\"rating\":0}").andExpect(status().isBadRequest());
        review(bearer, "{\"note\":\"" + "x".repeat(501) + "\"}").andExpect(status().isBadRequest());
        review(bearer, "{\"mood\":\"ANGRY\"}").andExpect(status().isBadRequest());
        review(otherBearer, "{\"rating\":5}").andExpect(status().isNotFound());
    }
}

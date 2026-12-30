package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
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
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The history page by page, as the apps read it (#514). */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class HistoryPagesOverHttpTest {

    /** One more than the most rows in one answer. */
    private static final int VIEWINGS = 201;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private WatchEventRepository events;

    private String bearer;
    private List<Long> newestFirst;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        AppUser user = users.save(new AppUser("pages-" + seed + "@example.com", "Pages"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Pages " + seed));
        Instant start = Instant.parse("2026-01-01T20:00:00.123456Z");
        List<WatchEvent> all = new ArrayList<>();
        for (int i = 0; i < VIEWINGS; i++) {
            // Three at a time in one instant, as a whole season is marked.
            all.add(new WatchEvent(user, film, start.plusSeconds(i / 3)));
        }
        newestFirst = events.saveAll(all).stream().map(WatchEvent::getId).toList().reversed();
    }

    private String ask(String query) throws Exception {
        return mvc.perform(get("/api/v1/me/history" + query).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    @DisplayName("read page after page by the last row, every viewing comes once and in order")
    void readsAllOfIt() throws Exception {
        List<Long> read = new ArrayList<>();
        String next = "?size=50";
        while (true) {
            String json = ask(next);
            List<Number> ids = JsonPath.read(json, "$[*].id");
            ids.forEach(id -> read.add(id.longValue()));
            if (ids.size() < 50) {
                break;
            }
            next = "?size=50&beforeId=" + ids.getLast() + "&beforeAt=" + JsonPath.<String>read(json, "$[-1].watchedAt");
        }
        assertThat(read).isEqualTo(newestFirst);
    }

    @Test
    @DisplayName("gives 200 rows at once, which the apps count on, and pages by number for older versions")
    void widePagesAndPageNumbers() throws Exception {
        List<Number> wide = JsonPath.read(ask("?size=200"), "$[*].id");
        assertThat(wide).hasSize(200);
        List<Number> rest = JsonPath.read(ask("?size=200&page=1"), "$[*].id");
        assertThat(rest).extracting(Number::longValue).containsExactly(newestFirst.getLast());
    }

    @Test
    @DisplayName("goes on from a viewing at a full minute, whose seconds Android leaves out")
    void aFullMinute() throws Exception {
        assertThat(JsonPath.<List<Number>>read(ask("?beforeId=1&beforeAt=2026-01-01T20:01Z&size=1"), "$[*].id"))
                .singleElement().extracting(Number::longValue).isNotEqualTo(newestFirst.getFirst());
        assertThat(JsonPath.<List<Number>>read(ask("?beforeId=1&beforeAt=2030-01-01T12:00Z&size=1"), "$[*].id"))
                .singleElement().extracting(Number::longValue).isEqualTo(newestFirst.getFirst());
    }

    @Test
    @DisplayName("half a cursor, or a date nobody can have, is refused rather than read as the first page")
    void halfACursor() throws Exception {
        for (String half : List.of("?beforeId=1", "?beforeAt=2026-01-01T20:00:00Z")) {
            mvc.perform(get("/api/v1/me/history" + half).header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/v1/me/history").header(HttpHeaders.AUTHORIZATION, bearer)
                        .param("beforeId", "1").param("beforeAt", "+999999999-12-31T00:00Z"))
                .andExpect(status().isBadRequest());
    }
}

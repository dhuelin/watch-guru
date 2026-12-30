package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The rows of a long preview go out in pages, to a client that asks for them (#520). */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class ImportPagesOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;

    private final JsonMapper json = JsonMapper.builder().build();

    private String bearer;
    private Title film;

    @BeforeEach
    void setUp() {
        long seed = TestIds.next();
        AppUser user = users.save(new AppUser("pages-" + seed + "@example.com", "Pages"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        // In the catalogue already, so that no row here waits for a provider.
        film = new Title(TestIds.next(), TitleType.MOVIE, "Heat " + seed);
        film.setImdbId("tt" + seed);
        film.setReleaseDate(LocalDate.of(1995, 12, 15));
        film = titles.save(film);
    }

    private String file(int rows) {
        StringBuilder file = new StringBuilder("title,year,type,watched_at\n");
        for (int i = 0; i < rows; i++) {
            file.append(film.getPrimaryTitle()).append(",1995,movie,")
                    .append(LocalDate.of(2010, 1, 1).plusDays(i)).append('\n');
        }
        return file.toString();
    }

    private JsonNode answer(MockHttpServletRequestBuilder request, int status) throws Exception {
        var response = mvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(status);
        return json.readTree(response.getContentAsString());
    }

    private JsonNode preview(int rows, boolean paged) throws Exception {
        return answer(post("/api/v1/me/imports/preview").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(
                        Map.of("content", file(rows), "stepwise", true, "paged", paged))), 200);
    }

    private JsonNode rows(String continuation, int from, int status) throws Exception {
        return answer(get("/api/v1/me/imports/preview/{it}/rows", continuation)
                .param("from", String.valueOf(from)), status);
    }

    private static List<String> refs(JsonNode answer) {
        List<String> refs = new ArrayList<>();
        answer.get("rows").forEach(row -> refs.add(row.get("sourceRef").asString()));
        return refs;
    }

    @Test
    @DisplayName("the pages together are the rows the whole answer has, and any can be asked for again")
    void pages() throws Exception {
        JsonNode whole = preview(4_500, false);
        assertThat(whole.path("continuation").isString()).isFalse();
        assertThat(refs(whole)).hasSize(4_500).doesNotHaveDuplicates();

        JsonNode first = preview(4_500, true);
        assertThat(first.get("pendingRows").asInt()).isZero();
        assertThat(first.get("totalRows").asInt()).isEqualTo(4_500);
        // Said once, and about all the rows.
        assertThat(first.get("warnings")).isEqualTo(whole.get("warnings"));
        String file = first.get("continuation").asString();
        List<String> got = new ArrayList<>(refs(first));
        assertThat(got).hasSize(2_000);

        // Asked twice, as after an answer that got lost.
        assertThat(rows(file, 2_000, 200)).isEqualTo(rows(file, 2_000, 200));
        while (got.size() < 4_500) {
            got.addAll(refs(rows(file, got.size(), 200)));
        }
        assertThat(got).isEqualTo(refs(whole));
        // The last one too, and past the end there is nothing.
        assertThat(rows(file, 4_000, 200)).isEqualTo(rows(file, 4_000, 200));
        assertThat(refs(rows(file, 4_500, 200))).isEmpty();
    }

    @Test
    @DisplayName("a file of one page comes whole, with nothing left to ask for")
    void onePage() throws Exception {
        JsonNode preview = preview(2_000, true);

        assertThat(preview.get("rows")).hasSize(2_000);
        assertThat(preview.path("continuation").isString()).isFalse();
    }

    @Test
    @DisplayName("the rows of a file are only for whoever sent it")
    void somebodyElse() throws Exception {
        String file = preview(2_001, true).get("continuation").asString();
        String owner = bearer;
        AppUser other = users.save(new AppUser("pages-other-" + TestIds.next() + "@example.com", "Other"));
        bearer = "Bearer " + tokens.issue(other, Instant.now()).token();
        rows(file, 0, 404);

        bearer = owner;
        rows(file, -1, 400);
        assertThat(refs(rows(file, 2_000, 200))).hasSize(1);
    }
}

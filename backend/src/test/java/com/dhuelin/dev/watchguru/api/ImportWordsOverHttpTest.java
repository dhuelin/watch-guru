package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.config.CatalogProperties;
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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What a preview says about a file comes in the language the app shows
 * (#424): the request's {@code Accept-Language}, as for the catalogue.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class ImportWordsOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private CatalogProperties catalog;

    private final JsonMapper json = JsonMapper.builder().build();

    private String bearer;
    private Title film;

    @BeforeEach
    void setUp() {
        long seed = TestIds.next();
        AppUser user = users.save(new AppUser("words-" + seed + "@example.com", "Words"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        // In the catalogue already, so that no row here waits for a provider.
        film = new Title(TestIds.next(), TitleType.MOVIE, "Heat " + seed);
        film.setImdbId("tt" + seed);
        film.setReleaseDate(LocalDate.of(1995, 12, 15));
        film = titles.save(film);
    }

    private ResultActions preview(String language, String content, String fileName) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", content);
        if (fileName != null) {
            body.put("fileName", fileName);
        }
        var request = post("/api/v1/me/imports/preview")
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body));
        if (language != null) {
            request.header(HttpHeaders.ACCEPT_LANGUAGE, language);
        }
        return mvc.perform(request).andExpect(status().isOk());
    }

    private String undated(int rows) {
        // With the year and without, so that two lines are not the same one.
        StringBuilder file = new StringBuilder("title,year,type\n");
        for (int i = 0; i < rows; i++) {
            file.append(film.getPrimaryTitle()).append(i % 2 == 0 ? ",1995" : ",").append(",movie\n");
        }
        return file.toString();
    }

    @Test
    @DisplayName("a note in German for an app in German, with the number's own form of the sentence")
    void german() throws Exception {
        preview("de-DE", undated(1), null)
                .andExpect(jsonPath("$.warnings",
                        hasItem("1 Zeile hat kein Datum. Sie wird als heute gesehen eingetragen.")));
        preview("de", undated(2), null)
                .andExpect(jsonPath("$.warnings",
                        hasItem("2 Zeilen haben kein Datum. Sie werden als heute gesehen eingetragen.")));
    }

    @Test
    @DisplayName("French and Portuguese, by the tag the apps send")
    void frenchAndPortuguese() throws Exception {
        preview("fr-FR", undated(2), null)
                .andExpect(jsonPath("$.warnings", hasItem(
                        "2 lignes n'ont pas de date. Elles seront enregistrées comme vues aujourd'hui.")));
        preview("pt-BR", undated(1), null)
                .andExpect(jsonPath("$.warnings",
                        hasItem("1 linha não tem data. Ela será registrada como assistida hoje.")));
    }

    @Test
    @DisplayName("English for an app in English, for no language at all and for one the app does not ship")
    void english() throws Exception {
        String note = "1 row has no date. It will be recorded as watched today.";
        preview("en-GB", undated(1), null).andExpect(jsonPath("$.warnings", hasItem(note)));
        preview(null, undated(1), null).andExpect(jsonPath("$.warnings", hasItem(note)));
        preview("it-IT", undated(1), null).andExpect(jsonPath("$.warnings", hasItem(note)));
    }

    @Test
    @DisplayName("every language the catalogue is offered in has its sentences")
    void sameLanguagesAsTheCatalogue() {
        assertThat(Words.LANGUAGES).containsExactlyInAnyOrderElementsOf(catalog.contentLanguages());
    }

    @Test
    @DisplayName("why a file could not be read, too")
    void problems() throws Exception {
        preview("es-ES", "Foo,Bar\n1,2\n", null)
                .andExpect(jsonPath("$.problems[0]", startsWith("Columnas no reconocidas: ")));
        preview("en-US", "Foo,Bar\n1,2\n", null)
                .andExpect(jsonPath("$.problems[0]", startsWith("Unrecognised columns: ")));
    }

    @Test
    @DisplayName("a title that could not be written, once however many rows it has, and what to do about it")
    void commit() throws Exception {
        String rows = """
                {"rows": [
                  {"sourceRef": "a:1", "titleId": %1$d, "episodeId": 9007199254740991, "titleText": "Severance"},
                  {"sourceRef": "a:2", "titleId": %1$d, "episodeId": 9007199254740991, "titleText": "Severance"},
                  {"sourceRef": "a:3", "titleId": %1$d, "episodeId": 9007199254740991, "titleText": "Heat"}]}
                """.formatted(film.getId());
        mvc.perform(post("/api/v1/me/imports")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de-DE")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rows))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failed").value(3))
                .andExpect(jsonPath("$.problems.length()").value(3))
                .andExpect(jsonPath("$.problems[0]").value("„Severance“ konnte nicht eingetragen werden."))
                .andExpect(jsonPath("$.problems[1]").value("„Heat“ konnte nicht eingetragen werden."))
                .andExpect(jsonPath("$.problems[2]").value(Words.sayIn("de", "import.rows_failed")));
    }

    @Test
    @DisplayName("a list nobody named gets its name in the language, and the note says which")
    void listName() throws Exception {
        String list = """
                Position,Const,Created,Modified,Description,Title,Original Title,URL,Title Type,IMDb Rating,Runtime (mins),Year,Genres,Num Votes,Release Date,Directors,Your Rating,Date Rated
                1,%s,2024-01-01,2024-01-01,,%s,%s,https://www.imdb.com/title/%s/,Movie,8.3,170,1995,Crime,700000,1995-12-15,Michael Mann,,
                """.formatted(film.getImdbId(), film.getPrimaryTitle(), film.getPrimaryTitle(), film.getImdbId());

        preview("de-DE", list, "ls012345678.csv")
                .andExpect(jsonPath("$.rows[0].sourceRef", startsWith("list:IMDb-Liste:")))
                .andExpect(jsonPath("$.warnings", hasItem(startsWith("Als IMDb-Liste gelesen: "))));
        preview("en-US", list, "ls012345678.csv")
                .andExpect(jsonPath("$.rows[0].sourceRef", startsWith("list:IMDb%20list:")));
    }
}

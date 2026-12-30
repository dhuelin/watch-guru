package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.config.ImportProperties;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.security.SecurityConfig;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.TestAuth;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What the commit endpoint accepts, and what it turns away.
 *
 * <p>A date can arrive as a date or as a date-time, because this project's own
 * two generated clients disagree about how to encode one, and the tests on
 * dates say which shapes are read and that this project's reader is the one
 * reading them (#528). A row missing its title id used to reach the writer,
 * where it became a 500 rather than the 400 it always was.
 */
@WebMvcTest(ImportController.class)
@Import({SecurityConfig.class, TrustedIssuers.class, AccessTokenIssuer.class,
        ImportCommitRequestTest.TestConfig.class})
class ImportCommitRequestTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class TestConfig {
        @Bean
        AuthProperties authProperties() {
            return TestAuth.properties();
        }

        @Bean
        ImportProperties importProperties() {
            return new ImportProperties(50, java.time.Duration.ofSeconds(20));
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ImportService imports;
    @MockitoBean
    private CurrentUserService currentUser;
    @MockitoBean
    private ContentLanguage language;

    private void signedIn() {
        AppUser user = new AppUser("importer@example.com", "Importer");
        user.setId(1L);
        when(currentUser.require()).thenReturn(user);
        when(imports.commit(any(), any())).thenReturn(new ImportService.Result(1, 0, 0, List.of()));
    }

    @SuppressWarnings("unchecked")
    private List<MatchedRow> committedRows() {
        ArgumentCaptor<List<MatchedRow>> rows = ArgumentCaptor.forClass(List.class);
        verify(imports).commit(any(), rows.capture());
        return rows.getValue();
    }

    @Test
    @DisplayName("a plain date is a date")
    void plainDate() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"watchedAt":"2024-01-15"}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).singleElement()
                .satisfies(row -> assertThat(row.row().watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15)));
    }

    @Test
    @DisplayName("a date-time is the same date, because the iOS client sends one")
    void dateTimeIsAccepted() throws Exception {
        // The Swift generator maps every date to Date and encodes it with an
        // ISO-8601 date-time formatter. Rejecting that would 400 every dated
        // row imported from an iPhone.
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"watchedAt":"2024-01-15T00:00:00Z"}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).singleElement()
                .satisfies(row -> assertThat(row.row().watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15)));
    }

    @Test
    @DisplayName("the date-time the iOS client really sends, with fractions of a second")
    void dateTimeWithFractions() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"watchedAt":"2024-01-15T00:00:00.000Z"}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).singleElement()
                .satisfies(row -> assertThat(row.row().watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15)));
    }

    @Test
    @DisplayName("a date-time with an offset is the day it names there")
    void dateTimeWithAnOffset() throws Exception {
        // The one shape that only this project's own date reader takes, so
        // this is the test that fails when the reader is not applied (#528):
        // it was a Jackson 2 class beside a Jackson 3 mapper, and the
        // mapper's own reader happened to take the shape above.
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"watchedAt":"2024-01-15T00:30:00+02:00"}]}
                                """))
                .andExpect(status().isOk());

        // 22:30 the evening before in UTC; the day meant is the one written.
        assertThat(committedRows()).singleElement()
                .satisfies(row -> assertThat(row.row().watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15)));
    }

    @Test
    @DisplayName("a date-time without an offset is the day it names")
    void dateTimeWithoutAnOffset() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"watchedAt":"2024-01-15T21:45:00"}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).singleElement()
                .satisfies(row -> assertThat(row.row().watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15)));
    }

    @Test
    @DisplayName("a row without a date has none, and so has one with an empty date")
    void noDate() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7},
                                         {"sourceRef":"wg:2","titleId":8,"watchedAt":null},
                                         {"sourceRef":"wg:3","titleId":9,"watchedAt":" "}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).hasSize(3)
                .allSatisfy(row -> assertThat(row.row().watchedAt()).isNull());
    }

    @Test
    @DisplayName("a lower-case t and z are read like the capitals, as RFC 3339 allows")
    void lowerCase() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"watchedAt":"2024-01-15t00:00:00z"},
                                         {"sourceRef":"wg:2","titleId":8,"watchedAt":"2024-01-15t21:45:00"}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).hasSize(2)
                .allSatisfy(row -> assertThat(row.row().watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15)));
    }

    @Test
    @DisplayName("spaces around a date are not part of it")
    void spacesAround() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"watchedAt":" 2024-01-15 "},
                                         {"sourceRef":"wg:2","titleId":8,"watchedAt":" 2024-01-15T00:00:00.000Z "}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).hasSize(2)
                .allSatisfy(row -> assertThat(row.row().watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15)));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("what is no date is a 400")
    @ValueSource(strings = {
            "\"tomorrow\"", "\"15.01.2024\"", "\"2024-13-01\"", "\"2023-02-29\"",
            // A date-time whose offset has no colon, which RFC 3339 asks for.
            "\"2024-01-15T00:00:00+0200\"",
            // Not strings: Jackson's own reader took a number for days since
            // 1970 and an array for year, month and day.
            "20240115", "[2024,1,15]", "[]", "true"})
    void notADate(String value) throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rows\":[{\"sourceRef\":\"wg:1\",\"titleId\":7,\"watchedAt\":" + value + "}]}"))
                .andExpect(status().isBadRequest());

        verify(imports, never()).commit(any(), any());
    }

    @Test
    @DisplayName("the season and episode of a row come back with it (#445)")
    void episodeIsCarried() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"netflix:1","titleId":7,"seasonNumber":5,"episodeName":"Ozymandias"},
                                         {"sourceRef":"wg:2","titleId":7,"seasonNumber":5,"episodeNumber":14},
                                         {"sourceRef":"wg:3","titleId":8}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).extracting(row -> row.row().isEpisode()).containsExactly(true, true, false);
        assertThat(committedRows().getFirst().row().episodeName()).isEqualTo("Ozymandias");
        assertThat(committedRows().get(1).row().episodeNumber()).isEqualTo(14);
    }

    @Test
    @DisplayName("a row with no title id is a 400, not a 500 further in")
    void missingTitleIdIsRejected() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1"}]}
                                """))
                .andExpect(status().isBadRequest());

        verify(imports, never()).commit(any(), any());
    }

    @Test
    @DisplayName("a rating outside the scale is a 400")
    void ratingOutOfRange() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"rating":11}]}
                                """))
                .andExpect(status().isBadRequest());

        verify(imports, never()).commit(any(), any());
    }

    @Test
    @DisplayName("the rating from the preview reaches the row that gets written")
    void ratingIsCarried() throws Exception {
        signedIn();

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"sourceRef":"wg:1","titleId":7,"rating":8.5}]}
                                """))
                .andExpect(status().isOk());

        assertThat(committedRows()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.MATCHED);
            assertThat(row.row().rating()).isEqualByComparingTo("8.5");
        });
    }

    @Test
    @DisplayName("a commit takes back the longest row a preview gives: a list row's id of 1,461 characters, a title of 512")
    void longestRow() throws Exception {
        signedIn();
        String rows = "{\"rows\":[{\"sourceRef\":\"%s\",\"titleId\":7,\"titleText\":\"%s\"}]}";

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rows.formatted("list:Mine:" + "r".repeat(1_451), "t".repeat(512))))
                .andExpect(status().isOk());
        assertThat(committedRows()).singleElement().satisfies(row -> {
            assertThat(row.row().sourceRef()).hasSize(1_461);
            assertThat(row.row().titleText()).hasSize(512);
        });

        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rows.formatted("list:Mine:" + "r".repeat(1_452), "t")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/me/imports").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rows.formatted("r", "t".repeat(513))))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("the id of any other row has room for 255 characters, a Watchlist row's too, and one that only starts like a list's")
    void longestRowThatIsNotOfAList() throws Exception {
        signedIn();
        String rows = "{\"rows\":[{\"sourceRef\":\"%s\",\"titleId\":7,\"titleText\":\"t\"}]}";

        for (String start : List.of("csv:", "watchlist:", "list:")) {
            mvc.perform(post("/api/v1/me/imports").with(jwt())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(rows.formatted(start + "r".repeat(255 - start.length()))))
                    .andExpect(status().isOk());
            mvc.perform(post("/api/v1/me/imports").with(jwt())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(rows.formatted(start + "r".repeat(256 - start.length()))))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    @DisplayName("no token means 401")
    void anonymous() throws Exception {
        mvc.perform(post("/api/v1/me/imports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rows\":[]}"))
                .andExpect(status().isUnauthorized());
    }
}

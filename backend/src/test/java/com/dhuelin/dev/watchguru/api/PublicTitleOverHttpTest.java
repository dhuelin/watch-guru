package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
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

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What a shared title's web page asks (#466), without signing in. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class PublicTitleOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    private long title(long tmdbId, String type, boolean adult) {
        return jdbc.queryForObject("""
                        INSERT INTO title (tmdb_id, title_type, primary_title, overview, poster_path,
                                           release_date, first_air_date, adult)
                        VALUES (?, ?, 'Severance', 'Work and life.', '/s.jpg',
                                CASE WHEN ? = 'MOVIE' THEN DATE '1995-12-15' END,
                                CASE WHEN ? = 'TV_SERIES' THEN DATE '2022-02-18' END, ?) RETURNING id""",
                Long.class, tmdbId, type, type, type, adult);
    }

    @Test
    @DisplayName("a title in the catalogue, by TMDB's number and kind, for anyone")
    void found() throws Exception {
        long tmdbId = TestIds.next();
        long id = title(tmdbId, "TV_SERIES", false);

        mvc.perform(get("/api/v1/public/titles/tv/" + tmdbId))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")))
                .andExpect(jsonPath("$.titleId").value(id))
                .andExpect(jsonPath("$.titleType").value("TV_SERIES"))
                .andExpect(jsonPath("$.title").value("Severance"))
                .andExpect(jsonPath("$.year").value(2022))
                .andExpect(jsonPath("$.posterUrl").value(endsWith("/s.jpg")))
                .andExpect(jsonPath("$.overview").value("Work and life."));
        // TMDB numbers films and series apart.
        mvc.perform(get("/api/v1/public/titles/movie/" + tmdbId)).andExpect(status().isNotFound());
        title(tmdbId, "MOVIE", false);
        mvc.perform(get("/api/v1/public/titles/movie/" + tmdbId)).andExpect(jsonPath("$.year").value(1995));
    }

    @Test
    @DisplayName("nothing for a title that is not there, is for adults only, or is of no known kind")
    void notFound() throws Exception {
        long adult = TestIds.next();
        title(adult, "MOVIE", true);
        mvc.perform(get("/api/v1/public/titles/movie/" + adult)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/titles/movie/" + TestIds.next())).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/titles/person/" + adult)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/titles/movie/heat")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/public/titles/movie/99999999999999999999")).andExpect(status().isBadRequest());
    }
}

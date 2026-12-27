package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.UpstreamUnavailableException;
import com.dhuelin.dev.watchguru.provider.model.ProviderCastMember;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class CastOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;

    @MockitoBean
    private MetadataProvider provider;

    private String bearer;
    private Title film;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        AppUser user = users.save(new AppUser("cast-" + seed + "@example.com", "Cast"));
        film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Cast film " + seed));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
    }

    @Test
    @DisplayName("lists the cast with headshots, and asks the provider once per title")
    void listsAndCaches() throws Exception {
        when(provider.cast(eq(TitleType.MOVIE), eq(film.getTmdbId()), any(), anyInt())).thenReturn(List.of(
                new ProviderCastMember(1, "Ada Actor", "The Lead", "/ada.jpg"),
                new ProviderCastMember(2, "Bo Bit", null, null)));

        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/api/v1/titles/{id}/cast", film.getId()).header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2))
                    .andExpect(jsonPath("$[0].name").value("Ada Actor"))
                    .andExpect(jsonPath("$[0].character").value("The Lead"))
                    .andExpect(jsonPath("$[0].profileUrl").value(org.hamcrest.Matchers.endsWith("/w185/ada.jpg")))
                    .andExpect(jsonPath("$[1].profileUrl").doesNotExist());
        }
        verify(provider, times(1)).cast(eq(TitleType.MOVIE), eq(film.getTmdbId()), any(), anyInt());
    }

    @Test
    @DisplayName("an unavailable provider gives an empty cast, and is asked again next time")
    void providerDown() throws Exception {
        when(provider.cast(any(), anyLong(), any(), anyInt()))
                .thenThrow(new UpstreamUnavailableException("down"));

        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/api/v1/titles/{id}/cast", film.getId()).header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));
        }
        verify(provider, times(2)).cast(any(), anyLong(), any(), anyInt());
    }

    @Test
    @DisplayName("an unknown title is a 404, and a signed-out caller a 401")
    void notFoundAndAuth() throws Exception {
        mvc.perform(get("/api/v1/titles/{id}/cast", Long.MAX_VALUE).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/titles/{id}/cast", film.getId()))
                .andExpect(status().isUnauthorized());
    }
}

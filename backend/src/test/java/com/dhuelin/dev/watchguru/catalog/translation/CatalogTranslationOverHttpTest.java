package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Genre;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.GenreRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.model.ProviderEpisode;
import com.dhuelin.dev.watchguru.provider.model.ProviderGenre;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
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
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The catalogue's own text in the app's language (#23), end to end.
 *
 * <p>The provider is a mock that speaks German. What is being pinned is what
 * the server does with that: the shared rows stay English, a German request
 * gets German wherever German exists and English wherever it does not, and an
 * English request is untouched.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class CatalogTranslationOverHttpTest {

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
    private GenreRepository genres;
    @Autowired
    private TranslationStore store;

    @MockitoBean
    private MetadataProvider provider;

    private String bearer;
    private Title series;
    private long genreTmdbId;
    private String englishName;
    private Episode pilot;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        AppUser user = users.save(new AppUser("lang-" + seed + "@example.com", "Lang"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();

        genreTmdbId = TestIds.next();
        Genre crime = genres.save(new Genre(genreTmdbId, "Crime"));

        englishName = "Breaking Bad " + seed;
        Title title = new Title(TestIds.next(), TitleType.TV_SERIES, englishName);
        title.setOriginalTitle(englishName);
        title.setOriginalLanguage("en");
        title.setTagline("Remember my name");
        title.setOverview("A chemistry teacher turns to crime.");
        title.setDetailFetchedAt(Instant.now().minusSeconds(60));
        title.getGenres().add(crime);
        series = titles.save(title);

        Season one = new Season(series, 1);
        one.setName("Season 1");
        one = seasons.save(one);
        pilot = episodes.save(episode(one, 1, "Pilot", "Walt is diagnosed."));
        episodes.save(episode(one, 2, "Cat's in the Bag...", "Walt and Jesse clean up."));
    }

    private static Episode episode(Season season, int number, String name, String overview) {
        Episode episode = new Episode(season, number);
        episode.setName(name);
        episode.setOverview(overview);
        episode.setAirDate(LocalDate.of(2008, 1, 20));
        return episode;
    }

    /** What TMDB answers for this series in German: some fields translated, some not. */
    private void providerSpeaksGerman() {
        ProviderTitleSummary summary = new ProviderTitleSummary(series.getTmdbId(), TitleType.TV_SERIES,
                "Breaking Bad (DE)", englishName, null, "Ein Chemielehrer wird kriminell.", null, null,
                "en", null, null, null, false, List.of(genreTmdbId));
        ProviderSeasonSummary season = new ProviderSeasonSummary(1L, 1, "Staffel 1", "", null, 2, null);
        when(provider.fetchDetail(TitleType.TV_SERIES, series.getTmdbId(), "de")).thenReturn(new ProviderTitleDetail(
                summary, null, "", null, null, null, 1, 2, null,
                List.of(new ProviderGenre(genreTmdbId, "Krimi")), List.of(season)));
        when(provider.fetchSeason(series.getTmdbId(), 1, "de")).thenReturn(new ProviderSeasonDetail(season, List.of(
                new ProviderEpisode(11L, 1, 1, "Der Anfang", "", null, null, null, null),
                new ProviderEpisode(12L, 1, 2, "Folge 2", "Walt und Jesse räumen auf.", null, null, null, null))));
    }

    @Test
    @DisplayName("a German request gets German where TMDB has it and English where it does not")
    void germanOverlay() throws Exception {
        providerSpeaksGerman();

        mvc.perform(get("/api/v1/titles/" + series.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de-DE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value("Breaking Bad (DE)"))
                .andExpect(jsonPath("$.overview").value("Ein Chemielehrer wird kriminell."))
                // TMDB had no German tagline, and an empty one must not blank the English.
                .andExpect(jsonPath("$.tagline").value("Remember my name"))
                .andExpect(jsonPath("$.genres[0].name").value("Krimi"))
                .andExpect(header().stringValues("Vary", org.hamcrest.Matchers.hasItem("Accept-Language")));

        // Opening the title costs one call; the seasons are left for the
        // episode list, the one screen that shows them.
        verify(provider, never()).fetchSeason(anyLong(), anyInt(), any());

        mvc.perform(get("/api/v1/titles/" + series.getId() + "/seasons")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de-DE,de;q=0.9,en;q=0.8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value("Breaking Bad (DE)"))
                .andExpect(jsonPath("$.seasons[0].name").value("Staffel 1"))
                .andExpect(jsonPath("$.seasons[0].episodes[0].name").value("Der Anfang"))
                .andExpect(jsonPath("$.seasons[0].episodes[0].overview").value("Walt is diagnosed."))
                // "Folge 2" is a placeholder, and the real English name beats it.
                .andExpect(jsonPath("$.seasons[0].episodes[1].name").value("Cat's in the Bag..."))
                .andExpect(jsonPath("$.seasons[0].episodes[1].overview").value("Walt und Jesse räumen auf."));

        // Fetched once: the seasons call found the translation fresh.
        verify(provider, times(1)).fetchDetail(any(), anyLong(), eq("de"));
    }

    @Test
    @DisplayName("the shared rows stay English, so an English request is unchanged afterwards")
    void canonicalUntouched() throws Exception {
        providerSpeaksGerman();
        mvc.perform(get("/api/v1/titles/" + series.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                .andExpect(status().isOk());

        assertThat(titles.findById(series.getId()).orElseThrow().getPrimaryTitle()).isEqualTo(englishName);

        mvc.perform(get("/api/v1/titles/" + series.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en-GB"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value(englishName))
                .andExpect(jsonPath("$.overview").value("A chemistry teacher turns to crime."))
                .andExpect(jsonPath("$.genres[0].name").value("Crime"));
        mvc.perform(get("/api/v1/titles/" + series.getId()).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value(englishName));
    }

    @Test
    @DisplayName("an English request never calls the provider for a translation")
    void englishCostsNothing() throws Exception {
        mvc.perform(get("/api/v1/titles/" + series.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en-US"))
                .andExpect(status().isOk());

        verify(provider, never()).fetchDetail(any(), anyLong(), any());
    }

    @Test
    @DisplayName("a provider that is down leaves the English text, not an error")
    void providerDownFallsBack() throws Exception {
        when(provider.fetchDetail(TitleType.TV_SERIES, series.getTmdbId(), "de"))
                .thenThrow(new MetadataProviderException("TMDB is down"));

        mvc.perform(get("/api/v1/titles/" + series.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value(englishName));
    }

    @Test
    @DisplayName("a name TMDB only has in the original script is not shown in place of the English one")
    void untranslatedOriginalNameIsSkipped() throws Exception {
        Title squid = new Title(series.getTmdbId() + 1, TitleType.MOVIE, "Squid Game " + System.nanoTime());
        squid.setOriginalTitle("오징어 게임");
        squid = titles.save(squid);
        ProviderTitleSummary summary = new ProviderTitleSummary(squid.getTmdbId(), TitleType.MOVIE,
                "오징어 게임", "오징어 게임", null, "Hunderte verschuldete Spieler...", null, null,
                "ko", null, null, null, false, List.of());
        when(provider.fetchDetail(TitleType.MOVIE, squid.getTmdbId(), "de")).thenReturn(new ProviderTitleDetail(
                summary, null, null, null, null, null, null, null, null, List.of(), List.of()));

        mvc.perform(get("/api/v1/titles/" + squid.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value(squid.getPrimaryTitle()))
                .andExpect(jsonPath("$.overview").value("Hunderte verschuldete Spieler..."));
    }

    @Test
    @DisplayName("a season that fails is retried in minutes, not after a week, and not on every request")
    void failedSeasonIsRetriedSoon() throws Exception {
        providerSpeaksGerman();
        when(provider.fetchSeason(series.getTmdbId(), 1, "de"))
                .thenThrow(new MetadataProviderException("TMDB is down"));

        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/api/v1/titles/" + series.getId() + "/seasons")
                            .header(HttpHeaders.AUTHORIZATION, bearer)
                            .header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.seasons[0].episodes[0].name").value("Pilot"));
        }

        verify(provider, times(1)).fetchSeason(series.getTmdbId(), 1, "de");
        Instant retryAt = store.title(series.getId(), "de").orElseThrow().episodesFetchedAt()
                .plus(java.time.Duration.ofDays(7));
        assertThat(retryAt).isBetween(Instant.now().plusSeconds(8 * 60), Instant.now().plusSeconds(11 * 60));
    }

    @Test
    @DisplayName("history and statistics show translated names")
    void listsAreTranslated() throws Exception {
        providerSpeaksGerman();
        mvc.perform(get("/api/v1/titles/" + series.getId() + "/seasons")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/me/watch-events/episode")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"episodeId\":" + pilot.getId() + "}"))
                .andExpect(status().is2xxSuccessful());

        mvc.perform(get("/api/v1/me/history")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].primaryTitle").value("Breaking Bad (DE)"))
                .andExpect(jsonPath("$[0].episodeName").value("Der Anfang"));
        mvc.perform(get("/api/v1/me/history").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].episodeName").value("Pilot"));
        mvc.perform(get("/api/v1/me/stats")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.topTitles[0].label").value("Breaking Bad (DE)"))
                .andExpect(jsonPath("$.byGenre[0].label").value("Krimi"));
    }

    @Test
    @DisplayName("adding a title in German translates it, and leaves the shared row English")
    void addingInGermanKeepsTheSharedRowEnglish() throws Exception {
        providerSpeaksGerman();

        mvc.perform(post("/api/v1/me/watchlist")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "de")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"titleType\":\"TV_SERIES\",\"providerId\":" + series.getTmdbId() + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title.primaryTitle").value("Breaking Bad (DE)"));

        // One call, for the German text; the shared row is never fetched in
        // the caller's language (it used to be, with the profile's).
        verify(provider, times(1)).fetchDetail(any(), anyLong(), any());
        verify(provider).fetchDetail(TitleType.TV_SERIES, series.getTmdbId(), "de");
        assertThat(titles.findById(series.getId()).orElseThrow().getPrimaryTitle()).isEqualTo(englishName);
    }

    @Test
    @DisplayName("a language the server does not offer gets English, and costs no provider call")
    void unofferedLanguageIsEnglish() throws Exception {
        mvc.perform(get("/api/v1/titles/" + series.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "ja"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value(englishName));

        verify(provider, never()).fetchDetail(any(), anyLong(), any());
    }
}

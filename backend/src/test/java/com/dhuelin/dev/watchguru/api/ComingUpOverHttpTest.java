package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.model.ProviderEpisode;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.streaming.domain.OfferType;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.domain.TitleAvailability;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.repository.TitleAvailabilityRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Coming up: the release calendar of the series in someone's library. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class ComingUpOverHttpTest {

    @Autowired private MockMvc mvc;
    @Autowired private AccessTokenIssuer tokens;
    @Autowired private AppUserRepository users;
    @Autowired private TitleRepository titles;
    @Autowired private SeasonRepository seasons;
    @Autowired private EpisodeRepository episodes;
    @Autowired private WatchlistItemRepository items;
    @Autowired private StreamingServiceRepository services;
    @Autowired private TitleAvailabilityRepository availability;
    @Autowired private CatalogService catalog;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @MockitoBean private MetadataProvider provider;

    // The user's zone, which is UTC for a new account: the server's default "today".
    private final LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
    private long seed;
    private AppUser user;
    private String bearer;

    @BeforeEach
    void setUp() {
        seed = System.nanoTime();
        user = users.save(new AppUser("coming-" + seed + "@example.com", "Calendar"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
    }

    @Test
    @DisplayName("lists library episodes airing in the window, in day order, with badges and the service")
    void listsTheWindow() throws Exception {
        Title running = series("Running " + seed, WatchStatus.WATCHING);
        Season two = seasons.save(new Season(running, 2));
        episode(two, 1, today.plusDays(1), null);
        episode(two, 2, today.plusDays(8), null);
        episode(two, 3, today.plusDays(15), "finale");
        episode(two, 4, today.plusDays(400), null);        // outside the window
        episode(seasons.save(new Season(running, 0)), 1, today.plusDays(2), null); // a special

        Title finished = series("Finished " + seed, WatchStatus.COMPLETED);
        Episode pilot = episode(seasons.save(new Season(finished, 1)), 1, today, null);
        jdbc.update("INSERT INTO episode_watch (user_id, episode_id, title_id) VALUES (?, ?, ?)",
                user.getId(), pilot.getId(), finished.getId());

        Title dropped = series("Dropped " + seed, WatchStatus.DROPPED);
        episode(seasons.save(new Season(dropped, 1)), 5, today.plusDays(3), null);

        StreamingService stream = services.save(new StreamingService("svc-" + seed, "Streamly " + seed));
        StreamingService rental = services.save(new StreamingService("rent-" + seed, "Aardvark Rentals " + seed));
        availability.save(new TitleAvailability(running, stream, user.getRegion(), OfferType.FLATRATE));
        availability.save(new TitleAvailability(running, rental, user.getRegion(), OfferType.RENT));

        mvc.perform(get("/api/v1/me/coming-up")
                        .param("from", today.toString())
                        .param("to", today.plusDays(30).toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].primaryTitle").value("Finished " + seed))
                .andExpect(jsonPath("$[0].kind").value("SERIES_PREMIERE"))
                .andExpect(jsonPath("$[0].serviceName").doesNotExist())
                .andExpect(jsonPath("$[0].watched").value(true))
                .andExpect(jsonPath("$[1].watched").value(false))
                .andExpect(jsonPath("$[1].code").value("S02E01"))
                .andExpect(jsonPath("$[1].kind").value("SEASON_PREMIERE"))
                .andExpect(jsonPath("$[1].airDate").value(today.plusDays(1).toString()))
                .andExpect(jsonPath("$[1].serviceName").value("Streamly " + seed))
                .andExpect(jsonPath("$[2].kind").value("EPISODE"))
                .andExpect(jsonPath("$[3].kind").value("SEASON_FINALE"))
                .andExpect(jsonPath("$[3].episodeName").value("Episode 3"));
    }

    @Test
    @DisplayName("defaults to today onwards, and refuses a backwards or over-wide window")
    void defaultsAndLimits() throws Exception {
        Title running = series("Defaults " + seed, WatchStatus.WATCHLIST);
        Season one = seasons.save(new Season(running, 1));
        episode(one, 1, today.minusDays(1), null);
        episode(one, 2, today.plusDays(89), null);

        mvc.perform(get("/api/v1/me/coming-up").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("S01E02"));

        mvc.perform(get("/api/v1/me/coming-up")
                        .param("from", today.toString()).param("to", today.minusDays(1).toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/me/coming-up")
                        .param("from", today.toString()).param("to", today.plusDays(201).toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("needs a signed-in user")
    void needsAuth() throws Exception {
        mvc.perform(get("/api/v1/me/coming-up")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("the nightly refresh picks running followed series and refetches only their current seasons")
    void refreshesCurrentSeasons() {
        Title running = series("Refresh " + seed, WatchStatus.WATCHING);
        Season old = seasons.save(new Season(running, 1));
        episode(old, 1, today.minusYears(2), null);
        Title ended = series("Ended " + seed, WatchStatus.WATCHING);
        ended.setProductionStatus("Ended");
        titles.save(ended);

        List<Long> due = titles.findFollowedRunningSeriesFetchedBefore(Instant.now(), Limit.unlimited());
        assertThat(due).contains(running.getId()).doesNotContain(ended.getId());
        assertThat(titles.countFollowedRunningSeriesFetchedBefore(Instant.now())).isEqualTo(due.size());

        // On the air, or about to be: those go first (#450).
        Title soon = series("Soon " + seed, WatchStatus.WATCHING);
        episode(seasons.save(new Season(soon, 1)), 1, today.plusDays(14), null);
        Title later = series("Later " + seed, WatchStatus.WATCHING);
        episode(seasons.save(new Season(later, 1)), 1, today.plusDays(15), null);
        assertThat(titles.findFollowedSeriesOnAirFetchedBefore(Instant.now(),
                today.minusDays(120), today.plusDays(14), Limit.unlimited()))
                .contains(soon.getId())
                .doesNotContain(running.getId(), ended.getId(), later.getId());

        ProviderSeasonSummary first = new ProviderSeasonSummary(1L, 1, "Season 1", null, today.minusYears(2), 1, null);
        ProviderSeasonSummary second = new ProviderSeasonSummary(2L, 2, "Season 2", null, today.plusDays(10), 2, null);
        when(provider.fetchDetail(eq(TitleType.TV_SERIES), eq(running.getTmdbId()), any()))
                .thenReturn(new ProviderTitleDetail(
                        new ProviderTitleSummary(running.getTmdbId(), TitleType.TV_SERIES, running.getPrimaryTitle(),
                                null, null, null, null, null, "en", null, null, null, false, List.of()),
                        null, null, null, "Returning Series", 45, 2, 3, null, List.of(), List.of(first, second)));
        when(provider.fetchSeason(eq(running.getTmdbId()), eq(2), any()))
                .thenReturn(new ProviderSeasonDetail(second, List.of(
                        new ProviderEpisode(91L, 2, 1, "Back", null, today.plusDays(10), 45, null, null, null),
                        new ProviderEpisode(92L, 2, 2, "Middle", null, today.plusDays(14), 45, null, null, "something_new"),
                        new ProviderEpisode(93L, 2, 3, "Out", null, today.plusDays(17), 45, null, null, "finale"))));

        catalog.refreshCurrentSeasons(running.getId());

        verify(provider, never()).fetchSeason(eq(running.getTmdbId()), eq(1), any());
        List<Episode> list = episodes.findByTitleIdOrderBySeasonNumberAscEpisodeNumberAsc(running.getId());
        assertThat(list).extracting(Episode::code).containsExactly("S01E01", "S02E01", "S02E02", "S02E03");
        // No label and an unknown label are both stored as none, not refused.
        assertThat(list.get(1).getEpisodeType()).isNull();
        assertThat(list.get(2).getEpisodeType()).isNull();
        assertThat(list.get(3).getEpisodeType()).isEqualTo("finale");
        assertThat(titles.findFollowedRunningSeriesFetchedBefore(Instant.now().minusSeconds(60), Limit.unlimited()))
                .doesNotContain(running.getId());
    }

    private Title series(String name, WatchStatus status) {
        Title title = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, name));
        items.save(new WatchlistItem(user, title, status));
        return title;
    }

    private Episode episode(Season season, int number, LocalDate airDate, String type) {
        Episode episode = new Episode(season, number);
        episode.setName("Episode " + number);
        episode.setAirDate(airDate);
        episode.setEpisodeType(type);
        return episodes.save(episode);
    }
}

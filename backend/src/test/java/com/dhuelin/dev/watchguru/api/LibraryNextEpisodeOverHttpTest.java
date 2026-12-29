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
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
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

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Library rows say where somebody is in a series (#289): the episode Up Next
 * would offer, as season and episode numbers, only for a series being
 * watched. Over HTTP, because the rows are mapped from entities loaded fresh.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class LibraryNextEpisodeOverHttpTest {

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
    private WatchlistItemRepository items;
    @Autowired
    private WatchlistService watchlist;
    @Autowired
    private JdbcTemplate jdbc;

    private AppUser user;
    private String bearer;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("next-" + seed + "@example.com", "Next"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
    }

    /**
     * A series with two seasons of three aired episodes each, plus a special
     * (returned last) and one episode not aired yet.
     */
    private List<Episode> series(String name, WatchStatus status) {
        Title title = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, name));
        List<Episode> aired = new ArrayList<>();
        for (int s = 1; s <= 2; s++) {
            Season season = seasons.save(new Season(title, s));
            for (int e = 1; e <= 3; e++) {
                Episode episode = new Episode(season, e);
                episode.setAirDate(LocalDate.now().minusDays(100 - s * 10L - e));
                aired.add(episodes.save(episode));
            }
        }
        Episode special = new Episode(seasons.save(new Season(title, 0)), 1);
        special.setAirDate(LocalDate.now().minusDays(50));
        Episode upcoming = new Episode(seasons.save(new Season(title, 3)), 1);
        upcoming.setAirDate(LocalDate.now().plusDays(7));
        episodes.save(upcoming);
        items.save(new WatchlistItem(user, title, status));
        aired.add(episodes.save(special));
        return aired;
    }

    @Test
    @DisplayName("a series being watched shows the episode after the last one watched")
    void watchingShowsNext() throws Exception {
        List<Episode> aired = series("Watching " + System.nanoTime(), WatchStatus.WATCHING);
        // S02E01, after a gap in season one: next is S02E02, as Up Next says.
        watchlist.logEpisodeWatched(user.getId(), aired.get(3).getId(), Instant.now(), null);

        mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].progress.watchedEpisodes").value(1))
                .andExpect(jsonPath("$[0].progress.nextSeasonNumber").value(2))
                .andExpect(jsonPath("$[0].progress.nextEpisodeNumber").value(2));
    }

    @Test
    @DisplayName("each series on a page gets its own place; a caught-up one and specials give none")
    void eachSeriesItsOwn() throws Exception {
        String first = "First " + System.nanoTime();
        String second = "Second " + System.nanoTime();
        String caughtUp = "Caught up " + System.nanoTime();
        List<Episode> a = series(first, WatchStatus.WATCHING);
        List<Episode> b = series(second, WatchStatus.WATCHING);
        List<Episode> c = series(caughtUp, WatchStatus.WATCHING);
        Instant now = Instant.now();
        watchlist.logEpisodeWatched(user.getId(), a.get(0).getId(), now.minusSeconds(60), null);
        watchlist.logEpisodeWatched(user.getId(), b.get(4).getId(), now.minusSeconds(50), null);
        // The special watched last is not where somebody is.
        watchlist.logEpisodeWatched(user.getId(), b.get(6).getId(), now.minusSeconds(40), null);
        // The latest aired episode watched: caught up, whatever came before.
        watchlist.logEpisodeWatched(user.getId(), c.get(5).getId(), now.minusSeconds(30), null);

        mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.title.primaryTitle == '" + first + "')].progress.nextSeasonNumber").value(1))
                .andExpect(jsonPath("$[?(@.title.primaryTitle == '" + first + "')].progress.nextEpisodeNumber").value(2))
                .andExpect(jsonPath("$[?(@.title.primaryTitle == '" + second + "')].progress.nextSeasonNumber").value(2))
                .andExpect(jsonPath("$[?(@.title.primaryTitle == '" + second + "')].progress.nextEpisodeNumber").value(3))
                .andExpect(jsonPath("$[?(@.title.primaryTitle == '" + caughtUp + "')].progress.nextSeasonNumber").isEmpty());
    }

    @Test
    @DisplayName("a Watched series shows the episode that aired since it was finished (#401)")
    void watchedShowsWhatAiredSince() throws Exception {
        List<Episode> aired = series("Returned " + System.nanoTime(), WatchStatus.WATCHING);
        Long titleId = aired.getFirst().getTitle().getId();
        watchlist.markWatched(user.getId(),
                items.findByUserIdAndTitleId(user.getId(), titleId).orElseThrow().getId());

        // Just finished: everything aired is ticked, so there is no place.
        mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$[0].progress.nextSeasonNumber").doesNotExist());

        // Ten days on, the third season has started.
        jdbc.update("update watchlist_item set completed_at = ? where user_id = ? and title_id = ?",
                Timestamp.from(Instant.now().minus(10, ChronoUnit.DAYS)), user.getId(), titleId);
        Episode premiere = episodes.findByTitleIdOrderBySeasonNumberAscEpisodeNumberAsc(titleId).stream()
                .filter(e -> e.getSeasonNumber() == 3)
                .findFirst().orElseThrow();
        premiere.setAirDate(LocalDate.now().minusDays(1));
        episodes.save(premiere);

        mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$[0].progress.watchedEpisodes").value(6))
                .andExpect(jsonPath("$[0].progress.airedEpisodes").value(7))
                .andExpect(jsonPath("$[0].progress.nextSeasonNumber").value(3))
                .andExpect(jsonPath("$[0].progress.nextEpisodeNumber").value(1));
    }

    @Test
    @DisplayName("a series on the Watchlist has counts but no place")
    void watchlistHasNoNext() throws Exception {
        series("Saved " + System.nanoTime(), WatchStatus.WATCHLIST);

        mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].progress.airedEpisodes").value(6))
                .andExpect(jsonPath("$[0].progress.nextSeasonNumber").doesNotExist());
    }
}

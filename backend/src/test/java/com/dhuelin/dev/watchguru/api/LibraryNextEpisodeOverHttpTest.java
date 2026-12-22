package com.dhuelin.dev.watchguru.api;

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
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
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

    private AppUser user;
    private String bearer;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("next-" + seed + "@example.com", "Next"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
    }

    /** A series with two seasons of three aired episodes each, plus one not aired. */
    private List<Episode> series(String name, WatchStatus status) {
        Title title = titles.save(new Title(9_600_000L + System.nanoTime() % 100_000, TitleType.TV_SERIES, name));
        List<Episode> aired = new ArrayList<>();
        for (int s = 1; s <= 2; s++) {
            Season season = seasons.save(new Season(title, s));
            for (int e = 1; e <= 3; e++) {
                Episode episode = new Episode(season, e);
                episode.setAirDate(LocalDate.now().minusDays(100 - s * 10L - e));
                aired.add(episodes.save(episode));
            }
        }
        Episode upcoming = new Episode(seasons.save(new Season(title, 3)), 1);
        upcoming.setAirDate(LocalDate.now().plusDays(7));
        episodes.save(upcoming);
        items.save(new WatchlistItem(user, title, status));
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
    @DisplayName("a series on the Watchlist has counts but no place")
    void watchlistHasNoNext() throws Exception {
        series("Saved " + System.nanoTime(), WatchStatus.WATCHLIST);

        mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].progress.airedEpisodes").value(6))
                .andExpect(jsonPath("$[0].progress.nextSeasonNumber").doesNotExist());
    }
}

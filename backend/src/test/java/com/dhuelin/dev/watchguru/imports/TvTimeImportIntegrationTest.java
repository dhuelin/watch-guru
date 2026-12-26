package com.dhuelin.dev.watchguru.imports;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A TV Time export, end to end, on the trimmed sample files in
 * {@code src/test/resources/imports}.
 *
 * <p>The provider is a mock that only answers "which TMDB id is TVDB id X":
 * every title is already in the catalogue, so nothing else is asked.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class TvTimeImportIntegrationTest {

    @Autowired
    private ImportService imports;
    @Autowired
    private com.dhuelin.dev.watchguru.imports.service.ImportMatcher matcher;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private SeasonRepository seasons;
    @Autowired
    private EpisodeRepository episodes;
    @Autowired
    private WatchEventRepository watchEvents;
    @Autowired
    private WatchlistItemRepository items;

    @MockitoBean
    private MetadataProvider provider;

    private AppUser user;
    private Title finalSpace;
    private Title dateALive;
    private Title slime;
    private Title jurassicPark;
    private Title wildRobot;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("tvtime-" + seed + "@example.com", "TV Time"));
        long base = TestIds.block(10);

        // Names made unique per run: matching here must come from the ids,
        // never from a name that happens to be in a shared test database.
        finalSpace = series(base + 1, "Final Space " + seed, 1, 2);
        dateALive = series(base + 2, "Date A Live " + seed, 1, 1);
        slime = series(base + 3, "Slime " + seed, 1, 3);
        jurassicPark = movie(base + 4, "Jurassic Park III " + seed, "tt0163025");
        wildRobot = movie(base + 5, "The Wild Robot " + seed, "tt29623480");

        when(provider.findByExternalId(eq(TitleType.TV_SERIES), eq(MetadataProvider.ExternalSource.TVDB), anyString()))
                .thenReturn(Optional.empty());
        when(provider.search(anyString(), org.mockito.ArgumentMatchers.anyInt(), any()))
                .thenReturn(new com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage(List.of(), 1, 0, 0));
        tvdb("332353", finalSpace);
        tvdb("264663", dateALive);
        tvdb("352408", slime);
    }

    private void tvdb(String id, Title title) {
        when(provider.findByExternalId(TitleType.TV_SERIES, MetadataProvider.ExternalSource.TVDB, id))
                .thenReturn(Optional.of(title.getTmdbId()));
    }

    private Title series(long tmdbId, String name, int seasonNumber, int episodeCount) {
        Title title = new Title(tmdbId, TitleType.TV_SERIES, name);
        title.setDetailFetchedAt(Instant.now());
        title = titles.save(title);
        Season season = seasons.save(new Season(title, seasonNumber));
        for (int i = 1; i <= episodeCount; i++) {
            episodes.save(new Episode(season, i));
        }
        return title;
    }

    /**
     * IMDb ids are unique in the catalogue, and another test may have saved
     * the same film; reuse it rather than collide.
     */
    private Title movie(long tmdbId, String name, String imdbId) {
        return titles.findByImdbId(imdbId).orElseGet(() -> {
            Title title = new Title(tmdbId, TitleType.MOVIE, name);
            title.setImdbId(imdbId);
            title.setDetailFetchedAt(Instant.now());
            return titles.save(title);
        });
    }

    private static String resource(String name) {
        try (var in = TvTimeImportIntegrationTest.class.getResourceAsStream("/imports/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private long eventCount() {
        return watchEvents.findByUserIdOrderByWatchedAtDesc(user.getId(), PageRequest.of(0, 50)).getTotalElements();
    }

    private static List<MatchedRow> matched(ImportService.Preview preview) {
        return preview.rows().stream().filter(r -> r.status() == MatchStatus.MATCHED).toList();
    }

    @Test
    @DisplayName("series: watched episodes become viewings, an unstarted series goes to the Watchlist")
    void series() {
        ImportService.Preview preview = imports.preview(user, resource("tvtime-series-sample.json"), 50);

        assertThat(preview.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(preview.rows()).allSatisfy(r -> assertThat(r.status()).isEqualTo(MatchStatus.MATCHED));
        assertThat(preview.rows()).hasSize(5);
        assertThat(preview.warnings()).anyMatch(w -> w.contains("special"));
        assertThat(preview.pendingRows()).isZero();
        assertThat(preview.continuation()).isNull();
        // Once per series, not once per episode.
        verify(provider, times(1)).findByExternalId(TitleType.TV_SERIES, MetadataProvider.ExternalSource.TVDB, "332353");

        ImportService.Result result = imports.commit(user, matched(preview));

        assertThat(result.imported()).isEqualTo(5);
        assertThat(result.failed()).isZero();
        assertThat(eventCount()).isEqualTo(4);
        assertThat(items.findByUserIdAndTitleId(user.getId(), dateALive.getId()))
                .hasValueSatisfying(item -> assertThat(item.getStatus()).isEqualTo(WatchStatus.WATCHLIST));
        assertThat(items.findByUserIdAndTitleId(user.getId(), finalSpace.getId())).isPresent();

        // The same file again writes nothing.
        ImportService.Preview again = imports.preview(user, resource("tvtime-series-sample.json"), 50);
        assertThat(again.alreadyImported()).isEqualTo(4);
        ImportService.Result second = imports.commit(user, matched(again));
        assertThat(second.imported()).isZero();
        assertThat(eventCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("movies: matched by IMDb id; one not watched yet goes to the Watchlist without a viewing")
    void movies() {
        ImportService.Preview preview = imports.preview(user, resource("tvtime-movies-sample.json"), 50);

        assertThat(preview.rows()).filteredOn(r -> r.titleId() != null && r.titleId().equals(jurassicPark.getId()))
                .singleElement().satisfies(r -> assertThat(r.status()).isEqualTo(MatchStatus.MATCHED));
        assertThat(preview.rows()).filteredOn(r -> r.titleId() != null && r.titleId().equals(wildRobot.getId()))
                .singleElement().satisfies(r -> assertThat(r.row().isWatchlistOnly()).isTrue());
        // A Watchlist row has no date, and is not "watched today".
        assertThat(preview.warnings()).noneMatch(w -> w.contains("no date"));

        imports.commit(user, matched(preview));

        assertThat(items.findByUserIdAndTitleId(user.getId(), wildRobot.getId()))
                .hasValueSatisfying(item -> assertThat(item.getStatus()).isEqualTo(WatchStatus.WATCHLIST));
        assertThat(watchEvents.findByUserIdOrderByWatchedAtDesc(user.getId(), PageRequest.of(0, 50)).getContent())
                .noneMatch(e -> e.getTitle().getId().equals(wildRobot.getId()));
    }

    @Test
    @DisplayName("a file bigger than one request's lookups is matched in batches from the copy the server kept")
    void batches() {
        // One lookup per request: three series means three requests.
        ImportService.Preview first = imports.start(user, resource("tvtime-series-sample.json"), 1, null, true);

        assertThat(first.continuation()).isNotNull();
        assertThat(first.pendingRows()).isPositive();
        assertThat(first.totalRows()).isEqualTo(5);
        assertThat(first.rows()).isEmpty();

        ImportService.Preview next = first;
        int requests = 1;
        while (next.continuation() != null) {
            next = imports.resume(user, next.continuation(), 1, Duration.ofSeconds(20));
            requests++;
            assertThat(requests).isLessThan(10);
        }

        assertThat(next.pendingRows()).isZero();
        assertThat(next.rows()).hasSize(5).allSatisfy(r -> assertThat(r.status()).isEqualTo(MatchStatus.MATCHED));
        assertThat(requests).isEqualTo(3);
        verify(provider, times(3)).findByExternalId(eq(TitleType.TV_SERIES), any(), anyString());

        // Finished: the kept copy is gone.
        String done = first.continuation();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> imports.resume(user, done, 1, Duration.ofSeconds(20)))
                .isInstanceOf(com.dhuelin.dev.watchguru.common.NotFoundException.class);
    }

    @Test
    @DisplayName("a series TMDB does not know by its TVDB id is reported, never matched by name")
    void unknownTvdbIdIsNotGuessedByName() {
        // finalSpace's name is in the catalogue, but this TVDB id is not.
        String json = """
                [{"uuid": "u-1", "id": {"tvdb": 999999001, "imdb": null}, "title": "%s",
                  "status": "up_to_date", "seasons": [{"number": 1, "is_specials": false, "episodes": [
                    {"id": {"tvdb": 999999002}, "number": 1, "is_watched": true,
                     "watched_at": "2022-01-01T10:00:00Z"}]}]}]
                """.formatted(finalSpace.getPrimaryTitle());

        ImportService.Preview preview = imports.preview(user, json, 50);

        assertThat(preview.rows()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED);
            assertThat(row.note()).contains("TVDB id 999999001");
        });
    }

    @Test
    @DisplayName("out of lookups, a TVDB row waits for the next batch instead of matching by name")
    void outOfLookupsWaits() {
        String json = """
                [{"uuid": "u-2", "id": {"tvdb": 332353, "imdb": null}, "title": "%s",
                  "status": "up_to_date", "seasons": [{"number": 1, "is_specials": false, "episodes": [
                    {"id": {"tvdb": 999999003}, "number": 1, "is_watched": true,
                     "watched_at": "2022-01-01T10:00:00Z"}]}]}]
                """.formatted(finalSpace.getPrimaryTitle());

        ImportService.Preview first = imports.start(user, json, 0, null, true);

        assertThat(first.pendingRows()).isZero();
        assertThat(first.continuation()).isNull();
        assertThat(first.rows()).singleElement()
                .satisfies(row -> assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED));
    }

    @Test
    @DisplayName("a provider failure never holds a history sync's cursor: it is pending for batches only")
    void providerFailureDoesNotStopASync() {
        when(provider.fetchDetail(any(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenThrow(new com.dhuelin.dev.watchguru.provider.MetadataProviderException("404"));
        var row = new com.dhuelin.dev.watchguru.imports.domain.ImportRow("plex:1", "Gone", null, null,
                TitleType.MOVIE, null, null, null, null, null, 987_654_321L);

        var counted = matcher.matchCounting(List.of(row), 5);

        assertThat(counted.firstRefused()).isEqualTo(-1);
        assertThat(counted.refused()).containsExactly(0);
        assertThat(counted.rows()).singleElement()
                .satisfies(r -> assertThat(r.status()).isEqualTo(MatchStatus.UNMATCHED));
    }
}

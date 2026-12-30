package com.dhuelin.dev.watchguru.imports;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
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
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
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
        when(provider.search(anyString(), anyInt(), any()))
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

    /** A row that carries a name and nothing else, as a media server sends an episode. */
    private static ImportRow byName(String name) {
        return new ImportRow("test:" + name, name, null, null, TitleType.TV_SERIES, 1, 1, null, null, null);
    }

    @Test
    @DisplayName("a short name finds its series among many that contain it, without asking the provider")
    void shortName() {
        String name = "Yo" + Long.toString(TestIds.next(), 36);
        for (int i = 0; i < 30; i++) {
            titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, name + " and " + i));
        }
        Title you = series(TestIds.next(), name, 1, 1);
        Title translated = series(TestIds.next(), "Du " + name, 1, 1);
        translated.setOriginalTitle(name + " Original");
        titles.save(translated);

        List<MatchedRow> rows = matcher.match(List.of(byName(name.toUpperCase(Locale.ROOT)),
                byName(" " + name + " original ")), 0);

        assertThat(rows).extracting(MatchedRow::status).containsOnly(MatchStatus.MATCHED);
        assertThat(rows).extracting(MatchedRow::titleId).containsExactly(you.getId(), translated.getId());
        verify(provider, never()).search(anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("a provider that cannot be reached is said as such, not as a title that does not exist")
    void providerDownByName() {
        when(provider.search(anyString(), anyInt(), any()))
                .thenThrow(new MetadataProviderException("down", null, true));

        var counted = matcher.matchCounting(List.of(byName("Unheard of " + TestIds.next())), 5);

        assertThat(counted.unreachable()).containsExactly(0);
        assertThat(counted.rows().getFirst().status()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(counted.rows().getFirst().note()).contains("could not be reached");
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
    @DisplayName("TV Time's own export ZIP: episodes by TheTVDB id, a film by name and year, and nothing "
            + "twice when TV Time Out's file follows")
    void ownExport() throws Exception {
        // The export names a film and gives no id: it is found by name and year.
        Title film = new Title(TestIds.next(), TitleType.MOVIE, "Own Export Film " + TestIds.next());
        film.setReleaseDate(java.time.LocalDate.of(1995, 12, 15));
        film.setDetailFetchedAt(Instant.now());
        film = titles.save(film);

        String series = "key,series_name,s_id,is_followed,is_for_later,is_archived,most_recent_ep_watched,"
                + "season_number,episode_number,ep_id,is_special,created_at,updated_at\n"
                + "user-series-332353,%1$s,332353,true,false,false,,,,,,,\n"
                + "watch-episode-6218771,%1$s,332353,,,,,1,1,6218771,false,2021-09-22 13:48:27,2021-09-22 13:48:27\n"
                + "watch-episode-6537947,%1$s,332353,,,,,1,2,6.537947e+06,false,2021-09-22 13:48:27,2021-09-22 13:48:27\n"
                + "user-series-264663,%2$s,264663,true,true,false,,,,,,,\n";
        String films = "key,type,entity_type,uuid,movie_name,release_date,rewatch_count,created_at,updated_at\n"
                + "follow-0a1b-0,follow,movie,0a1b,%1$s,1995-12-15 00:00:00,,2022-05-05 09:00:00,2022-05-05 09:00:00\n"
                + "watch-0a1b-0,watch,movie,0a1b,%1$s,1995-12-15 00:00:00,0,2022-05-05 21:00:00,2022-05-05 21:00:00\n";
        var bytes = new java.io.ByteArrayOutputStream();
        try (var out = new java.util.zip.ZipOutputStream(bytes)) {
            out.putNextEntry(new java.util.zip.ZipEntry("tracking-prod-records-v2.csv"));
            out.write(series.formatted("Final Space", "Date A Live").getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new java.util.zip.ZipEntry("tracking-prod-records.csv"));
            out.write(films.formatted(film.getPrimaryTitle()).getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            // The older list of the same two episodes: nothing new in it.
            out.putNextEntry(new java.util.zip.ZipEntry("seen_episode_source.csv"));
            out.write(("episode_season_number,episode_number,episode_id,created_at,updated_at,tv_show_name\n"
                    + "1,1,6218771,2021-09-22 13:48:27,2021-09-22 13:48:27,Final Space\n"
                    + "1,2,6537947,2021-09-22 13:48:27,2021-09-22 13:48:27,Final Space\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }

        ImportService.Preview preview = imports.start(user,
                com.dhuelin.dev.watchguru.imports.service.ImportParser.parseZip(bytes.toByteArray()), 50, null, false);

        assertThat(preview.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(preview.problems()).isEmpty();
        assertThat(preview.rows()).hasSize(4)
                .allSatisfy(r -> assertThat(r.status()).isEqualTo(MatchStatus.MATCHED));
        Long filmId = film.getId();
        assertThat(preview.rows()).filteredOn(r -> filmId.equals(r.titleId())).singleElement()
                .satisfies(r -> assertThat(r.row().watchedAt()).isEqualTo(java.time.LocalDate.of(2022, 5, 5)));
        // The series by their ids, once each; the names in the file are not
        // the names in this catalogue.
        verify(provider, times(1)).findByExternalId(TitleType.TV_SERIES, MetadataProvider.ExternalSource.TVDB, "332353");
        verify(provider, times(1)).findByExternalId(TitleType.TV_SERIES, MetadataProvider.ExternalSource.TVDB, "264663");

        ImportService.Result result = imports.commit(user, matched(preview));

        assertThat(result.imported()).isEqualTo(4);
        assertThat(result.failed()).isZero();
        assertThat(eventCount()).isEqualTo(3);
        assertThat(items.findByUserIdAndTitleId(user.getId(), dateALive.getId()))
                .hasValueSatisfying(item -> assertThat(item.getStatus()).isEqualTo(WatchStatus.WATCHLIST));

        // TV Time Out's file of the same account afterwards: the two episodes
        // carry the references they have here, and only the third series'
        // two episodes are new.
        ImportService.Preview out = imports.preview(user, resource("tvtime-series-sample.json"), 50);
        assertThat(out.alreadyImported()).isEqualTo(2);
        imports.commit(user, matched(out));
        assertThat(eventCount()).isEqualTo(5);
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
    @DisplayName("a name the provider does not know is asked for once, over all rows and batches")
    void unknownNameIsAskedOnce() {
        long seed = TestIds.next();
        String csv = "Title,Date\n"
                + ("\"Unheard of %1$d: Season 1: Pilot\",1/2/22\n"
                + "\"Unheard of %1$d: Season 1: Second\",2/2/22\n"
                + "\"Unknown too %1$d\",3/2/22\n"
                + "\"Unheard of %1$d: Season 1: Third\",4/2/22\n").formatted(seed);

        ImportService.Preview next = imports.start(user, csv, 1, null, true);
        assertThat(next.continuation()).isNotNull();
        // The two rows before the first that needs a second lookup.
        assertThat(next.pendingRows()).isEqualTo(2);
        while (next.continuation() != null) {
            next = imports.resume(user, next.continuation(), 1, Duration.ofSeconds(20));
        }

        assertThat(next.rows()).hasSize(4).allSatisfy(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED);
            assertThat(row.note()).startsWith("No title found for");
        });
        verify(provider, times(2)).search(anyString(), anyInt(), any());
    }

    private static ImportRow film(String ref, String name, String imdbId) {
        return new ImportRow(ref, name, null, imdbId, TitleType.MOVIE, null, null, null, null, null);
    }

    private MatchedRow[] toTheEnd(List<ImportRow> rows, int lookups, Duration limit, int mostCalls) {
        ImportService.Preview next = imports.start(user,
                new com.dhuelin.dev.watchguru.imports.service.ImportParser.Parsed(ImportSource.WATCH_GURU, rows, List.of()),
                lookups, limit, true);
        int calls = 1;
        while (next.continuation() != null) {
            next = imports.resume(user, next.continuation(), lookups, limit);
            calls++;
            assertThat(calls).isLessThanOrEqualTo(mostCalls);
        }
        assertThat(next.rows()).hasSameSizeAs(rows).doesNotContainNull();
        return next.rows().toArray(MatchedRow[]::new);
    }

    @Test
    @DisplayName("a provider that fails on the first rows does not cost those that need no lookup")
    void failingProviderLeavesTheFreeRows() {
        when(provider.findByExternalId(any(), any(), anyString()))
                .thenThrow(new MetadataProviderException("down", null, true));

        MatchedRow[] rows = toTheEnd(List.of(film("a", "First", "tt900000001"), film("b", "Second", "tt900000002"),
                film("c", wildRobot.getPrimaryTitle(), null), film("d", jurassicPark.getPrimaryTitle(), null)),
                1, null, 5);

        assertThat(rows[0].status()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(rows[1].status()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(rows[2].titleId()).isEqualTo(wildRobot.getId());
        assertThat(rows[3].titleId()).isEqualTo(jurassicPark.getId());
    }

    @Test
    @DisplayName("nor does one that takes all the time and then fails")
    void slowProviderLeavesTheFreeRows() {
        when(provider.findByExternalId(any(), any(), anyString())).thenReturn(Optional.empty());
        when(provider.findByExternalId(any(), any(), eq("tt900000002"))).thenAnswer(call -> {
            Thread.sleep(600);
            throw new MetadataProviderException("timeout", null, true);
        });

        MatchedRow[] rows = toTheEnd(List.of(film("a", "First " + TestIds.next(), "tt900000001"),
                film("b", "Second", "tt900000002"),
                film("c", wildRobot.getPrimaryTitle(), null), film("d", jurassicPark.getPrimaryTitle(), null)),
                2, Duration.ofMillis(400), 5);

        assertThat(rows[1].status()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(rows[2].titleId()).isEqualTo(wildRobot.getId());
        assertThat(rows[3].titleId()).isEqualTo(jurassicPark.getId());
    }

    @Test
    @DisplayName("going through the rest without lookups has a time limit too")
    void restIsTimed() {
        when(provider.findByExternalId(any(), any(), anyString()))
                .thenThrow(new MetadataProviderException("down", null, true));
        // A query for each, several seconds for all of them.
        List<ImportRow> rows = java.util.stream.IntStream.range(0, 20_000)
                .mapToObj(i -> film("r" + i, "Film " + i, "tt8" + (10_000_000 + i))).toList();

        long start = System.nanoTime();
        ImportService.Preview preview = imports.start(user,
                new com.dhuelin.dev.watchguru.imports.service.ImportParser.Parsed(ImportSource.IMDB, rows, List.of()),
                1, Duration.ofMillis(200), true);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(preview.rows()).hasSize(20_000).doesNotContainNull();
    }

    @Test
    @DisplayName("a series whose episodes cannot be fetched is asked for once per file, not once per batch")
    void failingRefreshIsNotRepeated() {
        when(provider.fetchDetail(any(), anyLong(), any()))
                .thenThrow(new MetadataProviderException("down", null, true));
        long seed = TestIds.next();
        List<Title> stale = java.util.stream.IntStream.range(0, 3).mapToObj(i -> {
            Title title = new Title(TestIds.next(), TitleType.TV_SERIES, "Stale " + i + " " + seed);
            title.setDetailFetchedAt(Instant.now().minus(Duration.ofHours(5)));
            return titles.save(title);
        }).toList();
        // By date, as Netflix has them: the series take turns.
        List<ImportRow> rows = new java.util.ArrayList<>();
        for (int episode = 1; episode <= 20; episode++) {
            for (Title title : stale) {
                rows.add(new ImportRow("s" + rows.size(), title.getPrimaryTitle(), null, null, TitleType.TV_SERIES,
                        1, episode, null, null, null));
            }
        }

        MatchedRow[] result = toTheEnd(rows, 2, Duration.ofSeconds(15), 3);

        assertThat(result).allSatisfy(row -> assertThat(row.note()).isNotBlank());
        verify(provider, times(3)).fetchDetail(any(), anyLong(), any());
    }

    @Test
    @DisplayName("what could not be read is said once, with the rows, not with every batch")
    void problemsComeWithTheRows() {
        String json = resource("tvtime-series-sample.json").strip();
        json = json.substring(0, json.length() - 1)
                + ", {\"uuid\": \"u-9\", \"id\": {\"tvdb\": null, \"imdb\": null}, \"title\": \"No Id\", \"seasons\": []}]";

        ImportService.Preview first = imports.start(user, json, 1, null, true);

        assertThat(first.continuation()).isNotNull();
        assertThat(first.problems()).isEmpty();

        ImportService.Preview next = imports.resume(user, first.continuation(), 1, Duration.ofSeconds(20));
        assertThat(next.continuation()).isNotNull();
        assertThat(next.problems()).isEmpty();

        ImportService.Preview last = imports.resume(user, next.continuation(), 1, Duration.ofSeconds(20));
        assertThat(last.continuation()).isNull();
        assertThat(last.rows()).hasSize(5);
        assertThat(last.problems()).containsExactly("Entry 4: \"No Id\" has no TVDB id.");

        // Asked for in one go, it comes with the only answer there is.
        assertThat(imports.preview(user, json, 50).problems()).containsExactly("Entry 4: \"No Id\" has no TVDB id.");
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
        // An answer, not a provider that could not be reached: nothing to wait for.
        assertThat(counted.unreachable()).isEmpty();
        assertThat(counted.rows()).singleElement()
                .satisfies(r -> assertThat(r.status()).isEqualTo(MatchStatus.UNMATCHED));
    }

    @Test
    @DisplayName("a provider that could not be reached is told apart from one that said no")
    void providerNotReachedIsSaid() {
        when(provider.fetchDetail(any(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenThrow(new com.dhuelin.dev.watchguru.provider.MetadataProviderException(
                        "TMDB detail request failed", null, true));
        var row = new com.dhuelin.dev.watchguru.imports.domain.ImportRow("plex:2", "Away", null, null,
                TitleType.MOVIE, null, null, null, null, null, 987_654_322L);

        var counted = matcher.matchCounting(List.of(row), 5);

        // Not the budget's doing, so Plex's cursor is not held; pending for a
        // file; and said to a sync that waits for the provider (#410).
        assertThat(counted.firstRefused()).isEqualTo(-1);
        assertThat(counted.refused()).containsExactly(0);
        assertThat(counted.unreachable()).containsExactly(0);
    }

    /** What the provider says about a film. */
    private void film(long tmdbId, String name, String imdbId, String language) {
        when(provider.fetchDetail(eq(TitleType.MOVIE), eq(tmdbId), any())).thenReturn(
                new com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary(
                                tmdbId, TitleType.MOVIE, name, name, null, null, null, null, language,
                                null, null, null, false, List.of()),
                        imdbId, null, null, null, null, null, null, null, List.of(), List.of()));
    }

    private static ImportRow filmRow(long tmdbId, String name) {
        return new ImportRow("test:" + tmdbId, name, null, null, TitleType.MOVIE, null, null, null, null, null, tmdbId);
    }

    @Test
    @DisplayName("a title the database will not take is left out and named; the rows around it are matched")
    void oneTitleThatCannotBeSaved() {
        long good = TestIds.next();
        long bad = TestIds.next();
        long alsoGood = TestIds.next();
        film(good, "Good " + good, null, "en");
        film(bad, "Bad " + bad, null, "a language code longer than its column");
        film(alsoGood, "Also good " + alsoGood, null, "en");

        var counted = matcher.matchCounting(List.of(filmRow(good, "Good"), filmRow(bad, "Bad"),
                filmRow(alsoGood, "Also good"), filmRow(bad, "Bad")), 10);

        assertThat(counted.rows()).extracting(MatchedRow::status).containsExactly(
                MatchStatus.MATCHED, MatchStatus.UNMATCHED, MatchStatus.MATCHED, MatchStatus.UNMATCHED);
        assertThat(counted.rows().get(1).note()).contains("could not be saved in the catalogue");
        // Settled: nothing waits for it, and nothing is asked twice.
        assertThat(counted.refused()).isEmpty();
        assertThat(counted.unreachable()).isEmpty();
        verify(provider, times(1)).fetchDetail(eq(TitleType.MOVIE), eq(bad), any());
        assertThat(titles.findByTmdbIdAndTitleType(alsoGood, TitleType.MOVIE)).isPresent();
    }

    @Test
    @DisplayName("two titles with one IMDb id are both kept; the first has the id")
    void oneImdbIdForTwoTitles() {
        long first = TestIds.next();
        long second = TestIds.next();
        String imdbId = "tt" + first;
        film(first, "Miniseries " + first, imdbId, "en");
        film(second, "Miniseries as a film " + second, imdbId, "en");

        List<MatchedRow> rows = matcher.match(List.of(filmRow(first, "One"), filmRow(second, "Two")), 10);

        assertThat(rows).extracting(MatchedRow::status).containsOnly(MatchStatus.MATCHED);
        assertThat(titles.findByImdbId(imdbId)).hasValueSatisfying(t -> assertThat(t.getTmdbId()).isEqualTo(first));
        assertThat(titles.findByTmdbIdAndTitleType(second, TitleType.MOVIE))
                .hasValueSatisfying(t -> assertThat(t.getImdbId()).isNull());
    }

    @Test
    @DisplayName("a row with the IMDb id two titles share finds the one of its own type")
    void sharedImdbIdGoesByType() {
        long asFilm = TestIds.next();
        long asSeries = TestIds.next();
        String imdbId = "tt" + asFilm;
        film(asFilm, "Mini " + asFilm, imdbId, "en");
        series(asSeries, "Mini " + asSeries, imdbId, "Pilot");
        var filmRow = new ImportRow("trakt:1", "Mini", null, imdbId, TitleType.MOVIE, null, null, null, null, null, asFilm);
        var episodeRow = new ImportRow("trakt:2", "Mini", null, imdbId, TitleType.TV_SERIES, 1, 1, null, null, null, asSeries);

        List<MatchedRow> rows = matcher.match(List.of(filmRow, episodeRow), 10);

        assertThat(rows).extracting(MatchedRow::status).containsOnly(MatchStatus.MATCHED);
        assertThat(rows.get(1).episodeId()).isNotNull();
    }

    @Test
    @DisplayName("a series with an episode the database will not take is left out, and the row after it is matched")
    void oneEpisodeThatCannotBeSaved() {
        long bad = TestIds.next();
        long good = TestIds.next();
        series(bad, "Long winded " + bad, null, "x".repeat(600));
        film(good, "Good " + good, null, "en");
        var row = new ImportRow("plex:9", "Long winded", null, null, TitleType.TV_SERIES, 1, 1, null, null, null, bad);

        List<MatchedRow> rows = matcher.match(List.of(row, filmRow(good, "Good")), 10);

        assertThat(rows).extracting(MatchedRow::status)
                .containsExactly(MatchStatus.UNMATCHED, MatchStatus.MATCHED);
        assertThat(rows.get(0).note()).contains("could not be saved in the catalogue");
    }

    @Test
    @DisplayName("a title already held stays matched when its refresh cannot be saved")
    void heldTitleWhoseRefreshCannotBeSaved() {
        long tmdbId = TestIds.next();
        Title held = titles.save(new Title(tmdbId, TitleType.MOVIE, "Held " + tmdbId));
        film(tmdbId, "Held " + tmdbId, null, "a language code longer than its column");

        // Under a name only the provider knows: its answer is the title held here.
        String elsewhere = "Known elsewhere as " + tmdbId;
        when(provider.search(eq(elsewhere), anyInt(), any())).thenReturn(
                new com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage(List.of(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary(
                                tmdbId, TitleType.MOVIE, elsewhere, elsewhere, null, null, null, null, "en",
                                null, null, null, false, List.of())), 1, 1, 1));
        var row = new ImportRow("test:held", elsewhere, null, null, TitleType.MOVIE, null, null, null, null, null, null);

        List<MatchedRow> rows = matcher.match(List.of(row, row), 10);

        assertThat(rows).extracting(MatchedRow::titleId).containsOnly(held.getId());
        verify(provider, times(1)).fetchDetail(eq(TitleType.MOVIE), eq(tmdbId), any());
    }

    @Test
    @DisplayName("a title somebody else saves at the same moment is matched")
    void titleSavedMeanwhile() {
        long tmdbId = TestIds.next();
        film(tmdbId, "Twice " + tmdbId, null, "en");
        var detail = provider.fetchDetail(TitleType.MOVIE, tmdbId, "en");
        when(provider.fetchDetail(eq(TitleType.MOVIE), eq(tmdbId), any())).thenAnswer(asked -> {
            elsewhere(() -> titles.findByTmdbIdAndTitleType(tmdbId, TitleType.MOVIE)
                    .orElseGet(() -> titles.save(new Title(tmdbId, TitleType.MOVIE, "Twice " + tmdbId))));
            return detail;
        });

        List<MatchedRow> rows = matcher.match(List.of(filmRow(tmdbId, "Twice")), 10);

        assertThat(rows).extracting(MatchedRow::status).containsExactly(MatchStatus.MATCHED);
    }

    @Test
    @DisplayName("a series somebody else changes while its episodes are fetched still gets them")
    void seriesChangedMeanwhile() {
        long tmdbId = TestIds.next();
        series(tmdbId, "Changed " + tmdbId, null, "Pilot");
        titles.save(new Title(tmdbId, TitleType.TV_SERIES, "Changed " + tmdbId));
        var detail = provider.fetchDetail(TitleType.TV_SERIES, tmdbId, "en");
        var changes = new java.util.concurrent.atomic.AtomicInteger();
        when(provider.fetchDetail(eq(TitleType.TV_SERIES), eq(tmdbId), any())).thenAnswer(asked -> {
            if (changes.getAndIncrement() == 0) {
                elsewhere(() -> {
                    Title theirs = titles.findByTmdbIdAndTitleType(tmdbId, TitleType.TV_SERIES).orElseThrow();
                    theirs.setRuntimeMinutes(51);
                    return titles.save(theirs);
                });
            }
            return detail;
        });
        var row = new ImportRow("trakt:3", "Changed", null, null, TitleType.TV_SERIES, 1, 1, null, null, null, tmdbId);

        List<MatchedRow> rows = matcher.match(List.of(row), 10);

        assertThat(rows).extracting(MatchedRow::status).containsExactly(MatchStatus.MATCHED);
        assertThat(changes).hasValue(2);
    }

    /** In a transaction of its own, as another request would. */
    private static void elsewhere(java.util.function.Supplier<?> work) {
        java.util.concurrent.CompletableFuture.supplyAsync(work).join();
    }

    /** A series of one season with one episode. */
    private void series(long tmdbId, String name, String imdbId, String episodeName) {
        when(provider.fetchDetail(eq(TitleType.TV_SERIES), eq(tmdbId), any())).thenReturn(
                new com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary(
                                tmdbId, TitleType.TV_SERIES, name, name, null, null, null, null, "en",
                                null, null, null, false, List.of()),
                        imdbId, null, null, null, null, 1, 1, null, List.of(), List.of(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary(
                                tmdbId * 10 + 1, 1, "Season 1", null, null, 1, null))));
        when(provider.fetchSeason(eq(tmdbId), eq(1), any())).thenReturn(
                new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail(null, List.of(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderEpisode(
                                tmdbId * 100 + 1, 1, 1, episodeName, null, null, null, null, null, null))));
    }

    @Test
    @DisplayName("a series that arrived without one season's episodes matches what it has, and says what it does not know")
    void seriesWithASeasonMissing() {
        long tmdbId = TestIds.next();
        String name = "Half Fetched " + tmdbId;
        var summary = new com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary(
                tmdbId, TitleType.TV_SERIES, name, name, null, null, null, null, "en",
                null, null, null, false, List.of());
        when(provider.fetchDetail(eq(TitleType.TV_SERIES), eq(tmdbId), any()))
                .thenReturn(new com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail(
                        summary, null, null, null, null, null, 2, 2, null, List.of(), List.of(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary(
                                tmdbId * 10 + 1, 1, "Season 1", null, null, 1, null),
                        new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary(
                                tmdbId * 10 + 2, 2, "Season 2", null, null, 1, null))));
        when(provider.fetchSeason(eq(tmdbId), eq(1), any())).thenReturn(
                new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail(null, List.of(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderEpisode(
                                tmdbId * 100 + 1, 1, 1, "Pilot", null, null, null, null, null, null))));
        when(provider.fetchSeason(eq(tmdbId), eq(2), any()))
                .thenThrow(new com.dhuelin.dev.watchguru.provider.MetadataProviderException(
                        "TMDB season request failed", null, true));
        var held = new com.dhuelin.dev.watchguru.imports.domain.ImportRow("plex:3", name, null, null,
                TitleType.TV_SERIES, 1, 1, null, null, null, tmdbId);
        var lacking = new com.dhuelin.dev.watchguru.imports.domain.ImportRow("plex:4", name, null, null,
                TitleType.TV_SERIES, 2, 1, null, null, null, tmdbId);

        var counted = matcher.matchCounting(List.of(held, lacking), 5);

        // The episode that came is matched, as it was before the import
        // became particular about seasons.
        assertThat(counted.rows().get(0).status()).isEqualTo(MatchStatus.MATCHED);
        // The other is not "this series has no such episode": its season
        // could not be fetched. Asked once, not once a row.
        assertThat(counted.rows().get(1).status()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(counted.rows().get(1).note()).contains("could not be reached");
        assertThat(counted.unreachable()).containsExactly(1);
        assertThat(counted.lookupsSpent()).isEqualTo(1);
        // Left stale, so that the next caller asks again.
        assertThat(titles.findByTmdbIdAndTitleType(tmdbId, TitleType.TV_SERIES).orElseThrow()
                .needsDetailRefresh(java.time.Duration.ofDays(365))).isTrue();
    }

    @Test
    @DisplayName("an episode brought by a refresh that missed another season is matched")
    void episodeBroughtByAHalfRefresh() {
        // A series the catalogue knows from a search result only: no
        // episodes yet. The Plex sync and the media-server webhooks do not
        // come back to a row, so "could not be reached" would lose it.
        long tmdbId = TestIds.next();
        String name = "Known By Name " + tmdbId;
        Title known = titles.save(new Title(tmdbId, TitleType.TV_SERIES, name));
        var summary = new com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary(
                tmdbId, TitleType.TV_SERIES, name, name, null, null, null, null, "en",
                null, null, null, false, List.of());
        when(provider.fetchDetail(eq(TitleType.TV_SERIES), eq(tmdbId), any()))
                .thenReturn(new com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail(
                        summary, null, null, null, null, null, 2, 2, null, List.of(), List.of(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary(
                                tmdbId * 10 + 1, 1, "Season 1", null, null, 1, null),
                        new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary(
                                tmdbId * 10 + 2, 2, "Season 2", null, null, 1, null))));
        when(provider.fetchSeason(eq(tmdbId), eq(1), any())).thenReturn(
                new com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail(null, List.of(
                        new com.dhuelin.dev.watchguru.provider.model.ProviderEpisode(
                                tmdbId * 100 + 1, 1, 1, "Pilot", null, null, null, null, null, null))));
        when(provider.fetchSeason(eq(tmdbId), eq(2), any()))
                .thenThrow(new com.dhuelin.dev.watchguru.provider.MetadataProviderException(
                        "TMDB season request failed", null, true));
        var pilot = new com.dhuelin.dev.watchguru.imports.domain.ImportRow("plex:5", name, null, null,
                TitleType.TV_SERIES, 1, 1, null, null, null, tmdbId);
        var lacking = new com.dhuelin.dev.watchguru.imports.domain.ImportRow("plex:6", name, null, null,
                TitleType.TV_SERIES, 2, 1, null, null, null, tmdbId);

        var counted = matcher.matchCounting(List.of(pilot, lacking), 5);

        assertThat(counted.rows().get(0).status()).isEqualTo(MatchStatus.MATCHED);
        assertThat(counted.rows().get(0).titleId()).isEqualTo(known.getId());
        // Only the episode of the season that did not come is in doubt.
        assertThat(counted.rows().get(1).status()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(counted.unreachable()).containsExactly(1);
        assertThat(counted.lookupsSpent()).isEqualTo(1);
    }
}

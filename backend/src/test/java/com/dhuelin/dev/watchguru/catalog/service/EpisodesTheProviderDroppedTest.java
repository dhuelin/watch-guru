package com.dhuelin.dev.watchguru.catalog.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.model.ProviderEpisode;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.service.EpisodeListService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The episode list follows the provider's, also when it gets shorter (#449). */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class EpisodesTheProviderDroppedTest {

    @Autowired private CatalogService catalog;
    @Autowired private TitleRepository titles;
    @Autowired private SeasonRepository seasons;
    @Autowired private EpisodeRepository episodes;
    @Autowired private AppUserRepository users;
    @Autowired private EpisodeListService episodeList;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private MetadataProvider provider;

    private final LocalDate past = LocalDate.now().minusYears(1);
    private final Instant lastMonth = Instant.now().minus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
    private Title title;
    private AppUser user;

    @BeforeEach
    void setUp() {
        long id = TestIds.next();
        title = new Title(id, TitleType.TV_SERIES, "Shrinking " + id);
        title.setDetailFetchedAt(lastMonth);
        title = titles.save(title);
        user = users.save(new AppUser("dropped-" + id + "@example.com", "Viewer"));
    }

    @Test
    @DisplayName("an episode the provider no longer lists goes; one somebody watched stays without a date")
    void episodesTakenBack() {
        Season one = held(1, 4);
        watch(episode(one, 3));
        answer(1, season(1, 2));
        lists(1, 2);

        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());

        assertThat(codes()).containsExactly("S01E01", "S01E02", "S01E03");
        assertThat(episode(one, 3).getAirDate()).isNull();
        assertThat(episode(one, 2).getAirDate()).isEqualTo(past);
        assertThat(jdbc.queryForObject("select count(*) from episode_watch where user_id = ?",
                Integer.class, user.getId())).isEqualTo(1);
        var progress = episodes.progressForTitles(user.getId(), List.of(title.getId()));
        assertThat(progress).hasSize(1);
        assertThat(progress.getFirst().airedEpisodes()).isEqualTo(2);
        assertThat(progress.getFirst().watchedEpisodes()).isZero();
        assertThat(episodeList.seasonsFor(user.getId(), title.getId()).seasons()).singleElement()
                .satisfies(season -> {
                    assertThat(season.airedEpisodes()).isEqualTo(2);
                    assertThat(season.watchedEpisodes()).isZero();
                    assertThat(season.isWatched(season.episodes().get(2))).isTrue();
                });

        // Kept for good, so no reason to fetch the season every night.
        held(2, 1);
        answer(2, season(1, 2), season(2, 1));
        lists(2, 1);
        clearInvocations(provider);
        catalog.refreshCurrentSeasons(title.getId());
        verify(provider, never()).fetchSeason(eq(title.getTmdbId()), eq(1), any());
    }

    @Test
    @DisplayName("an episode somebody took their mark off stays, so that no sync brings the mark back")
    void unwatchedMarksStay() {
        Season one = held(1, 3);
        jdbc.update("insert into unwatched_mark (user_id, title_id, episode_id, unwatched_at) values (?, ?, ?, now())",
                user.getId(), title.getId(), episode(one, 3).getId());
        answer(1, season(1, 2));
        lists(1, 2);

        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());

        assertThat(codes()).containsExactly("S01E01", "S01E02", "S01E03");
        assertThat(episode(one, 3).getAirDate()).isNull();
    }

    @Test
    @DisplayName("a list shorter than the provider's own count, or an empty one, takes nothing away")
    void aListCutOff() {
        held(1, 3);
        held(2, 2);
        answer(2, season(1, 3), season(2, 0));
        lists(1, 1);
        lists(2, 0);

        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());

        assertThat(codes()).containsExactly("S01E01", "S01E02", "S01E03", "S02E01", "S02E02");
    }

    @Test
    @DisplayName("a season merged into another goes, unless somebody watched some of it")
    void seasonsTakenBack() {
        held(1, 2);
        Season two = held(2, 2);
        held(3, 2);
        watch(episode(two, 1));
        answer(1, season(1, 4));
        lists(1, 4);

        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());

        assertThat(codes()).containsExactly("S01E01", "S01E02", "S01E03", "S01E04", "S02E01");
        assertThat(seasons.findByTitleIdOrderBySeasonNumberAsc(title.getId()))
                .extracting(Season::getSeasonNumber).containsExactly(1, 2);
        assertThat(episode(two, 1).getAirDate()).isNull();
    }

    @Test
    @DisplayName("while a season did not come, nothing is taken away: its episodes may have moved there")
    void mergedButNotAllCame() {
        Season one = held(1, 2);
        watch(episode(one, 1));
        watch(episode(one, 2));
        held(2, 2);
        answer(1, season(1, 4));
        when(provider.fetchSeason(eq(title.getTmdbId()), eq(1), any()))
                .thenThrow(new MetadataProviderException("TMDB season request failed", null, true));

        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());

        assertThat(codes()).containsExactly("S01E01", "S01E02", "S02E01", "S02E02");
    }

    @Test
    @DisplayName("a season list shorter than the provider's own count takes nothing away")
    void aSeasonListCutOff() {
        held(1, 1);
        held(2, 1);
        answer(2, season(1, 1));
        lists(1, 1);

        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());

        assertThat(codes()).containsExactly("S01E01", "S02E01");
    }

    @Test
    @DisplayName("a series with a season that did not come is asked for again")
    void aSeasonThatDidNotCome() {
        answer(2, season(1, 1), season(2, 1));
        lists(1, 1);
        when(provider.fetchSeason(eq(title.getTmdbId()), eq(2), any()))
                .thenThrow(new MetadataProviderException("TMDB season request failed", null, true));

        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());
        assertThat(codes()).containsExactly("S01E01");
        assertThat(fetchedAt()).isEqualTo(lastMonth);
        catalog.refreshCurrentSeasons(title.getId());
        assertThat(fetchedAt()).isEqualTo(lastMonth);

        org.mockito.Mockito.doReturn(list(2, 1)).when(provider)
                .fetchSeason(eq(title.getTmdbId()), eq(2), any());
        catalog.importTitle(TitleType.TV_SERIES, title.getTmdbId());
        assertThat(codes()).containsExactly("S01E01", "S02E01");
        assertThat(fetchedAt()).isAfter(lastMonth);
    }

    @Test
    @DisplayName("the refresh of followed series fetches an old season held with another number of episodes")
    void oldSeasonsWithAnotherCount() {
        held(1, 2);
        held(2, 1);
        held(3, 3);
        held(4, 1);
        answer(4, season(1, 2), season(2, 2), season(3, 2), season(4, 1));
        lists(2, 2);
        lists(3, 2);
        lists(4, 1);

        catalog.refreshCurrentSeasons(title.getId());

        verify(provider, never()).fetchSeason(eq(title.getTmdbId()), eq(1), any());
        assertThat(codes()).containsExactly("S01E01", "S01E02", "S02E01", "S02E02", "S03E01", "S03E02", "S04E01");
    }

    @Test
    @DisplayName("a short list counts as one that did not come: other seasons stay too")
    void mergedButTheListIsShort() {
        Season one = held(1, 2);
        watch(episode(one, 1));
        watch(episode(one, 2));
        held(2, 2);
        answer(1, season(1, 4));
        lists(1, 2);

        catalog.refreshCurrentSeasons(title.getId());

        assertThat(codes()).containsExactly("S01E01", "S01E02", "S02E01", "S02E02");
    }

    @Test
    @DisplayName("an episode listed again gets its date back, also in an old season")
    void listedAgain() {
        Season one = held(1, 4);
        held(2, 1);
        watch(episode(one, 4));
        answer(2, season(1, 3), season(2, 1));
        lists(1, 3);
        lists(2, 1);
        catalog.refreshCurrentSeasons(title.getId());
        assertThat(episode(one, 4).getAirDate()).isNull();

        answer(2, season(1, 4), season(2, 1));
        lists(1, 4);
        catalog.refreshCurrentSeasons(title.getId());
        assertThat(episode(one, 4).getAirDate()).isEqualTo(past);
    }

    private Season held(int number, int count) {
        Season season = seasons.save(new Season(title, number));
        IntStream.rangeClosed(1, count).forEach(i -> {
            Episode episode = new Episode(season, i);
            episode.setAirDate(past);
            episodes.save(episode);
        });
        return season;
    }

    private Episode episode(Season season, int number) {
        return episodes.findBySeasonIdAndEpisodeNumber(season.getId(), number).orElseThrow();
    }

    private void watch(Episode episode) {
        jdbc.update("insert into episode_watch (user_id, episode_id, title_id) values (?, ?, ?)",
                user.getId(), episode.getId(), title.getId());
    }

    private List<String> codes() {
        return episodes.findByTitleIdOrderBySeasonNumberAscEpisodeNumberAsc(title.getId())
                .stream().map(Episode::code).toList();
    }

    private Instant fetchedAt() {
        return titles.findById(title.getId()).orElseThrow().getDetailFetchedAt();
    }

    private ProviderSeasonSummary season(int number, int count) {
        return new ProviderSeasonSummary((long) number, number, "Season " + number, null, past, count, null);
    }

    private void answer(int numberOfSeasons, ProviderSeasonSummary... list) {
        when(provider.fetchDetail(eq(TitleType.TV_SERIES), eq(title.getTmdbId()), any()))
                .thenReturn(new ProviderTitleDetail(
                        new ProviderTitleSummary(title.getTmdbId(), TitleType.TV_SERIES, title.getPrimaryTitle(),
                                null, null, null, null, null, "en", null, null, null, false, List.of()),
                        null, null, null, "Returning Series", 45, numberOfSeasons, null, null,
                        List.of(), List.of(list)));
    }

    private void lists(int number, int count) {
        when(provider.fetchSeason(eq(title.getTmdbId()), eq(number), any())).thenReturn(list(number, count));
    }

    private ProviderSeasonDetail list(int number, int count) {
        return new ProviderSeasonDetail(null, IntStream.rangeClosed(1, count)
                .mapToObj(i -> new ProviderEpisode(number * 100L + i, number, i, "Episode " + i,
                        null, past, 45, null, null, null))
                .toList());
    }
}

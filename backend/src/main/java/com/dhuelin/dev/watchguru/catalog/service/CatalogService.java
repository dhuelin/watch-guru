package com.dhuelin.dev.watchguru.catalog.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Genre;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.GenreRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.config.CacheConfig;
import com.dhuelin.dev.watchguru.config.CatalogProperties;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.SeasonFetch;
import com.dhuelin.dev.watchguru.provider.model.ProviderEpisode;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Local mirror of the metadata provider's catalog.
 *
 * <p>Titles are cached on first use and refreshed once their TTL expires, so
 * routine watchlist browsing does not hit the provider and the app keeps
 * working when the provider is unreachable. Search stubs are stored with a null
 * {@code detailFetchedAt} and filled in when a title is actually opened.
 */
@Service
public class CatalogService {

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);

    /** Asks the provider for its configured default language: the catalogue's own. */
    private static final String CANONICAL_LANGUAGE = null;

    private final TitleRepository titles;
    private final GenreRepository genres;
    private final SeasonRepository seasons;
    private final EpisodeRepository episodes;
    private final MetadataProvider provider;
    private final CatalogProperties catalogProperties;
    private final TmdbProperties tmdbProperties;

    public CatalogService(TitleRepository titles,
                          GenreRepository genres,
                          SeasonRepository seasons,
                          EpisodeRepository episodes,
                          MetadataProvider provider,
                          CatalogProperties catalogProperties,
                          TmdbProperties tmdbProperties) {
        this.titles = titles;
        this.genres = genres;
        this.seasons = seasons;
        this.episodes = episodes;
        this.provider = provider;
        this.catalogProperties = catalogProperties;
        this.tmdbProperties = tmdbProperties;
    }

    /**
     * Provider search, cached briefly. Results are not persisted until a title
     * is imported.
     *
     * <p>Two protections sit in front of the provider here. Queries shorter than
     * the configured minimum never leave the building: search-as-you-type sends
     * "b", "br", "bre" on the way to "breaking bad", and the first of those
     * matches most of the catalog while telling the user nothing. And identical
     * queries within the cache TTL are answered locally, which is what collapses
     * the burst a debounced search box still produces.
     *
     * <p>The key is normalised so "Breaking Bad" and "breaking bad " share an
     * entry rather than each costing a call.
     */
    /**
     * What people are watching this week.
     *
     * <p>Cached harder than it looks: this is one list per language asked for
     * by everyone who opens the search tab, where search is a different string
     * per user. The resilience wrapper around the provider applies here too, so
     * a provider outage is an empty shelf rather than a failed screen.
     */
    @Cacheable(cacheNames = CacheConfig.TRENDING_CACHE,
            key = "#page + '|' + T(java.util.Objects).toString(#language)")
    public ProviderSearchPage trending(int page, String language) {
        ProviderSearchPage trending = provider.trending(Math.max(page, 1), language);

        // Filtered here rather than at the provider because it is a product
        // rule, not a detail of TMDB: trending is shown unprompted, on the
        // screen a new user opens first. A search result is what somebody asked
        // for; this is what we chose to put in front of them, and the two are
        // not the same responsibility.
        List<ProviderTitleSummary> suitable = trending.results().stream()
                .filter(summary -> !summary.adult())
                .toList();

        return suitable.size() == trending.results().size()
                ? trending
                : new ProviderSearchPage(suitable, trending.page(), trending.totalPages(), trending.totalResults());
    }

    /**
     * Popular anime series (#263) for Search's Anime filter, shared like
     * trending. Adult titles are left out for the same reason.
     */
    @Cacheable(cacheNames = CacheConfig.TRENDING_CACHE,
            key = "'anime|' + #page + '|' + T(java.util.Objects).toString(#language)")
    public ProviderSearchPage popularAnime(int page, String language) {
        ProviderSearchPage anime = provider.popularAnime(Math.max(page, 1), language);
        List<ProviderTitleSummary> suitable = anime.results().stream()
                .filter(summary -> !summary.adult())
                .toList();
        return new ProviderSearchPage(suitable, anime.page(), anime.totalPages(), anime.totalResults());
    }

    /**
     * The provider's id for a title another catalogue names by its own id.
     * A network call; nothing is written.
     */
    public java.util.Optional<Long> findByExternalId(TitleType titleType,
                                                     MetadataProvider.ExternalSource source,
                                                     String externalId) {
        if (externalId == null || externalId.isBlank()) {
            return java.util.Optional.empty();
        }
        return provider.findByExternalId(titleType, source, externalId.trim());
    }

    @Cacheable(cacheNames = CacheConfig.SEARCH_CACHE,
            key = "T(java.util.Objects).toString(#query).trim().toLowerCase() + '|' + #page + '|' "
                    + "+ T(java.util.Objects).toString(#language)")
    public ProviderSearchPage search(String query, int page, String language) {
        String trimmed = query == null ? "" : query.trim();
        if (trimmed.length() < tmdbProperties.search().minQueryLength()) {
            return new ProviderSearchPage(List.of(), Math.max(page, 1), 0, 0);
        }
        return provider.search(trimmed, page, language);
    }

    /**
     * Returns the local title for a provider id, importing or refreshing it as
     * needed. Series also get their season and episode lists populated.
     *
     * <p>Always in the configured default language. The row is shared by every
     * user, so it is never fetched in the language of whoever happened to open
     * it first: that used to be possible here, and would have renamed a series
     * for everybody after one German user added it. Other languages live in
     * the translation tables; see {@code TranslationService}.
     */
    @Transactional(noRollbackFor = MetadataProviderException.class)
    public Title importTitle(TitleType titleType, long providerId) {
        return importTitle(titleType, providerId, catalogProperties.detailTtl());
    }

    /**
     * {@link #importTitle(TitleType, long)} with the caller's own idea of how
     * old is too old.
     *
     * <p>For a caller that has just found the catalogue wanting: a sync that
     * was told about an episode this series does not hold is looking at a row
     * that was saved from a search result and never filled in, or at a season
     * that began after the last refresh. Waiting out the usual time to live
     * would report the episode as unknown for days.
     *
     * <p>A provider failure does not roll back the caller's transaction:
     * nothing has been written when the provider is asked, and a matcher
     * half-way through a page of history must be able to carry on.
     */
    @Transactional(noRollbackFor = MetadataProviderException.class)
    public Title importTitle(TitleType titleType, long providerId, Duration maxAge) {
        return importTitle(titleType, providerId, maxAge, false);
    }

    /**
     * {@link #importTitle(TitleType, long)} for a caller that goes on to look
     * for one episode, and has to tell "the series has no such episode" from
     * "its episodes could not be fetched just now".
     *
     * <p>Where {@code importTitle} serves an older copy, or a series with a
     * season missing, this one throws: when the provider could not be reached
     * for the title, or for the episodes of one of its seasons. In both, what
     * was fetched is kept, and the title is left as stale as it was, so that
     * the next caller asks again instead of trusting an episode list with a
     * hole in it.
     *
     * @throws MetadataProviderException as {@code importTitle}, and with
     *                                   {@link MetadataProviderException#isTemporary()}
     *                                   in the cases above
     */
    @Transactional(noRollbackFor = MetadataProviderException.class)
    public Title importTitleOrFail(TitleType titleType, long providerId) {
        return importTitle(titleType, providerId, catalogProperties.detailTtl(), true);
    }

    /** {@link #importTitleOrFail(TitleType, long)} with the caller's own idea of how old is too old. */
    @Transactional(noRollbackFor = MetadataProviderException.class)
    public Title importTitleOrFail(TitleType titleType, long providerId, Duration maxAge) {
        return importTitle(titleType, providerId, maxAge, true);
    }

    /** @param whole whether an older copy, or an episode list with a season missing, is a failure */
    private Title importTitle(TitleType titleType, long providerId, Duration maxAge, boolean whole) {
        Title title = titles.findByTmdbIdAndTitleType(providerId, titleType).orElse(null);

        if (title != null && !title.needsDetailRefresh(maxAge)) {
            return title;
        }
        Instant fetchedBefore = title == null ? null : title.getDetailFetchedAt();

        ProviderTitleDetail detail;
        try {
            detail = provider.fetchDetail(titleType, providerId, CANONICAL_LANGUAGE);
        } catch (MetadataProviderException e) {
            if (title != null && !(whole && e.isTemporary())) {
                // A stale title is worth far more than an error page. The
                // user's own watchlist, progress and history are local and
                // entirely unaffected by TMDB being down; failing here would
                // take all of that offline to avoid showing a runtime that
                // might be a week out of date.
                log.warn("Serving stale metadata for {} {} after provider failure: {}",
                        titleType, providerId, e.getMessage());
                return title;
            }
            throw e;
        }
        if (title == null) {
            title = new Title(providerId, titleType, detail.summary().title());
        }
        applyDetail(title, detail);
        title = titles.save(title);

        if (titleType == TitleType.TV_SERIES) {
            MetadataProviderException missed = syncSeasons(title, detail);
            if (missed != null) {
                // As stale as it was: a series with a hole in its episode list
                // must not count as up to date for a week (#449).
                title.setDetailFetchedAt(fetchedBefore);
                titles.save(title);
                if (whole) {
                    throw missed;
                }
            }
        }
        return title;
    }

    /**
     * Refetches a followed series so that its newest seasons and air dates
     * are current, for the release calendar and new-episode alerts.
     *
     * <p>Only the seasons that can still change are refetched: one not held
     * yet, one with no date, the latest, any that began in the last
     * {@value #RECENT_SEASON_DAYS} days or has yet to begin, and one held with
     * another number of episodes than the provider has. A series in its
     * thirtieth season costs three calls, not thirty-one.
     *
     * <p>When a season could not be fetched, the series stays as stale as it
     * was, so the next run takes it up again.
     *
     * @return whether every season asked for arrived
     */
    @Transactional(noRollbackFor = MetadataProviderException.class)
    public boolean refreshCurrentSeasons(long titleId) {
        Title title = titles.findById(titleId).orElse(null);
        if (title == null || title.getTitleType() != TitleType.TV_SERIES) {
            return true;
        }
        Instant fetchedBefore = title.getDetailFetchedAt();
        ProviderTitleDetail detail = provider.fetchDetail(TitleType.TV_SERIES, title.getTmdbId(), CANONICAL_LANGUAGE);
        applyDetail(title, detail);
        Title saved = titles.save(title);

        int latest = detail.seasons().stream().mapToInt(ProviderSeasonSummary::seasonNumber).max().orElse(0);
        java.time.LocalDate recent = java.time.LocalDate.now().minusDays(RECENT_SEASON_DAYS);
        MetadataProviderException missed = syncSeasons(saved, detail, summary -> summary.seasonNumber() == latest
                || summary.airDate() == null
                || !summary.airDate().isBefore(recent)
                || !isHeldInFull(saved, summary));
        if (missed != null) {
            saved.setDetailFetchedAt(fetchedBefore);
            titles.save(saved);
        }
        return missed == null;
    }

    private boolean isHeldInFull(Title title, ProviderSeasonSummary summary) {
        return seasons.findByTitleIdAndSeasonNumber(title.getId(), summary.seasonNumber())
                // By the dated ones: dropOtherEpisodes leaves a watched episode
                // without its date, and one listed again needs it back.
                .filter(held -> summary.episodeCount() == null
                        || episodes.countBySeasonIdAndAirDateIsNotNull(held.getId()) == summary.episodeCount())
                .isPresent();
    }

    private static final java.util.Set<String> KNOWN_EPISODE_TYPES = java.util.Set.of("standard", "mid_season", "finale");

    /** How long after it began a season is still refetched by {@link #refreshCurrentSeasons}. */
    static final int RECENT_SEASON_DAYS = 120;

    /** Creates a lightweight row from a search result without a detail fetch. */
    @Transactional
    public Title saveStub(ProviderTitleSummary summary) {
        Title title = titles.findByTmdbIdAndTitleType(summary.providerId(), summary.titleType())
                .orElseGet(() -> new Title(summary.providerId(), summary.titleType(), summary.title()));
        applySummary(title, summary);
        title.setSummaryFetchedAt(Instant.now());
        return titles.save(title);
    }

    private void applySummary(Title title, ProviderTitleSummary summary) {
        title.setPrimaryTitle(summary.title());
        title.setOriginalTitle(summary.originalTitle());
        title.setOverview(summary.overview());
        title.setPosterPath(summary.posterPath());
        title.setBackdropPath(summary.backdropPath());
        title.setOriginalLanguage(summary.originalLanguage());
        title.setTmdbVoteAverage(summary.voteAverage());
        title.setTmdbVoteCount(summary.voteCount());
        title.setTmdbPopularity(summary.popularity());
        title.setAdult(summary.adult());

        if (summary.titleType() == TitleType.MOVIE) {
            title.setReleaseDate(summary.releaseDate());
        } else {
            title.setFirstAirDate(summary.releaseDate());
        }
    }

    /**
     * The IMDb id, or none when another title has it. TMDB lists some
     * mini-series as a film as well, with one IMDb id for both, and the id is
     * unique here: the first keeps it, and the second is a title without one
     * rather than a title that cannot be saved (#448).
     */
    private static String freeImdbId(Title title, java.util.Optional<Title> owner, String imdbId) {
        return owner.filter(other -> other != title && !other.getId().equals(title.getId())).isPresent()
                ? null : imdbId;
    }

    private void applyDetail(Title title, ProviderTitleDetail detail) {
        // Asked before anything is set: the question writes what has changed.
        java.util.Optional<Title> imdbOwner = detail.imdbId() == null
                ? java.util.Optional.empty() : titles.findByImdbId(detail.imdbId());
        applySummary(title, detail.summary());
        title.setImdbId(freeImdbId(title, imdbOwner, detail.imdbId()));
        title.setTagline(detail.tagline());
        title.setHomepage(detail.homepage());
        title.setProductionStatus(detail.productionStatus());
        title.setRuntimeMinutes(detail.runtimeMinutes());
        title.setNumberOfSeasons(detail.numberOfSeasons());
        title.setNumberOfEpisodes(detail.numberOfEpisodes());
        title.setLastAirDate(detail.lastAirDate());
        title.setDetailFetchedAt(Instant.now());

        title.getGenres().clear();
        detail.genres().forEach(g -> title.getGenres().add(
                genres.findByTmdbId(g.providerId())
                        .orElseGet(() -> genres.save(new Genre(g.providerId(), g.name())))));
    }

    /**
     * Brings the season and episode rows for a series in line with the provider.
     *
     * <p>Season 0 holds specials on TMDB and is imported like any other season,
     * but callers that measure progress should exclude it.
     */
    private MetadataProviderException syncSeasons(Title title, ProviderTitleDetail detail) {
        return syncSeasons(title, detail, summary -> true);
    }

    /**
     * @param refetchEpisodes which seasons get their episode list fetched as well
     * @return the failure of the first season whose episodes the provider
     *         could not be reached for, or null when every list asked for
     *         arrived or was refused for good
     */
    private MetadataProviderException syncSeasons(Title title, ProviderTitleDetail detail,
                                                  java.util.function.Predicate<ProviderSeasonSummary> refetchEpisodes) {
        MetadataProviderException missed = null;
        boolean complete = true;
        java.util.Map<Season, java.util.Set<Integer>> listed = new java.util.LinkedHashMap<>();
        java.util.Map<Integer, SeasonFetch.Answer> fetched = SeasonFetch.all(provider, title.getTmdbId(),
                detail.seasons().stream().filter(refetchEpisodes).map(ProviderSeasonSummary::seasonNumber).toList(),
                CANONICAL_LANGUAGE);
        for (ProviderSeasonSummary summary : detail.seasons()) {
            Season season = seasons.findByTitleIdAndSeasonNumber(title.getId(), summary.seasonNumber())
                    .orElseGet(() -> new Season(title, summary.seasonNumber()));
            season.setTmdbId(summary.providerId());
            season.setName(summary.name());
            season.setOverview(summary.overview());
            season.setAirDate(summary.airDate());
            season.setEpisodeCount(summary.episodeCount());
            season.setPosterPath(summary.posterPath());
            Season saved = seasons.save(season);
            SeasonFetch.Answer answer = fetched.get(summary.seasonNumber());
            if (answer == null) {
                continue;
            }

            try {
                listed.put(saved, syncEpisodes(saved, answer.get()));
            } catch (MetadataProviderException e) {
                // One unavailable season should not abort the whole import.
                // Only the provider's failures: after one of the database's
                // the transaction is over, and going on would hide why.
                log.warn("Could not import episodes for {} season {}: {}",
                        title.getPrimaryTitle(), summary.seasonNumber(), e.getMessage());
                complete = false;
                if (missed == null && e.isTemporary()) {
                    missed = e;
                }
            }
        }
        // An empty or a short list is an answer cut off, not a season that
        // shrank; it counts as one that did not come.
        complete &= listed.entrySet().stream().allMatch(entry -> {
            Integer expected = entry.getKey().getEpisodeCount();
            return expected == null || entry.getValue().size() >= expected;
        });
        // Only once every list has arrived in full: episodes that moved to a season
        // that did not come would be gone from both, and a series somebody is
        // in the middle of would look finished. And at the very end, so that
        // nobody's mark waits for the provider behind the lock.
        if (complete) {
            listed.forEach((season, numbers) -> {
                if (season.getEpisodeCount() != null && !numbers.isEmpty()) {
                    dropOtherEpisodes(title, season, numbers);
                }
            });
            dropMissingSeasons(title, detail);
        }
        return missed;
    }

    /** Seasons the provider merged into another or took back (#449). */
    private void dropMissingSeasons(Title title, ProviderTitleDetail detail) {
        java.util.Set<Integer> listed = detail.seasons().stream()
                .map(ProviderSeasonSummary::seasonNumber).collect(java.util.stream.Collectors.toSet());
        long regular = listed.stream().filter(number -> number > 0).count();
        if (regular == 0 || detail.numberOfSeasons() == null || regular < detail.numberOfSeasons()) {
            return; // not a list to take anything away on
        }
        for (Season season : seasons.findByTitleIdOrderBySeasonNumberAsc(title.getId())) {
            if (!listed.contains(season.getSeasonNumber())) {
                dropOtherEpisodes(title, season, java.util.Set.of());
                seasons.deleteIfEmpty(season.getId());
            }
        }
    }

    /**
     * Takes away the episodes of a season the provider no longer lists (#449).
     * It announces ten and makes eight, or renumbers; the two left over would
     * air on their old dates, stand in Up Next and keep the series from ever
     * being finished.
     *
     * <p>One somebody has watched stays, for their history, but loses its date
     * and with it its place in everybody's progress.
     */
    private void dropOtherEpisodes(Title title, Season season, java.util.Set<Integer> listed) {
        List<Long> others = episodes.lockOthersOfSeason(season.getId(),
                listed.isEmpty() ? List.of(-1) : listed);
        if (others.isEmpty()) {
            return;
        }
        int deleted = episodes.deleteUnused(others);
        int undated = episodes.clearAirDates(others);
        if (deleted + undated > 0) {
            log.info("{} season {}: {} episodes the provider no longer lists removed, {} kept without a date",
                    title.getPrimaryTitle(), season.getSeasonNumber(), deleted, undated);
        }
    }

    /** @return the numbers of the episodes the provider lists */
    private java.util.Set<Integer> syncEpisodes(Season season, ProviderSeasonDetail detail) {
        // All at once: a query for each episode was most of what a long
        // series cost the database (#708).
        java.util.Set<Integer> listed = detail.episodes().stream()
                .map(ProviderEpisode::episodeNumber).collect(java.util.stream.Collectors.toSet());
        java.util.Map<Integer, Episode> held = new java.util.HashMap<>();
        for (Episode episode : episodes.findBySeasonIdAndEpisodeNumberIn(season.getId(), listed)) {
            held.put(episode.getEpisodeNumber(), episode);
        }
        for (ProviderEpisode source : detail.episodes()) {
            Episode episode = held.computeIfAbsent(source.episodeNumber(), number -> new Episode(season, number));
            episode.setTmdbId(source.providerId());
            episode.setName(source.name());
            episode.setOverview(source.overview());
            episode.setAirDate(source.airDate());
            episode.setRuntimeMinutes(source.runtimeMinutes());
            episode.setStillPath(source.stillPath());
            episode.setTmdbVoteAverage(source.voteAverage());
            // Only the labels Coming up reads; anything else TMDB invents
            // later must not overflow the column and fail the season.
            String type = source.episodeType(); // often absent: Set.of refuses contains(null)
            episode.setEpisodeType(type != null && KNOWN_EPISODE_TYPES.contains(type) ? type : null);
            episodes.save(episode);
        }

        return listed;
    }
}

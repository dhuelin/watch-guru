package com.dhuelin.dev.watchguru.provider.tmdb;

import com.dhuelin.dev.watchguru.catalog.domain.Anime;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.MetadataProviderNotConfiguredException;
import com.dhuelin.dev.watchguru.provider.resilience.ResilientCaller;
import com.dhuelin.dev.watchguru.provider.model.ProviderCastMember;
import com.dhuelin.dev.watchguru.provider.model.ProviderEpisode;
import com.dhuelin.dev.watchguru.provider.model.ProviderGenre;
import com.dhuelin.dev.watchguru.provider.model.ProviderOffer;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderWatchService;
import com.dhuelin.dev.watchguru.streaming.domain.OfferType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** {@link MetadataProvider} backed by the TMDB v3 REST API. */
@Component
public class TmdbMetadataProvider implements MetadataProvider {

    private static final Logger log = LoggerFactory.getLogger(TmdbMetadataProvider.class);

    private final RestClient client;
    private final TmdbProperties properties;
    private final ResilientCaller caller;

    public TmdbMetadataProvider(RestClient tmdbRestClient,
                                TmdbProperties properties,
                                ResilientCaller tmdbResilientCaller) {
        this.client = tmdbRestClient;
        this.properties = properties;
        this.caller = tmdbResilientCaller;
    }

    @Override
    public String sourceName() {
        return "tmdb";
    }

    @Override
    public ProviderSearchPage search(String query, int page, String language) {
        requireToken();
        TmdbResponses.MultiSearch response = get(uriBuilder -> uriBuilder
                        .path("/search/multi")
                        .queryParam("query", query)
                        .queryParam("page", Math.max(page, 1))
                        .queryParam("language", language(language))
                        .queryParam("include_adult", false)
                        .build(),
                TmdbResponses.MultiSearch.class,
                "search");

        if (response == null || response.results() == null) {
            return new ProviderSearchPage(List.of(), page, 0, 0);
        }

        // /search/multi also returns people; only movies and series are catalogued.
        List<ProviderTitleSummary> summaries = response.results().stream()
                .map(this::toSummary)
                .filter(Objects::nonNull)
                .toList();

        return new ProviderSearchPage(summaries, response.page(), response.totalPages(), response.totalResults());
    }

    @Override
    public ProviderTitleDetail fetchDetail(TitleType titleType, long providerId, String language) {
        requireToken();
        TmdbResponses.TitleDetail detail = get(uriBuilder -> uriBuilder
                        .path("/{type}/{id}")
                        .queryParam("language", language(language))
                        // TV detail carries imdb_id only under external_ids.
                        .queryParam("append_to_response", "external_ids")
                        .build(titleType.tmdbPath(), providerId),
                TmdbResponses.TitleDetail.class,
                "detail");

        if (detail == null) {
            throw new MetadataProviderException(
                    "TMDB returned no detail for " + titleType + " " + providerId);
        }
        return toDetail(titleType, detail);
    }

    @Override
    public ProviderSeasonDetail fetchSeason(long seriesProviderId, int seasonNumber, String language) {
        requireToken();
        TmdbResponses.SeasonDetail season = get(uriBuilder -> uriBuilder
                        .path("/tv/{id}/season/{seasonNumber}")
                        .queryParam("language", language(language))
                        .build(seriesProviderId, seasonNumber),
                TmdbResponses.SeasonDetail.class,
                "season");

        if (season == null) {
            throw new MetadataProviderException(
                    "TMDB returned no season " + seasonNumber + " for series " + seriesProviderId);
        }

        ProviderSeasonSummary summary = new ProviderSeasonSummary(
                season.id(),
                season.seasonNumber() != null ? season.seasonNumber() : seasonNumber,
                season.name(),
                season.overview(),
                parseDate(season.airDate()),
                season.episodes() == null ? 0 : season.episodes().size(),
                season.posterPath());

        List<ProviderEpisode> episodes = season.episodes() == null ? List.of()
                : season.episodes().stream()
                .map(e -> new ProviderEpisode(
                        e.id(),
                        e.seasonNumber() != null ? e.seasonNumber() : summary.seasonNumber(),
                        e.episodeNumber(),
                        e.name(),
                        e.overview(),
                        parseDate(e.airDate()),
                        e.runtime(),
                        e.stillPath(),
                        e.voteAverage(),
                        e.episodeType()))
                .filter(e -> e.episodeNumber() != null)
                .toList();

        return new ProviderSeasonDetail(summary, episodes);
    }

    @Override
    public List<ProviderOffer> fetchOffers(TitleType titleType, long providerId, String region) {
        requireToken();
        String resolvedRegion = region(region);

        TmdbResponses.WatchProviders response = get(uriBuilder -> uriBuilder
                        .path("/{type}/{id}/watch/providers")
                        .build(titleType.tmdbPath(), providerId),
                TmdbResponses.WatchProviders.class,
                "watch providers");

        if (response == null || response.results() == null) {
            return List.of();
        }
        TmdbResponses.RegionOffers offers = response.results().get(resolvedRegion);
        if (offers == null) {
            return List.of();
        }

        List<ProviderOffer> result = new ArrayList<>();
        collectOffers(result, offers.flatrate(), OfferType.FLATRATE, offers.link());
        collectOffers(result, offers.rent(), OfferType.RENT, offers.link());
        collectOffers(result, offers.buy(), OfferType.BUY, offers.link());
        collectOffers(result, offers.ads(), OfferType.ADS, offers.link());
        collectOffers(result, offers.free(), OfferType.FREE, offers.link());
        return result;
    }

    @Override
    public List<ProviderWatchService> listWatchServices(String region) {
        requireToken();
        String resolvedRegion = region(region);

        List<TmdbResponses.WatchProviderList> lists = new ArrayList<>();
        for (String type : List.of("movie", "tv")) {
            lists.add(get(uriBuilder -> uriBuilder
                            .path("/watch/providers/{type}")
                            .queryParam("watch_region", resolvedRegion)
                            .build(type),
                    TmdbResponses.WatchProviderList.class,
                    "watch provider list"));
        }
        return mergeWatchServices(lists, resolvedRegion);
    }

    /**
     * The film and series provider lists as one: they overlap heavily but are
     * not identical, so they are merged by provider id, and a service listed
     * in both keeps the more prominent of its two places.
     */
    static List<ProviderWatchService> mergeWatchServices(
            List<TmdbResponses.WatchProviderList> lists, String region) {
        Map<Long, ProviderWatchService> merged = new java.util.LinkedHashMap<>();
        for (TmdbResponses.WatchProviderList response : lists) {
            if (response == null || response.results() == null) {
                continue;
            }
            for (TmdbResponses.WatchProvider provider : response.results()) {
                if (provider.providerId() == null) {
                    continue;
                }
                merged.merge(provider.providerId(),
                        new ProviderWatchService(provider.providerId(), provider.providerName(),
                                provider.logoPath(), priorityIn(provider, region)),
                        (first, second) -> second.displayPriority() != null
                                && (first.displayPriority() == null
                                        || second.displayPriority() < first.displayPriority())
                                ? new ProviderWatchService(first.serviceProviderId(), first.name(),
                                        first.logoPath(), second.displayPriority())
                                : first);
            }
        }
        return List.copyOf(merged.values());
    }

    /**
     * The service's prominence in the region asked for. The per-country map
     * is the one that answers that; the single figure beside it is TMDB's
     * own fallback and is used only when the map has nothing for the region.
     */
    private static Integer priorityIn(TmdbResponses.WatchProvider provider, String region) {
        Map<String, Integer> byRegion = provider.displayPriorities();
        if (byRegion != null && byRegion.get(region) != null) {
            return byRegion.get(region);
        }
        return provider.displayPriority();
    }

    // ---------- mapping ----------

    @Override
    public ProviderSearchPage trending(int page, String language) {
        requireToken();
        // /trending/all returns the same result shape as /search/multi, people
        // included, so the summary mapping and the people filter below are the
        // ones already proven by search rather than a second copy.
        //
        // The week window rather than the day: a daily list churns enough that
        // the screen looks different every time it is opened, which reads as
        // instability rather than freshness.
        TmdbResponses.MultiSearch response = get(uriBuilder -> uriBuilder
                        .path("/trending/all/week")
                        .queryParam("page", Math.max(page, 1))
                        .queryParam("language", language(language))
                        .build(),
                TmdbResponses.MultiSearch.class,
                "trending");

        if (response == null || response.results() == null) {
            return new ProviderSearchPage(List.of(), page, 0, 0);
        }

        List<ProviderTitleSummary> summaries = response.results().stream()
                .map(this::toSummary)
                .filter(Objects::nonNull)
                .toList();

        return new ProviderSearchPage(summaries, response.page(), response.totalPages(), response.totalResults());
    }

    @Override
    public java.util.Optional<Long> findByExternalId(TitleType titleType, ExternalSource source, String externalId) {
        requireToken();
        TmdbResponses.FindResults response = get(uriBuilder -> uriBuilder
                        .path("/find/{id}")
                        .queryParam("external_source", source.tmdbName())
                        .build(externalId),
                TmdbResponses.FindResults.class,
                "find");
        if (response == null) {
            return java.util.Optional.empty();
        }
        List<TmdbResponses.FindHit> hits = titleType == TitleType.TV_SERIES
                ? response.tvResults() : response.movieResults();
        if (hits == null) {
            return java.util.Optional.empty();
        }
        // More than one title under one external id is a mistake in somebody's
        // data, and picking one would be a guess.
        List<Long> ids = hits.stream().map(TmdbResponses.FindHit::id).filter(Objects::nonNull).distinct().toList();
        return ids.size() == 1 ? java.util.Optional.of(ids.getFirst()) : java.util.Optional.empty();
    }

    @Override
    public List<ProviderTitleSummary> recommendations(TitleType titleType, long providerId, String language) {
        requireToken();
        TmdbResponses.MultiSearch response = get(uriBuilder -> uriBuilder
                        .path("/{type}/{id}/recommendations")
                        .queryParam("language", language(language))
                        .build(titleType.tmdbPath(), providerId),
                TmdbResponses.MultiSearch.class,
                "recommendations");
        if (response == null || response.results() == null) {
            return List.of();
        }
        // Recommendations of a film can be series and the other way round, so
        // media_type is trusted where TMDB sends it and the asked-for type is
        // only the fallback.
        return response.results().stream()
                .map(result -> toSummary(result, titleType))
                .filter(Objects::nonNull)
                .toList();
    }

    @Override
    public List<ProviderCastMember> cast(TitleType titleType, long providerId, String language, int limit) {
        requireToken();
        // A series' plain credits list only its latest season; the aggregate
        // covers the whole run, which is what the title screen is about.
        String path = titleType == TitleType.MOVIE ? "/{type}/{id}/credits" : "/{type}/{id}/aggregate_credits";
        TmdbResponses.Credits credits = get(uriBuilder -> uriBuilder
                        .path(path)
                        .queryParam("language", language(language))
                        .build(titleType.tmdbPath(), providerId),
                TmdbResponses.Credits.class,
                "credits");
        if (credits == null || credits.cast() == null) {
            return List.of();
        }
        return mergeCast(credits.cast(), limit);
    }

    /**
     * Billing order, one entry per person. A film's credits list someone
     * once per part (Peter Sellers three times in Dr. Strangelove); those
     * become one entry at their first billing, the parts joined with " / "
     * as TMDB's own site does. The limit applies after merging.
     */
    static List<ProviderCastMember> mergeCast(List<TmdbResponses.CastCredit> cast, int limit) {
        java.util.LinkedHashMap<Long, java.util.List<TmdbResponses.CastCredit>> byPerson = new java.util.LinkedHashMap<>();
        cast.stream()
                .filter(c -> c.id() != null && c.name() != null && !c.name().isBlank())
                .sorted(java.util.Comparator.comparing(
                        (TmdbResponses.CastCredit c) -> c.order() == null ? Integer.MAX_VALUE : c.order()))
                .forEach(c -> byPerson.computeIfAbsent(c.id(), id -> new java.util.ArrayList<>()).add(c));
        return byPerson.values().stream()
                .limit(Math.max(limit, 0))
                .map(credits -> {
                    TmdbResponses.CastCredit first = credits.getFirst();
                    String characters = credits.stream()
                            .map(TmdbMetadataProvider::character)
                            .filter(Objects::nonNull)
                            .distinct()
                            .collect(java.util.stream.Collectors.joining(" / "));
                    return new ProviderCastMember(first.id(), first.name(),
                            characters.isEmpty() ? null : characters, first.profilePath());
                })
                .toList();
    }

    /** The role, or for a series the role with the most episodes. */
    private static String character(TmdbResponses.CastCredit credit) {
        String character = credit.character();
        if ((character == null || character.isBlank()) && credit.roles() != null) {
            character = credit.roles().stream()
                    .filter(r -> r.character() != null && !r.character().isBlank())
                    .max(java.util.Comparator.comparing(
                            (TmdbResponses.Role r) -> r.episodeCount() == null ? 0 : r.episodeCount()))
                    .map(TmdbResponses.Role::character)
                    .orElse(null);
        }
        return character == null || character.isBlank() ? null : character;
    }

    @Override
    public ProviderSearchPage discover(TitleType titleType, List<Long> genreIds, boolean byVoteCount,
                                       int page, String language) {
        requireToken();
        // A pipe means "any of": a deck that asked for all of somebody's genres
        // at once would only ever show the few titles that are crime, sci-fi
        // and comedy together.
        String genres = genreIds == null ? "" : genreIds.stream()
                .map(String::valueOf)
                .collect(java.util.stream.Collectors.joining("|"));
        TmdbResponses.MultiSearch response = get(uriBuilder -> {
                    var builder = uriBuilder
                            .path("/discover/{type}")
                            .queryParam("page", Math.max(page, 1))
                            .queryParam("language", language(language))
                            .queryParam("include_adult", false)
                            .queryParam("sort_by", byVoteCount ? "vote_count.desc" : "popularity.desc")
                            // Keeps out the long tail of titles with three votes and no poster.
                            .queryParam("vote_count.gte", byVoteCount ? 1000 : 200);
                    if (!genres.isEmpty()) {
                        builder = builder.queryParam("with_genres", genres);
                    }
                    return builder.build(titleType.tmdbPath());
                },
                TmdbResponses.MultiSearch.class,
                "discover");
        if (response == null || response.results() == null) {
            return new ProviderSearchPage(List.of(), page, 0, 0);
        }
        List<ProviderTitleSummary> summaries = response.results().stream()
                .map(result -> toSummary(result, titleType))
                .filter(Objects::nonNull)
                .toList();
        return new ProviderSearchPage(summaries, response.page(), response.totalPages(), response.totalResults());
    }

    @Override
    public ProviderSearchPage popularAnime(int page, String language) {
        requireToken();
        // Series and films together, as anime trackers show them: the rule
        // the filter uses counts Ghibli films too.
        ProviderSearchPage series = discoverAnime(TitleType.TV_SERIES, page, language);
        ProviderSearchPage films = discoverAnime(TitleType.MOVIE, page, language);
        List<ProviderTitleSummary> merged = new java.util.ArrayList<>(series.results());
        merged.addAll(films.results());
        merged.sort(java.util.Comparator.comparing(ProviderTitleSummary::popularity,
                java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())));
        return new ProviderSearchPage(merged, page, Math.max(series.totalPages(), films.totalPages()),
                series.totalResults() + films.totalResults());
    }

    private ProviderSearchPage discoverAnime(TitleType type, int page, String language) {
        TmdbResponses.MultiSearch response = get(uriBuilder -> uriBuilder
                        .path("/discover/{type}")
                        .queryParam("page", Math.max(page, 1))
                        .queryParam("language", language(language))
                        .queryParam("include_adult", false)
                        .queryParam("sort_by", "popularity.desc")
                        .queryParam("vote_count.gte", 100)
                        .queryParam("with_genres", Anime.ANIMATION_GENRE)
                        .queryParam("with_original_language", Anime.LANGUAGE)
                        .build(type.tmdbPath()),
                TmdbResponses.MultiSearch.class,
                "anime");
        if (response == null || response.results() == null) {
            return new ProviderSearchPage(List.of(), page, 0, 0);
        }
        List<ProviderTitleSummary> summaries = response.results().stream()
                .map(result -> toSummary(result, type))
                .filter(Objects::nonNull)
                .toList();
        return new ProviderSearchPage(summaries, response.page(), response.totalPages(), response.totalResults());
    }

    @Override
    public List<ProviderGenre> genres(TitleType titleType, String language) {
        requireToken();
        TmdbResponses.GenreList response = get(uriBuilder -> uriBuilder
                        .path("/genre/{type}/list")
                        .queryParam("language", language(language))
                        .build(titleType.tmdbPath()),
                TmdbResponses.GenreList.class,
                "genres");
        if (response == null || response.genres() == null) {
            return List.of();
        }
        return response.genres().stream()
                .filter(g -> g.id() != null && g.name() != null)
                .map(g -> new ProviderGenre(g.id(), g.name()))
                .toList();
    }

    private ProviderTitleSummary toSummary(TmdbResponses.MultiSearchResult result) {
        return toSummary(result, null);
    }

    private ProviderTitleSummary toSummary(TmdbResponses.MultiSearchResult result, TitleType fallbackType) {
        TitleType type = result.mediaType() == null ? fallbackType : mediaType(result.mediaType());
        if (type == null || result.id() == null) {
            return null;
        }
        boolean movie = type == TitleType.MOVIE;
        return new ProviderTitleSummary(
                result.id(),
                type,
                movie ? result.title() : result.name(),
                movie ? result.originalTitle() : result.originalName(),
                parseDate(movie ? result.releaseDate() : result.firstAirDate()),
                result.overview(),
                result.posterPath(),
                result.backdropPath(),
                result.originalLanguage(),
                result.voteAverage(),
                result.voteCount(),
                result.popularity(),
                Boolean.TRUE.equals(result.adult()),
                result.genreIds() == null ? List.of() : result.genreIds());
    }

    private ProviderTitleDetail toDetail(TitleType titleType, TmdbResponses.TitleDetail detail) {
        boolean movie = titleType == TitleType.MOVIE;

        ProviderTitleSummary summary = new ProviderTitleSummary(
                detail.id(),
                titleType,
                movie ? detail.title() : detail.name(),
                movie ? detail.originalTitle() : detail.originalName(),
                parseDate(movie ? detail.releaseDate() : detail.firstAirDate()),
                detail.overview(),
                detail.posterPath(),
                detail.backdropPath(),
                detail.originalLanguage(),
                detail.voteAverage(),
                detail.voteCount(),
                detail.popularity(),
                Boolean.TRUE.equals(detail.adult()),
                List.of());

        List<ProviderGenre> genres = detail.genres() == null ? List.of()
                : detail.genres().stream()
                .filter(g -> g.id() != null)
                .map(g -> new ProviderGenre(g.id(), g.name()))
                .toList();

        List<ProviderSeasonSummary> seasons = detail.seasons() == null ? List.of()
                : detail.seasons().stream()
                .filter(s -> s.seasonNumber() != null)
                .map(s -> new ProviderSeasonSummary(
                        s.id(), s.seasonNumber(), s.name(), s.overview(),
                        parseDate(s.airDate()), s.episodeCount(), s.posterPath()))
                .toList();

        return new ProviderTitleDetail(
                summary,
                resolveImdbId(detail),
                detail.tagline(),
                detail.homepage(),
                detail.status(),
                resolveRuntime(movie, detail),
                detail.numberOfSeasons(),
                detail.numberOfEpisodes(),
                parseDate(detail.lastAirDate()),
                genres,
                seasons);
    }

    /** Movies expose {@code imdb_id} directly; series only through {@code external_ids}. */
    private static String resolveImdbId(TmdbResponses.TitleDetail detail) {
        if (detail.imdbId() != null && !detail.imdbId().isBlank()) {
            return detail.imdbId();
        }
        if (detail.externalIds() != null
                && detail.externalIds().imdbId() != null
                && !detail.externalIds().imdbId().isBlank()) {
            return detail.externalIds().imdbId();
        }
        return null;
    }

    /** For a series, the first entry of {@code episode_run_time} is the typical length. */
    private static Integer resolveRuntime(boolean movie, TmdbResponses.TitleDetail detail) {
        if (movie) {
            return detail.runtime();
        }
        List<Integer> runTimes = detail.episodeRunTime();
        return runTimes == null || runTimes.isEmpty() ? null : runTimes.getFirst();
    }

    private static void collectOffers(List<ProviderOffer> target,
                                      List<TmdbResponses.WatchProvider> providers,
                                      OfferType offerType,
                                      String link) {
        if (providers == null) {
            return;
        }
        for (TmdbResponses.WatchProvider provider : providers) {
            if (provider.providerId() == null) {
                continue;
            }
            target.add(new ProviderOffer(
                    provider.providerId(), provider.providerName(), provider.logoPath(), offerType, link));
        }
    }

    private static TitleType mediaType(String mediaType) {
        if (mediaType == null) {
            return null;
        }
        return switch (mediaType) {
            case "movie" -> TitleType.MOVIE;
            case "tv" -> TitleType.TV_SERIES;
            default -> null;
        };
    }

    /** TMDB sends {@code ""} rather than omitting unknown dates. */
    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            log.debug("Ignoring unparseable TMDB date '{}'", value);
            return null;
        }
    }

    // ---------- plumbing ----------

    /**
     * Every TMDB call goes through here, which is why the retry policy and
     * circuit breaker are applied at this point rather than per method: a new
     * endpoint added later gets the same protection without anyone remembering
     * to ask for it.
     */
    private <T> T get(java.util.function.Function<org.springframework.web.util.UriBuilder, java.net.URI> uriFunction,
                      Class<T> responseType,
                      String operation) {
        return caller.call(operation, () -> client.get().uri(uriFunction).retrieve().body(responseType));
    }

    private void requireToken() {
        if (!properties.isConfigured()) {
            throw new MetadataProviderNotConfiguredException(
                    "TMDB API token is not configured; set the TMDB_API_TOKEN environment variable");
        }
    }

    private String language(String language) {
        return tmdbLanguage(language, properties.defaultLanguage());
    }

    /**
     * The {@code language} TMDB is asked for. TMDB keeps Brazilian and European
     * Portuguese apart, and a bare {@code pt} picks whichever it finds first;
     * the apps' Portuguese is Brazilian, so {@code pt} becomes {@code pt-BR}.
     */
    static String tmdbLanguage(String language, String defaultLanguage) {
        if (language == null || language.isBlank()) {
            return defaultLanguage;
        }
        return "pt".equalsIgnoreCase(language) ? "pt-BR" : language;
    }

    private String region(String region) {
        return region == null || region.isBlank() ? properties.defaultRegion() : region.toUpperCase();
    }

    /** Absolute URL for a TMDB image path at the requested size. */
    public String imageUrl(String path, String size) {
        if (path == null || path.isBlank()) {
            return null;
        }
        return properties.imageBaseUrl() + "/" + size + path;
    }
}

package com.dhuelin.dev.watchguru.api.dto;

import com.dhuelin.dev.watchguru.catalog.domain.Anime;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.tracking.service.EpisodeListService;
import com.dhuelin.dev.watchguru.tracking.service.SeriesProgressCounts;
import com.dhuelin.dev.watchguru.tracking.service.ComingUpService;
import com.dhuelin.dev.watchguru.tracking.service.UpNextService;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.SyncRun;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.domain.TitleAvailability;
import com.dhuelin.dev.watchguru.streaming.service.AvailabilityService;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Entity-to-response conversion, kept out of the controllers. */
@Component
public class ApiMapper {

    private static final String IMDB_TITLE_URL = "https://www.imdb.com/title/";

    private final ImageUrls images;
    private final CatalogText text;
    private final ContentLanguage language;

    public ApiMapper(ImageUrls images, CatalogText text, ContentLanguage language) {
        this.images = images;
        this.text = text;
        this.language = language;
    }

    /**
     * Loads the translated text for a page of library rows in one query, so
     * a German library is not one query per row. A no-op in English.
     */
    public void prefetchItems(List<WatchlistItem> items) {
        text.prefetch(items.stream().map(WatchlistItem::getTitle).toList(), List.of(), List.of());
    }

    /** As {@link #prefetchItems}, for Up Next: the series and the next episode of each. */
    public void prefetchUpNext(List<UpNextService.UpNext> entries) {
        text.prefetch(entries.stream().map(UpNextService.UpNext::title).toList(), List.of(),
                entries.stream()
                        .flatMap(entry -> Stream.concat(Stream.of(entry.nextEpisode()), entry.following().stream()))
                        .toList());
    }

    /** As {@link #prefetchItems}, for a page of history. */
    public void prefetchEvents(List<WatchEvent> events) {
        text.prefetch(events.stream().map(WatchEvent::getTitle).toList(), List.of(),
                events.stream().map(WatchEvent::getEpisode).filter(java.util.Objects::nonNull).toList());
    }

    public Responses.UserResponse toUser(AppUser user) {
        return new Responses.UserResponse(user.getId(), user.getEmail(), user.getDisplayName(),
                user.getRegion(), user.getLanguage(), user.getTimeZone());
    }

    public Responses.SearchResponse toSearch(ProviderSearchPage page) {
        return toSearch(page, List.of());
    }

    /**
     * @param tracked the caller's library entries among these results; any
     *                that do not match a hit are ignored
     */
    public Responses.SearchResponse toSearch(ProviderSearchPage page, List<WatchlistItem> tracked) {
        Map<String, WatchlistItem> byProviderTitle = new HashMap<>();
        for (WatchlistItem item : tracked) {
            Title title = item.getTitle();
            byProviderTitle.put(providerKey(title.getTitleType(), title.getTmdbId()), item);
        }
        List<Responses.SearchHit> hits = page.results().stream()
                .map(s -> new Responses.SearchHit(
                        s.providerId(), s.titleType(), s.title(), s.originalTitle(),
                        s.releaseDate(), s.overview(), images.poster(s.posterPath()),
                        s.voteAverage(), s.voteCount(),
                        toLibraryEntry(byProviderTitle.get(providerKey(s.titleType(), s.providerId()))),
                        Anime.is(s.genreProviderIds(), s.originalLanguage())))
                .toList();
        return new Responses.SearchResponse(hits, page.page(), page.totalPages(), page.totalResults());
    }

    /** Last month in one card (#257). */
    public Responses.MonthlyWrapResponse toMonthlyWrap(com.dhuelin.dev.watchguru.tracking.service.MonthlyWrap wrap) {
        return new Responses.MonthlyWrapResponse(wrap.year(), wrap.month(), wrap.minutes(), wrap.films(),
                wrap.episodes(), wrap.titles(),
                wrap.topTitles().stream()
                        .map(t -> new Responses.WrapTitleResponse(t.titleId(), t.name(), images.poster(t.posterPath()),
                                t.minutes()))
                        .toList());
    }

    /** One card of the taste deck. */
    public Responses.TasteCard toTasteCard(com.dhuelin.dev.watchguru.taste.TasteService.Card card) {
        var s = card.summary();
        return new Responses.TasteCard(
                s.providerId(), s.titleType(), s.title(), s.originalTitle(), s.releaseDate(), s.overview(),
                images.poster(s.posterPath()), images.backdrop(s.backdropPath()),
                s.voteAverage(), s.voteCount(), card.genres(), s.genreProviderIds(),
                card.reason(), card.becauseOf());
    }

    public Responses.TitleResponse toTitle(Title title, AvailabilityService.Offers availability) {
        return toTitle(title, availability.offers(), availability.checkedAt(), null);
    }

    /**
     * The detail screen's view of a title, including what the caller has
     * recorded about it.
     *
     * @param item the caller's library entry, or null if they have not added
     *             this title. Null is a real answer here and is what the screen
     *             renders its "add" action from.
     */
    public Responses.TitleResponse toTitle(Title title, AvailabilityService.Offers availability, WatchlistItem item) {
        return toTitle(title, availability.offers(), availability.checkedAt(), item);
    }

    /**
     * @param checkedAt when the offers were confirmed against the provider, or
     *                  null if never; see
     *                  {@code TitleResponse.availabilityCheckedAt}. Callers
     *                  with no availability at all pass null, because "we did
     *                  not look" is exactly what they mean
     */
    public Responses.TitleResponse toTitle(Title title, List<TitleAvailability> availability, Instant checkedAt) {
        return toTitle(title, availability, checkedAt, null);
    }

    private Responses.TitleResponse toTitle(Title title, List<TitleAvailability> availability, Instant checkedAt,
                                            WatchlistItem item) {
        List<Responses.GenreResponse> genres = title.getGenres().stream()
                .map(g -> new Responses.GenreResponse(g.getId(), text.genreName(g)))
                .toList();

        List<Responses.AvailabilityResponse> offers = availability == null ? List.of()
                : availability.stream()
                .map(a -> new Responses.AvailabilityResponse(
                        a.getStreamingService().getId(),
                        a.getStreamingService().getName(),
                        images.logo(a.getStreamingService().getLogoPath()),
                        a.getOfferType(),
                        a.getLink(),
                        a.getFetchedAt()))
                .toList();

        return new Responses.TitleResponse(
                title.getId(),
                title.getTmdbId(),
                title.getImdbId(),
                title.getTitleType(),
                text.titleName(title),
                title.getOriginalTitle(),
                text.tagline(title),
                text.overview(title),
                images.poster(title.getPosterPath()),
                images.backdrop(title.getBackdropPath()),
                title.primaryReleaseDate(),
                title.getLastAirDate(),
                title.getProductionStatus(),
                title.getRuntimeMinutes(),
                title.getNumberOfSeasons(),
                title.getNumberOfEpisodes(),
                title.getTmdbVoteAverage(),
                title.getTmdbVoteCount(),
                title.getImdbRating(),
                title.getImdbId() == null ? null : IMDB_TITLE_URL + title.getImdbId(),
                genres,
                offers,
                checkedAt,
                toLibraryEntry(item),
                Anime.is(title));
    }

    private static Responses.LibraryEntry toLibraryEntry(WatchlistItem item) {
        return item == null ? null : new Responses.LibraryEntry(
                item.getId(), item.getStatus(), item.getUserRating(), item.getNotes());
    }

    private static String providerKey(TitleType type, Long providerId) {
        return type + ":" + providerId;
    }

    private static Instant oldestFetch(List<TitleAvailability> availability) {
        return availability == null ? null : availability.stream()
                .map(TitleAvailability::getFetchedAt)
                .filter(java.util.Objects::nonNull)
                .min(Instant::compareTo)
                .orElse(null);
    }

    public Responses.WatchlistItemResponse toWatchlistItem(WatchlistItem item, List<TitleAvailability> availability) {
        return toWatchlistItem(item, availability, null);
    }

    /**
     * @param progress counts for a series, or null for a film or when the
     *                 caller has not gathered them
     */
    public Responses.WatchlistItemResponse toWatchlistItem(WatchlistItem item,
                                                           List<TitleAvailability> availability,
                                                           Responses.SeriesProgress progress) {
        return new Responses.WatchlistItemResponse(
                item.getId(),
                item.getStatus(),
                item.isFavorite(),
                item.getPriority(),
                item.getUserRating(),
                item.getNotes(),
                item.getAddedAt(),
                item.getStartedAt(),
                item.getCompletedAt(),
                // A watchlist row carries whatever offers were passed in and
                // no record of when they were fetched, so the oldest of them
                // is the honest answer, and no offers means no claim at all.
                toTitle(item.getTitle(), availability, oldestFetch(availability)),
                progress);
    }

    /** @param next the episode to watch next, or null for none */
    public Responses.SeriesProgress toSeriesProgress(SeriesProgressCounts counts,
                                                     EpisodeRepository.AiredEpisode next) {
        return new Responses.SeriesProgress(
                (int) counts.watchedEpisodes(),
                (int) counts.airedEpisodes(),
                counts.percentComplete(),
                next == null ? null : next.seasonNumber(),
                next == null ? null : next.episodeNumber());
    }

    public Responses.EpisodeResponse toEpisode(Episode episode, boolean watched, int watchCount) {
        return new Responses.EpisodeResponse(
                episode.getId(),
                episode.getSeasonNumber(),
                episode.getEpisodeNumber(),
                episode.code(),
                text.episodeName(episode),
                text.episodeOverview(episode),
                episode.getAirDate(),
                episode.getRuntimeMinutes(),
                images.still(episode.getStillPath()),
                watched,
                watchCount,
                episode.hasAired());
    }

    public Responses.SeasonResponse toSeason(EpisodeListService.SeasonWithEpisodes season) {
        List<Responses.EpisodeResponse> episodes = season.episodes().stream()
                .map(episode -> toEpisode(episode, season.isWatched(episode), season.watchCount(episode)))
                .toList();

        Season source = season.season();
        return new Responses.SeasonResponse(
                source == null ? null : source.getId(),
                season.seasonNumber(),
                source == null ? null : text.seasonName(source),
                source == null ? null : text.seasonOverview(source),
                source == null ? null : source.getAirDate(),
                source == null ? null : images.poster(source.getPosterPath()),
                season.airedEpisodes(),
                season.watchedEpisodes(),
                episodes);
    }

    public Responses.SeasonsResponse toSeasons(EpisodeListService.SeasonListing listing) {
        text.prefetch(List.of(listing.title()),
                listing.seasons().stream().map(EpisodeListService.SeasonWithEpisodes::season)
                        .filter(java.util.Objects::nonNull).toList(),
                listing.seasons().stream().flatMap(s -> s.episodes().stream()).toList());
        return new Responses.SeasonsResponse(
                listing.title().getId(),
                text.titleName(listing.title()),
                listing.seasons().stream().map(this::toSeason).toList());
    }

    /** As {@link #prefetchUpNext}, for a page of the calendar. */
    public void prefetchComingUp(List<ComingUpService.ComingUp> entries) {
        text.prefetch(entries.stream().map(e -> e.episode().getTitle()).distinct().toList(), List.of(),
                entries.stream().map(ComingUpService.ComingUp::episode).toList());
    }

    public Responses.ComingUpResponse toComingUp(ComingUpService.ComingUp entry) {
        Episode episode = entry.episode();
        return new Responses.ComingUpResponse(
                episode.getId(),
                episode.getTitle().getId(),
                text.titleName(episode.getTitle()),
                images.poster(episode.getTitle().getPosterPath()),
                episode.getSeasonNumber(),
                episode.getEpisodeNumber(),
                episode.code(),
                text.episodeName(episode),
                episode.getAirDate(),
                images.still(episode.getStillPath()),
                entry.kind(),
                entry.serviceName(),
                entry.watched());
    }

    public Responses.UpNextResponse toUpNext(UpNextService.UpNext entry) {
        return new Responses.UpNextResponse(
                entry.title().getId(),
                text.titleName(entry.title()),
                images.poster(entry.title().getPosterPath()),
                entry.nextEpisode().getId(),
                entry.nextEpisode().code(),
                text.episodeName(entry.nextEpisode()),
                images.still(entry.nextEpisode().getStillPath()),
                entry.watchedEpisodes(),
                entry.airedEpisodes(),
                entry.lastWatchedAt(),
                entry.following().stream()
                        .map(episode -> new Responses.UpNextFollowing(
                                episode.getId(), episode.code(), text.episodeName(episode)))
                        .toList(),
                entry.libraryItemId(),
                entry.nextEpisode().getAirDate());
    }

    public Responses.BulkMarkResponse toBulkMark(WatchlistService.BulkMarkResult result) {
        return new Responses.BulkMarkResponse(
                result.titleId(),
                result.newlyMarked(),
                result.alreadyWatched(),
                result.watchedEpisodes(),
                result.airedEpisodes());
    }

    public Responses.WatchEventResponse toWatchEvent(WatchEvent event) {
        return new Responses.WatchEventResponse(
                event.getId(),
                event.getTitle().getId(),
                text.titleName(event.getTitle()),
                event.getEpisode() == null ? null : event.getEpisode().getId(),
                event.getEpisode() == null ? null : event.getEpisode().code(),
                event.getEpisode() == null ? null : text.episodeName(event.getEpisode()),
                event.getWatchedAt(),
                event.getMinutesWatched(),
                event.isRewatch(),
                event.getStreamingService() == null ? null : event.getStreamingService().getName(),
                event.getStreamingService() == null ? null : event.getStreamingService().getId(),
                images.poster(event.getTitle().getPosterPath()),
                event.getRating() == null ? null : event.getRating().intValue(),
                event.getMood(),
                event.getNote());
    }

    /** One feed entry. Call {@link #prefetchEvents} with the entries' events first. */
    public Responses.FeedItemResponse toFeedItem(com.dhuelin.dev.watchguru.social.SocialService.Viewing viewing) {
        WatchEvent event = viewing.latest();
        Title title = event.getTitle();
        return new Responses.FeedItemResponse(
                viewing.person().handle(),
                viewing.person().name(),
                title.getId(),
                title.getTitleType(),
                text.titleName(title),
                images.poster(title.getPosterPath()),
                viewing.episodes(),
                event.getEpisode() == null ? null : event.getEpisode().code(),
                event.getEpisode() == null ? null : text.episodeName(event.getEpisode()),
                event.getWatchedAt(),
                event.isRewatch(),
                event.getId(),
                viewing.likes().count(),
                viewing.likes().liked());
    }

    /** A like on one of the caller's viewings. Call {@link #prefetchEvents} first for a list. */
    public Responses.LikeActivityResponse toLikeActivity(Responses.SocialUserResponse person, WatchEvent event,
                                                         java.time.Instant likedAt) {
        Title title = event.getTitle();
        return new Responses.LikeActivityResponse(
                person,
                event.getId(),
                title.getId(),
                title.getTitleType(),
                text.titleName(title),
                images.poster(title.getPosterPath()),
                event.getEpisode() == null ? null : event.getEpisode().code(),
                event.getEpisode() == null ? null : text.episodeName(event.getEpisode()),
                likedAt);
    }

    /** One recommendation. Call {@link CatalogText#prefetch} with the titles first for a list. */
    public Responses.RecommendationResponse toRecommendation(
            com.dhuelin.dev.watchguru.social.SocialService.Received received) {
        var r = received.recommendation();
        Title title = received.title();
        java.time.LocalDate released = title.primaryReleaseDate();
        return new Responses.RecommendationResponse(
                r.id(),
                r.sender().handle(),
                r.sender().name(),
                title.getId(),
                title.getTitleType(),
                text.titleName(title),
                images.poster(title.getPosterPath()),
                released == null ? null : released.getYear(),
                r.note(),
                r.createdAt(),
                r.seen(),
                received.inLibrary(),
                title.getTmdbId());
    }

    /** One quiz's card. Call {@link #prefetchTitles} with the cards' titles first for a list. */
    public Responses.QuizSummaryResponse toQuizSummary(com.dhuelin.dev.watchguru.social.QuizService.Card card) {
        var s = card.summary();
        Title title = card.title();
        java.time.LocalDate released = title == null ? null : title.primaryReleaseDate();
        return new Responses.QuizSummaryResponse(
                s.id(),
                title == null ? null : title.getId(),
                s.titleType(),
                s.tmdbId(),
                title == null ? s.titleName() : text.titleName(title),
                title == null ? null : images.poster(title.getPosterPath()),
                released == null ? null : released.getYear(),
                s.official(),
                s.authorHandle(),
                s.authorName(),
                s.questions(),
                s.takers(),
                // Not for one or two players, whose average would be their own score.
                s.averageScore() == null || s.takers() < 3 ? null : (int) Math.round(s.averageScore() * 100),
                s.yourScore(),
                s.yourTotal(),
                s.createdAt(),
                card.mine(),
                s.difficulty(),
                s.playerDifficulty(),
                s.upToSeason(),
                s.ratings(),
                s.averageStars() == null || s.ratings() == 0 ? null
                        : Math.round(s.averageStars() * 10) / 10.0,
                s.yourStars(),
                s.yourDifficulty(),
                s.ahead(),
                card.mine() && s.hidden(),
                s.updatedAt());
    }

    public Responses.QuizResponse toQuiz(com.dhuelin.dev.watchguru.social.QuizService.Quiz quiz) {
        boolean mine = quiz.card().mine();
        return new Responses.QuizResponse(toQuizSummary(quiz.card()),
                quiz.questions().stream()
                        .map(q -> mine
                                ? new Responses.QuizQuestionResponse(q.id(), q.text(), q.options(), q.correct(),
                                q.hidden(), q.openFlags(), quiz.questionFlagReason().get(q.id()))
                                : new Responses.QuizQuestionResponse(q.id(), q.text(), q.options(), null, null, null,
                                null))
                        .toList(),
                mine ? quiz.quizFlags().entrySet().stream()
                        .map(e -> new Responses.QuizFlagCount(e.getKey(), e.getValue())).toList() : null);
    }

    /** Loads the localised names of these titles in one go. */
    public void prefetchTitles(List<Title> titles) {
        text.prefetch(titles, List.of(), List.of());
    }

    public Responses.StreamingServiceResponse toService(StreamingService service) {
        return new Responses.StreamingServiceResponse(
                service.getId(), service.getSlug(), service.getName(),
                images.logo(service.getLogoPath()), service.isSupportsSync());
    }

    public Responses.SyncRunResponse toSyncRun(SyncRun run) {
        return new Responses.SyncRunResponse(
                run.getId(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getStatus(),
                run.getItemsImported(),
                run.getItemsSkipped(),
                run.getItemsFailed(),
                inRequestLanguage(run::getErrorMessage),
                run.getItemsTotal(),
                run.getItemsProcessed());
    }

    public Responses.LinkedAccountResponse toLinkedAccount(LinkedStreamingAccount account) {
        return new Responses.LinkedAccountResponse(
                account.getId(),
                toService(account.getStreamingService()),
                account.getAccountLabel(),
                account.getStatus(),
                account.isSyncEnabled(),
                account.getLastSyncAt(),
                inRequestLanguage(account::getLastSyncError));
    }

    /** What a sync said, for the app that asks: it ran without knowing who would (#540). */
    private String inRequestLanguage(Supplier<String> said) {
        return Words.in(language.ofCurrentRequest().orElse(null), said);
    }
}

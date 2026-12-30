package com.dhuelin.dev.watchguru.api.dto;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.OfferType;
import com.dhuelin.dev.watchguru.streaming.domain.SyncStatus;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistSyncNotice;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.service.ComingUpService;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Response bodies. Records are kept flat so the JSON is easy to consume.
 *
 * <p>Fields the server always populates carry {@link Schema} {@code REQUIRED}.
 * This is not decoration: both mobile clients are generated from the resulting
 * document, and an unmarked field becomes optional in Swift and Kotlin. Left
 * unmarked, every screen would null-check an id or a title that cannot actually
 * be null, and the fields that genuinely are optional -- a tagline, an IMDb
 * rating, the next episode of a finished series -- would be indistinguishable
 * from the ones that are not.
 */
public final class Responses {

    private Responses() {
    }

    /**
     * A freshly issued session.
     *
     * <p>The refresh token is returned exactly once, here. It is not stored in
     * a form that can be given back, so a client that loses it has to sign in
     * again -- which is the correct outcome, not a gap.
     *
     * @param expiresIn seconds until the access token expires, rather than an
     *                  absolute time: a client whose clock is wrong would
     *                  otherwise refresh constantly or not at all
     * @param newAccount true when this sign-in created the account, so the
     *                   app can count a sign-up; false on every refresh.
     *                   Always sent, but optional in the spec, so app builds
     *                   that predate it and a backend that predates them
     *                   both keep decoding
     */
    public record SessionResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String accessToken,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String tokenType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long expiresIn,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String refreshToken,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant refreshTokenExpiresAt,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) boolean newAccount
    ) {
    }

    public record UserResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String email,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String displayName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String region,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String language,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String timeZone
    ) {
    }

    /**
     * A provider search hit.
     *
     * @param library the caller's entry for this title, or null if they have
     *                not added it. Lets search mark what is already tracked,
     *                including titles added on another device or in an earlier
     *                session, which the app has no other way to know.
     */
    public record SearchHit(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long providerId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String originalTitle,
            LocalDate releaseDate,
            String overview,
            String posterUrl,
            BigDecimal providerRating,
            Integer providerVoteCount,
            LibraryEntry library,
            /** Japanese animation (#263), for the apps' Anime filter. Optional for older clients' caches. */
            Boolean anime
    ) {
    }

    /**
     * Last month in one card (#257). Required fields throughout: it is never
     * cached offline, so no older snapshot has to decode it.
     */
    public record MonthlyWrapResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int year,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int month,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long minutes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long films,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long episodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long titles,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<WrapTitleResponse> topTitles) {
    }

    /** One of a month's most watched titles. */
    public record WrapTitleResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String posterUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long minutes) {
    }

    public record SearchResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SearchHit> results,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int page,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int totalPages,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long totalResults) {
    }

    public record GenreResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name) {
    }

    public record AvailabilityResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long serviceId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String serviceName,
            String logoUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) OfferType offerType,
            String link,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant fetchedAt
    ) {
    }

    public record TitleResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long providerId,
            String imdbId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String primaryTitle,
            String originalTitle,
            String tagline,
            String overview,
            String posterUrl,
            String backdropUrl,
            LocalDate releaseDate,
            LocalDate lastAirDate,
            String productionStatus,
            Integer runtimeMinutes,
            Integer numberOfSeasons,
            Integer numberOfEpisodes,
            BigDecimal providerRating,
            Integer providerVoteCount,
            BigDecimal imdbRating,
            String imdbUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<GenreResponse> genres,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<AvailabilityResponse> availability,

            /*
             * When the availability above was confirmed with the provider, or
             * null if it never has been.
             *
             * A timestamp rather than a boolean, for two reasons. An empty
             * list with a timestamp means the title is on no service in that
             * country, which is worth saying, while an empty list without one
             * means the provider could not be reached -- a different claim
             * that must not be shown as the first. And availability is cached
             * for a day, so the apps need the age anyway; the offers carry
             * their own timestamps, but a confirmed-empty result has no offers
             * to carry one.
             *
             * Optional, deliberately: a required field added to a response
             * both apps cache offline would make every snapshot written by a
             * previous version undecodable, and an undecodable snapshot is
             * deleted -- costing an offline user their library on upgrade.
             */
            Instant availabilityCheckedAt,

            /**
             * The caller's own entry for this title, or null if they have not
             * added it.
             *
             * <p>On the title response rather than fetched separately because
             * the detail screen needs it to say anything at all about the
             * user's relationship to what they are looking at -- whether it is
             * in their library, where they have got to, what they thought of
             * it. A second request for that would mean the screen renders once
             * as if nothing were tracked and again a moment later.
             *
             * <p>Optional for the same reason as the timestamp above: a
             * required field added to a response both apps cache offline makes
             * every snapshot written by a previous version undecodable.
             */
            LibraryEntry library,

            /**
             * Japanese animation (#263): what the Library's Anime filter and
             * Stats count. Optional for the same reason as the two above.
             */
            Boolean anime
    ) {
    }

    /**
     * What the caller has recorded about a title they added.
     *
     * <p>Not the whole {@link WatchlistItemResponse}: that one carries the
     * title, which would nest a title inside its own response.
     */
    public record LibraryEntry(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long itemId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) WatchStatus status,
            BigDecimal rating,
            String notes
    ) {
    }

    public record WatchlistItemResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) WatchStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean favorite,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int priority,
            BigDecimal userRating,
            String notes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant addedAt,
            Instant startedAt,
            Instant completedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleResponse title,
            /**
             * Progress for a series, null for a film.
             *
             * <p>Carried on the list response on purpose. Without it a library
             * row cannot show a progress bar without one extra request each,
             * which is an N+1 on the screen users open most.
             */
            SeriesProgress progress
    ) {
    }

    /**
     * The counts a library row needs, and where the person is (#289).
     *
     * <p>The next episode is the one Up Next offers ({@code NextEpisode}),
     * for a series being watched and for a Watched one that has aired
     * something since it was finished (#401). Any other finished one says
     * "Watched", and one not started yet has no place to show. Optional, both
     * numbers, so an older app's offline snapshot still decodes.
     */
    public record SeriesProgress(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int watchedEpisodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int airedEpisodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int percentComplete,
            Integer nextSeasonNumber,
            Integer nextEpisodeNumber
    ) {
    }

    public record WatchEventResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String primaryTitle,
            Long episodeId,
            String episodeCode,
            String episodeName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant watchedAt,
            Integer minutesWatched,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean rewatch,
            String streamingServiceName,
            // Optional, both of them, and that is not an oversight: a required
            // field added here stops an older app decoding its offline snapshot
            // of the history, which throws away the cached library to fix a
            // cosmetic gap.
            Long streamingServiceId,
            String posterUrl,
            // Optional like the two above, for the same reason.
            Integer rating,
            com.dhuelin.dev.watchguru.tracking.domain.WatchMood mood,
            String note
    ) {
    }

    /**
     * One episode, with whether the signed-in user has seen it.
     *
     * <p>Watched state is part of this rather than a separate call because the
     * episode list is useless without it: the screen exists to show which
     * episodes are ticked, and fetching that separately would mean two requests
     * to draw one list.
     */
    public record EpisodeResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Integer seasonNumber,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Integer episodeNumber,
            /** "S01E02" style label, so clients do not each format their own. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String code,
            String name,
            String overview,
            LocalDate airDate,
            Integer runtimeMinutes,
            String stillUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean watched,
            /** Greater than one only for a rewatch. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int watchCount,
            /**
             * False for an episode that has not aired. Clients must not offer
             * to mark these, and they are excluded from progress.
             */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean aired
    ) {
    }

    public record SeasonResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Integer seasonNumber,
            String name,
            String overview,
            LocalDate airDate,
            String posterUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int airedEpisodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int watchedEpisodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<EpisodeResponse> episodes
    ) {
    }

    /**
     * Every season of a series with its episodes.
     *
     * <p>Season 0 -- specials -- is included but flagged, so a client can show
     * it while leaving it out of progress. Excluding it entirely would hide
     * episodes people have genuinely watched.
     */
    public record SeasonsResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String primaryTitle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SeasonResponse> seasons
    ) {
    }

    /** One episode on the Coming up calendar. */
    public record ComingUpResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long episodeId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String primaryTitle,
            String posterUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Integer seasonNumber,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Integer episodeNumber,
            /** "S01E02" style label. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String code,
            String episodeName,
            /** The day it airs. TMDB records no hour, so there is none to show. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate airDate,
            String stillUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ComingUpService.Kind kind,
            /** Where it streams in the user's region, when that is already known. */
            String serviceName,
            /** The caller has watched it. Optional, so an app reading an older server treats it as unknown. */
            Boolean watched
    ) {
    }

    /**
     * One in-progress series and the episode to watch next.
     *
     * <p>The shape the Home screen needs, in one row per series.
     */
    public record UpNextResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String primaryTitle,
            String posterUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long nextEpisodeId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String nextEpisodeCode,
            String nextEpisodeName,
            String nextEpisodeStillUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int watchedEpisodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int airedEpisodes,
            /** When this series was last watched; drives the ordering. */
            Instant lastWatchedAt,
            /**
             * What comes after the next episode once that has been watched, a
             * few at most. For a home-screen widget, which has to go on after a
             * mark before it can ask again. Optional, so an app reading an older
             * server treats it as unknown.
             */
            List<UpNextFollowing> following,
            /**
             * The series' library entry, for a change of its status from Up Next
             * (#458). Optional, so an app reading an older server does not offer
             * one.
             */
            Long libraryItemId,
            /** When the next episode aired, so an app can mark a new one (#482). Null when undated. */
            LocalDate nextEpisodeAirDate
    ) {
    }

    /** An episode further along in a series of Up Next. */
    public record UpNextFollowing(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long episodeId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String code,
            String name
    ) {
    }

    /** What a bulk mark actually changed. */
    public record BulkMarkResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            /** Episodes newly marked. Excludes ones already watched. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int newlyMarked,
            /** Already watched, so left alone rather than counted as a rewatch. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int alreadyWatched,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int watchedEpisodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int airedEpisodes
    ) {
    }

    public record StreamingServiceResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String slug,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            String logoUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean supportsSync
    ) {
    }

    /** Surface for the planned Netflix/Disney+ integrations. */
    public record LinkedAccountResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) StreamingServiceResponse service,
            String accountLabel,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LinkStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean syncEnabled,
            Instant lastSyncAt,
            String lastSyncError
    ) {
    }

    /**
     * What one series' notification setting is.
     *
     * <p>Only series the user has said something explicit about are listed.
     * Absence means notify, so a client renders every followed series as on
     * unless it appears here.
     */
    public record SeriesNotificationResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String titleName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean newEpisodes
    ) {
    }

    /**
     * The notification settings screen, in one response.
     *
     * @param reachable the platforms this server can send a notification to
     *                  at all. An app whose own is not among them does not
     *                  offer what cannot arrive (#422). Not required, so that
     *                  an app also works with a server from before this
     */
    public record NotificationSettingsResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean enabled,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SeriesNotificationResponse> series,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int registeredDevices,
            List<DevicePlatform> reachable
    ) {
    }

    /** One title the user could mean, where the file was ambiguous. */
    public record ImportCandidateResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String titleName,
            Integer year
    ) {
    }

    /**
     * One row of the file, and what the catalogue made of it.
     *
     * <p>Unmatched rows are in here too. A row that vanished quietly is a row
     * nobody knows to re-enter.
     */
    public record ImportRowResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String sourceRef,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String titleText,
            Integer year,
            String imdbId,
            Integer seasonNumber,
            Integer episodeNumber,
            String episodeName,
            LocalDate watchedAt,
            BigDecimal rating,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) MatchStatus status,
            Long titleId,
            String titleName,
            Long episodeId,
            String episodeCode,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ImportCandidateResponse> candidates,
            String note
    ) {
    }

    /**
     * What a file would do, before it does anything.
     *
     * @param problems       lines that could not be read at all
     * @param warnings       where this source does not mean quite what it looks
     *                       like -- an IMDb rating date is not a watch date
     * @param alreadyImported rows this user has imported before, which a second
     *                       run will skip rather than duplicate
     */
    public record ImportPreviewResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ImportSource source,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ImportRowResponse> rows,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> problems,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> warnings,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int alreadyImported,
            // Optional, so an app built before batching reads this unchanged.
            // Rows still waiting for a catalogue lookup; 0 when complete.
            Integer pendingRows,
            // Every row of the file, for "matching 120 of 800".
            Integer totalRows,
            // Where to ask for the next batch: POST .../preview/{continuation}.
            // Absent once nothing is pending.
            // For a client that asked for pages it stays while there are rows
            // to fetch: GET .../preview/{continuation}/rows, until it has
            // totalRows of them.
            String continuation
    ) {
    }

    /** More rows of a finished preview, in the order of the file. */
    public record ImportRowsResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ImportRowResponse> rows
    ) {
    }

    /** What a commit actually did. */
    public record ImportResultResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int imported,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int skipped,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int failed,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> problems
    ) {
    }

    /**
     * A media-server connection, and the webhook URL that feeds it.
     *
     * <p>{@code webhookUrl} carries the secret and is returned exactly once,
     * when the connection is made. It is stored only as a hash, so this
     * service cannot show it again -- a user who loses it reconnects, which
     * issues a new one and retires the old.
     *
     * @param setUpHint what the user has to do with the URL, in that server's
     *                  own words: the app can show it verbatim next to a copy
     *                  button rather than knowing three sets of menu names
     */
    public record MediaServerConnectionResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String service,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String serviceName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LinkedAccountResponse account,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String webhookUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String setUpHint
    ) {
    }

    /**
     * Whether a media-server connection is working, and what it has done lately.
     *
     * @param requiresAccountName whether connecting must be given the username
     *                            whose viewing counts. True for Jellyfin and
     *                            Emby, whose webhooks fire for everybody on the
     *                            server; the app asks for it rather than
     *                            letting the connection fail
     * @param recentRuns          newest first. An integration that silently
     *                            stops is worse than one never offered, so the
     *                            last few deliveries are visible rather than
     *                            inferred from whether anything showed up
     */
    public record MediaServerStatusResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String service,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String serviceName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean requiresAccountName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean connected,
            LinkedAccountResponse account,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SyncRunResponse> recentRuns
    ) {
    }

    /** One delivery from a linked service, and what it came to. */
    public record SyncRunResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant startedAt,
            Instant finishedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) SyncStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int itemsImported,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int itemsSkipped,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int itemsFailed,
            String errorMessage,
            @Schema(description = "While RUNNING: how many entries the source had to read, "
                    + "where it says") Integer itemsTotal,
            // Optional in the spec, though always sent: an app built against it
            // must still read the status from a backend that predates it.
            @Schema(description = "While RUNNING: how many of them have been read") Integer itemsProcessed
    ) {
    }

    /**
     * Where to send somebody to authorise Trakt.
     *
     * @param instructions what happens next, in one line the app can show
     *                     verbatim: an OAuth round trip through a browser is
     *                     the one flow where a user can reasonably wonder
     *                     whether they are meant to come back
     */
    public record TraktAuthorizationResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String authorizeUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String instructions
    ) {
    }

    /**
     * A Plex sign-in in progress.
     *
     * @param authorizeUrl where the user approves, on app.plex.tv
     * @param state        what {@code complete} needs to prove this caller
     *                     started it
     * @param pinId        the PIN on plex.tv the sign-in waits on
     * @param code         that PIN's code
     */
    public record PlexAuthorizationResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String authorizeUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String state,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long pinId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String code,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String instructions
    ) {
    }

    /**
     * Whether a Plex account is signed in, and what its last few syncs did.
     *
     * @param connected       false while a sign-in is still waiting for approval
     * @param signInExpired   Plex no longer accepts the sign-in; the app offers
     *                        "Sign in with Plex" again, which replaces it
     */
    public record PlexAccountStatusResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean connected,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean signInExpired,
            LinkedAccountResponse account,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SyncRunResponse> recentRuns,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "The two-way Watchlist switch and what its last run did (#307); "
                            + "off until the person turns it on")
            WatchlistSyncResponse watchlistSync
    ) {
    }

    /**
     * Whether Trakt is connected, and what its last few syncs did.
     *
     * @param watchlistSync the two-way Watchlist switch and what its last run
     *                      did (#305); off until the person turns it on
     */
    public record TraktStatusResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean connected,
            LinkedAccountResponse account,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SyncRunResponse> recentRuns,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) WatchlistSyncResponse watchlistSync
    ) {
    }

    /**
     * Two-way Watchlist sync with one provider (#305).
     *
     * @param lastSyncAt   when it last ran; null until the first run
     * @param addedHere    titles the last run put on the Watchlist here
     * @param removedHere  titles the last run took off the Watchlist here
     * @param addedThere   titles the last run added to the provider's watchlist
     * @param removedThere titles the last run took off the provider's watchlist
     * @param notice       something to tell the person about the last run, or null
     * @param running      a sync of this connection is going right now; the
     *                     apps show it as syncing and look again until it ends
     */
    public record WatchlistSyncResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean enabled,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean running,
            Instant lastSyncAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int addedHere,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int removedHere,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int addedThere,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int removedThere,
            WatchlistSyncNotice notice
    ) {

        /** Off and never run, for a link that is not there. */
        public static final WatchlistSyncResponse OFF =
                new WatchlistSyncResponse(false, false, null, 0, 0, 0, 0, null);

        /** What a link's switch and last run say, and whether a sync is going now. */
        public static WatchlistSyncResponse of(com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync state,
                                               boolean running) {
            WatchlistSyncNotice notice = null;
            if (state.getNote() != null) {
                try {
                    notice = WatchlistSyncNotice.valueOf(state.getNote());
                } catch (IllegalArgumentException ignored) {
                    // A code from a newer version: say nothing rather than fail.
                }
            }
            return new WatchlistSyncResponse(state.isEnabled(), running, state.getSyncedAt(),
                    state.getAddedHere(), state.getRemovedHere(),
                    state.getAddedThere(), state.getRemovedThere(), notice);
        }
    }

    /**
     * What one sync did.
     *
     * @param problems titles that could not be matched, up to a handful. Named
     *                 rather than counted: "3 items could not be matched" is
     *                 not something a person can act on, and a title they
     *                 recognise is
     */
    public record SyncResultResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int imported,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int skipped,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int failed,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> problems,
            @Schema(description = "True when the sync carries on in the background; the counts are "
                    + "then empty and the service's status shows when it ends. "
                    + "Optional for apps talking to a backend that predates it")
            Boolean running
    ) {
        /** A sync that finished before answering. */
        public SyncResultResponse(int imported, int skipped, int failed, List<String> problems) {
            this(imported, skipped, failed, problems, false);
        }
    }

    // ---- social (#90) -----------------------------------------------------

    /**
     * The caller's own standing in the social features.
     *
     * @param enabled           whether this server offers them at all. False,
     *                          the apps show nothing social
     * @param guidelinesVersion the community guidelines version a profile
     *                          must have accepted
     * @param profile           the caller's profile, or null before they have
     *                          made one
     * @param banned            a moderator has barred this account (or an
     *                          earlier one with the same sign-in) from having
     *                          a profile; the apps say so instead of inviting
     *                          them to make one. Optional, for older servers
     */
    public record SocialStatusResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean enabled,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int guidelinesVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String guidelinesUrl,
            OwnSocialProfileResponse profile,
            Boolean banned
    ) {
    }

    /**
     * The caller's own profile.
     *
     * @param guidelinesAccepted false when the guidelines have changed since
     *                           the user agreed to them; every other social
     *                           call is refused until they agree again
     * @param hidden             a moderator has hidden the profile: nobody
     *                           else can see it, whatever its visibility
     * @param shareWatching      the user shares what they watch with their
     *                           followers
     * @param unseenRecommendations recommendations received and not yet looked
     *                           at, for a badge
     */
    public record OwnSocialProfileResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String handle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) com.dhuelin.dev.watchguru.social.Visibility visibility,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int followers,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int following,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int pendingRequests,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean guidelinesAccepted,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean hidden,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean shareWatching,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int unseenRecommendations,
            // Optional in the schema, so an app built against it still reads
            // a server that predates it (#258).
            @Schema(description = "Whether the profile has a public web page.") Boolean webProfile,
            @Schema(description = "Likes on the user's viewings since they last opened the list (#186), for a badge.")
            Integer unseenLikes
    ) {
    }

    /**
     * A profile as its public web page shows it (#258), to anyone: only what
     * its owner chose to show. Never the account's own name, an id or a time
     * of day.
     */
    public record PublicProfileResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String handle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) java.util.List<FavouriteTitleResponse> favourites,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PublicStatsResponse stats,
            @Schema(description = "Newest first; empty unless the owner shares what they watch with everyone.",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            java.util.List<PublicViewingResponse> recent
    ) {
    }

    /** A title as its public web page shows it (#466): the same for everyone. */
    public record PublicTitleResponse(
            @Schema(description = "Ours, for the link into the app.", requiredMode = Schema.RequiredMode.REQUIRED)
            Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            Integer year,
            String posterUrl,
            String overview
    ) {
    }

    /** The profile's figures strip, as the app's own profile shows it. */
    public record PublicStatsResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long hoursLast12Months,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long episodes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long films,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int currentStreakDays
    ) {
    }

    /** One entry of recent watching: a film, an episode, or a run of a series' episodes. */
    public record PublicViewingResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String posterUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int episodeCount,
            String episodeCode,
            String episodeName,
            @Schema(description = "The day, in the owner's time zone.", requiredMode = Schema.RequiredMode.REQUIRED)
            java.time.LocalDate watchedOn
    ) {
    }

    /**
     * Somebody's profile as the caller sees it.
     *
     * @param requiresApproval   following sends a request rather than
     *                           following at once
     * @param followState        where the caller stands with them
     * @param followsYou         they follow the caller
     * @param connectionsVisible whether the caller may open their follower
     *                           and following lists
     * @param isYou              it is the caller's own profile
     */
    public record SocialProfileResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String handle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int followers,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int following,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean requiresApproval,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) com.dhuelin.dev.watchguru.social.FollowState followState,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean followsYou,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean connectionsVisible,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean isYou,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "False for a profile shown only because it follows or asked to follow the "
                            + "caller while set to only me: it can be blocked, reported or removed, not followed.")
            boolean canFollow,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "Whether the caller may see what this person has been watching: they share it, "
                            + "and the caller is an approved follower or the person themselves.")
            boolean watchingVisible,
            @Schema(description = "This person has asked to follow the caller and is waiting for an answer, so "
                    + "the profile can offer Accept and Decline. Optional, for older servers.")
            Boolean requestedYou
    ) {
    }

    /** What saving a handle would meet: free, already the caller's, taken, malformed or not allowed. */
    public record HandleCheckResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            com.dhuelin.dev.watchguru.social.SocialService.HandleCheck result
    ) {
    }

    /**
     * One entry in the feed: a film, or a run of episodes of one series.
     *
     * @param episodeCount 0 for a film; otherwise how many episodes the entry
     *                     stands for
     * @param episodeCode  the newest episode's code, "S01E04"; null for a film
     * @param episodeName  the newest episode's name, when known
     * @param watchedAt    when the newest of them was watched
     * @param id           the newest viewing, which a like is on
     * @param likes        how many people like it
     * @param liked        whether the caller is one of them
     */
    public record FeedItemResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String handle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String posterUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int episodeCount,
            String episodeCode,
            String episodeName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant watchedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean rewatch,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int likes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean liked
    ) {
    }

    /**
     * A like on one of the caller's own viewings (#186). Only the owner sees
     * these; everybody else sees the count on the feed card.
     *
     * @param viewingId   the viewing the like is on, newest of its card
     * @param episodeCode that viewing's episode, "S01E04"; null for a film
     */
    public record LikeActivityResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) SocialUserResponse person,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long viewingId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String posterUrl,
            String episodeCode,
            String episodeName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant likedAt
    ) {
    }

    /** Likes on one feed entry after liking it or taking the like back. */
    public record LikesResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int likes,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean liked
    ) {
    }

    /** A page of the feed. {@code next} is passed back as {@code cursor} for the page after; null at the end. */
    public record FeedPageResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<FeedItemResponse> items,
            String next
    ) {
    }

    /**
     * A title somebody recommended to the caller.
     *
     * @param id   what dismissing or reporting it is addressed by
     * @param note what the sender wrote, if anything
     * @param seen the caller has opened their recommendations since it came
     * @param inLibrary the title is already in the caller's library, with any status; optional, so an app
     *                  reading an older server treats it as unknown
     * @param providerId the title's TMDB id, which adding it to the library takes; optional for the same reason
     */
    public record RecommendationResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String handle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String posterUrl,
            Integer year,
            String note,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean seen,
            Boolean inLibrary,
            Long providerId
    ) {
    }

    /** One person in a list: search results, followers, requests, blocked. */
    public record SocialUserResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String handle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean requiresApproval,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) com.dhuelin.dev.watchguru.social.FollowState followState,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean followsYou,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean isYou
    ) {
    }

    /** Where the caller stands after following. */
    public record FollowResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) com.dhuelin.dev.watchguru.social.FollowState followState
    ) {
    }

    /**
     * A quiz as a list shows it.
     *
     * @param titleId        the title to open, once the catalogue has it; null
     *                       until then, when {@code tmdbId} imports it
     * @param official       one of the service's own; no author then
     * @param takers         how many took it, not counting its author
     * @param averagePercent how people did on their first go, 0 to 100; null
     *                       until three people have taken it
     * @param yourScore      the caller's first score; null before their first go
     * @param mine           the caller wrote it, and may delete it
     */
    public record QuizSummaryResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            Long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long tmdbId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String posterUrl,
            Integer year,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean official,
            String authorHandle,
            String authorName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int questionCount,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int takers,
            Integer averagePercent,
            Integer yourScore,
            Integer yourTotal,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean mine,
            @Schema(description = "How hard the author says it is.", requiredMode = Schema.RequiredMode.REQUIRED)
            com.dhuelin.dev.watchguru.social.QuizStore.Difficulty difficulty,
            @Schema(description = "What most players said, once three have.")
            com.dhuelin.dev.watchguru.social.QuizStore.Difficulty playerDifficulty,
            @Schema(description = "Series: the quiz is about seasons 1 to this. Absent for the whole series.")
            Integer upToSeason,
            @Schema(description = "Players who gave stars.", requiredMode = Schema.RequiredMode.REQUIRED)
            int ratingCount,
            @Schema(description = "Average stars, one decimal; absent until somebody rated.")
            Double averageStars,
            Integer yourStars,
            com.dhuelin.dev.watchguru.social.QuizStore.Difficulty yourDifficulty,
            @Schema(description = "The caller tracks this title and hasn't watched as far as the quiz goes: may spoil.",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            boolean spoilerRisk,
            @Schema(description = "Hidden from players by their flags or ratings; only its author sees this.",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            boolean hidden,
            Instant updatedAt
    ) {
    }

    /**
     * One question to answer. Which option is right is only told after an
     * attempt, except to the quiz's author, who also sees what players flagged.
     */
    public record QuizQuestionResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String text,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> options,
            @Schema(description = "Author only: index of the right option.") Integer correct,
            @Schema(description = "Author only: hidden from players by their flags.") Boolean hidden,
            @Schema(description = "Author only: players with an open flag on it.") Integer flagCount,
            @Schema(description = "Author only: the reason most of them gave.")
            com.dhuelin.dev.watchguru.social.QuizStore.FlagReason flagReason
    ) {
    }

    /** Open flags on a whole quiz for one reason, as its author sees them. */
    public record QuizFlagCount(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            com.dhuelin.dev.watchguru.social.QuizStore.FlagReason reason,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int count
    ) {
    }

    /** A quiz to take. */
    public record QuizResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) QuizSummaryResponse quiz,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<QuizQuestionResponse> questions,
            @Schema(description = "Author only: open flags on the quiz as a whole.")
            List<QuizFlagCount> quizFlags
    ) {
    }

    /**
     * How an attempt went.
     *
     * @param correct    for each question, the index of the right option
     * @param first      this was the caller's first go, the one that counts
     * @param firstScore the score that counts: this one on a first go, the
     *                   first one's after that
     */
    public record QuizResultResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int score,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int total,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Integer> correct,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean first,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int firstScore
    ) {
    }

    /** One card of the taste deck (#120). */
    public record TasteCard(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long providerId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            String originalTitle,
            LocalDate releaseDate,
            String overview,
            String posterUrl,
            String backdropUrl,
            BigDecimal providerRating,
            Integer providerVoteCount,
            /** Up to three genre names, in the content language. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> genres,
            /** Send these back with the swipe. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Long> genreIds,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) com.dhuelin.dev.watchguru.taste.TasteReason reason,
            /** For BECAUSE_YOU_LIKED: the liked title's name. */
            String becauseOf
    ) {
    }

    public record TasteDeckResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<TasteCard> cards) {
    }

    public record TasteSwipeResponse(
            /** The library entry the swipe added, if it added one. */
            Long libraryItemId) {
    }

    public record TasteGenreShare(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) com.dhuelin.dev.watchguru.taste.TasteGenre genre,
            /** Share of all liked weight, 0 to 1. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) double share) {
    }

    /** What the taste setup knows so far, and whether it has been done. */
    public record TasteProfileResponse(
            /** Null until the setup was finished or skipped: then the apps show it. */
            Instant onboardedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) com.dhuelin.dev.watchguru.taste.TasteKinds kinds,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<com.dhuelin.dev.watchguru.taste.TasteGenre> genres,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int seen,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int want,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int notInterested,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int skipped,
            /** Liked genres, strongest first. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<TasteGenreShare> topGenres) {
    }

    /** One of the user's favourite four, as a poster tile needs it. */
    public record FavouriteTitleResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            String posterUrl,
            Integer year
    ) {
    }

    /**
     * People the caller follows who watched a title.
     *
     * @param total how many there are in all; {@code watchers} names the most recent few
     */
    public record TitleWatchersResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int total,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<TitleWatcherResponse> watchers
    ) {
    }

    /**
     * Someone the caller follows who watched a title.
     *
     * @param episodes how many different episodes of a series; 0 for a film
     */
    public record TitleWatcherResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String handle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant lastWatchedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int episodes
    ) {
    }

    /** One person in a title's cast, for the title screen's cast row. */
    public record CastMemberResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long personId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            String character,
            String profileUrl
    ) {
    }

    /** One of the user's custom lists, without its items (#256). */
    public record ListSummaryResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            String description,
            /** Opens the list for anybody signed in who has it; null while the list is private. */
            String shareToken,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int itemCount,
            /** The first few posters, in the list's order. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> posterUrls,
            /** Whether the title asked about is on this list; null when none was asked about. */
            Boolean containsTitle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt
    ) {
    }

    /** A custom list with its items, in the owner's order. */
    public record ListDetailResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            String description,
            String shareToken,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ListItemResponse> items,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt
    ) {
    }

    /** One title on a custom list. */
    public record ListItemResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long titleId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TitleType titleType,
            String posterUrl,
            Integer year,
            String note,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant addedAt
    ) {
    }

    /** Somebody's list, opened with its link. */
    public record SharedListResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            String description,
            /** The owner's Friends name; null when they have no Friends profile. */
            String ownerName,
            /** The owner's Friends @handle, without the @; null as above. */
            String ownerHandle,
            /** Whether the caller made it. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean own,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ListItemResponse> items,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt
    ) {
    }

    /** The app versions the backend still serves (#327), for each platform. */
    public record AppConfigResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AppVersionResponse ios,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AppVersionResponse android,
            @Schema(description = "Whether the apps may show ads (#214); false starts no ad SDK and no "
                    + "tracking prompt. Absent from older backends, which apps read as false.")
            Boolean ads,
            @Schema(description = "Whether sign-in with email and password works (#213): true once "
                    + "the backend can mail its codes. Absent from older backends, which apps read as "
                    + "false and so hide the option.")
            Boolean emailSignIn
    ) {
    }

    /** One platform's versions; a missing value means any version is fine. */
    public record AppVersionResponse(
            @Schema(description = "Below this, the app must be updated before it can be used.", example = "1.2.0")
            String minimumVersion,
            @Schema(description = "Below this, the app suggests updating, once per version.", example = "1.3.0")
            String recommendedVersion,
            @Schema(description = "Where to update; absent to use the app's own store link.")
            String storeUrl
    ) {
    }
}

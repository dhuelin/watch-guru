package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.ImportControllerApi
import dev.huelin.watchguru.api.apis.MeControllerApi
import dev.huelin.watchguru.api.apis.MediaServerControllerApi
import dev.huelin.watchguru.api.apis.NotificationControllerApi
import dev.huelin.watchguru.api.apis.StreamingControllerApi
import dev.huelin.watchguru.api.apis.PlexAccountControllerApi
import dev.huelin.watchguru.api.apis.TraktControllerApi
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.ImportRowsResponse
import dev.huelin.watchguru.api.models.ReviewWatch
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.BulkMarkResponse
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.LogMovieWatched
import dev.huelin.watchguru.api.models.CommitImport
import dev.huelin.watchguru.api.models.CompletePlex
import dev.huelin.watchguru.api.models.CompleteTrakt
import dev.huelin.watchguru.api.models.ConnectMediaServer
import dev.huelin.watchguru.api.models.ImportPreviewResponse
import dev.huelin.watchguru.api.models.ImportResultResponse
import dev.huelin.watchguru.api.models.PreviewImport
import dev.huelin.watchguru.api.models.MarkSeasonWatched
import dev.huelin.watchguru.api.models.MarkWatchedUpTo
import dev.huelin.watchguru.api.models.MediaServerConnectionResponse
import dev.huelin.watchguru.api.models.MediaServerStatusResponse
import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import dev.huelin.watchguru.api.models.RegisterDevice
import dev.huelin.watchguru.api.models.SetWatchlistSync
import dev.huelin.watchguru.api.models.StreamingServiceResponse
import dev.huelin.watchguru.api.models.SyncResultResponse
import dev.huelin.watchguru.api.models.UpdateWatchEvent
import dev.huelin.watchguru.api.models.PlexAccountStatusResponse
import dev.huelin.watchguru.api.models.PlexAuthorizationResponse
import dev.huelin.watchguru.api.models.TraktAuthorizationResponse
import dev.huelin.watchguru.api.models.TraktStatusResponse
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.MonthlyWrapResponse
import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.api.models.SearchResponse
import dev.huelin.watchguru.api.models.TitleProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpdateNotificationSettings
import dev.huelin.watchguru.api.models.UpdateProfile
import dev.huelin.watchguru.api.models.UpdateSeriesNotification
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.UserResponse
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchStats
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import retrofit2.Response
import java.io.IOException

/** The most series the server puts on Up Next (#512). */
const val UP_NEXT_LIMIT = 50

/**
 * The app's single door to the backend.
 *
 * Screens do not touch the generated API interfaces. Everything here returns
 * [ApiResult], so no screen ever handles an HTTP status code or a raw
 * exception, and the mapping from "what went wrong" to "what the user is told"
 * is made once rather than per screen.
 *
 * Contains no Android types on purpose: this is where the app's logic lives,
 * and it stays unit-testable on a plain JVM.
 */
class WatchGuruRepository(
    private val titles: TitleControllerApi,
    private val watchlist: WatchlistControllerApi,
    private val history: WatchHistoryControllerApi,
    private val me: MeControllerApi,
    private val servers: MediaServerControllerApi,
    private val streaming: StreamingControllerApi,
    private val trakt: TraktControllerApi,
    private val plex: PlexAccountControllerApi,
    private val imports: ImportControllerApi,
    private val notifications: NotificationControllerApi,
    private val io: CoroutineDispatcher,
    /** Told about connections and syncs, for analytics (docs/ANALYTICS.md). */
    private val usage: UsageReporter = UsageReporter.NONE,
) {

    suspend fun profile(): ApiResult<UserResponse> = call { me.getProfile() }

    suspend fun updateProfile(update: UpdateProfile): ApiResult<UserResponse> =
        call { me.updateProfile(update) }.also { result ->
            if (result is ApiResult.Success && update.region != null) {
                usage.log(UsageEvent.settingsChanged(UsageEvent.Setting.REGION))
            }
        }

    suspend fun deleteAccount(): ApiResult<Unit> = call { me.deleteAccount() }

    /**
     * Searches the catalogue.
     *
     * The backend suppresses queries shorter than two characters and answers
     * them with an empty page rather than an error, so the UI does not need a
     * matching rule -- but it debounces anyway, because a request per keystroke
     * is wasteful even when it is cheap.
     */
    /** @param anime only anime (#263); the server reads a few pages to find them. */
    suspend fun search(query: String, page: Int = 1, anime: Boolean = false): ApiResult<SearchResponse> =
        call { titles.searchTitles(query = query, page = page, language = null, anime = anime.takeIf { it }) }.openable()

    /**
     * Turns a search result into a title this backend knows, and returns it.
     *
     * Search and trending answer with the provider's id only, and title detail
     * takes the backend's own. Importing is idempotent server-side -- a title
     * already in the catalogue comes straight back -- so this is safe to call
     * every time a result is opened, and its [TitleResponse.id] is the only
     * id the detail screen may be given.
     */
    suspend fun importTitle(
        titleType: TitleControllerApi.TitleTypeImportTitle,
        providerId: Long,
    ): ApiResult<TitleResponse> =
        call { titles.importTitle(titleType = titleType, providerId = providerId, language = null) }

    suspend fun title(titleId: Long, region: String? = null): ApiResult<TitleResponse> =
        call { titles.getTitle(titleId = titleId, region = region) }

    suspend fun library(
        status: WatchlistControllerApi.StatusListWatchlist? = null,
        page: Int = 0,
        size: Int = 20,
    ): ApiResult<List<WatchlistItemResponse>> =
        call { watchlist.listWatchlist(status = status, page = page, size = size) }

    suspend fun addToLibrary(request: AddToWatchlist): ApiResult<WatchlistItemResponse> =
        call { watchlist.addToWatchlist(request) }

    suspend fun updateLibraryItem(
        itemId: Long,
        update: UpdateWatchlistItem,
    ): ApiResult<WatchlistItemResponse> = call { watchlist.updateWatchlistItem(itemId, update) }

    suspend fun removeFromLibrary(itemId: Long): ApiResult<Unit> =
        call { watchlist.removeFromWatchlist(itemId) }

    suspend fun progress(titleId: Long): ApiResult<TitleProgress> =
        call { watchlist.getTitleProgress(titleId) }

    suspend fun markEpisodeWatched(request: LogEpisodeWatched): ApiResult<WatchEventResponse> =
        call { history.logEpisodeWatched(request) }

    /**
     * Records a film as watched, on a date the caller chooses.
     *
     * A film has no episode to mark, so this is the only way one reaches the
     * history -- including for a viewing that happened last month, which is
     * what makes the detail screen the place to log something the history has
     * never seen.
     */
    /**
     * What people are watching this week.
     *
     * The answer to an empty search box: a tracker that shows nothing until a
     * title is typed asks a new user to already know what they want.
     */
    suspend fun trending(page: Int = 1): ApiResult<SearchResponse> =
        call { titles.getTrending(page = page) }.openable()

    /** Popular anime series (#263): the empty box under Search's Anime filter. */
    suspend fun popularAnime(page: Int = 1): ApiResult<SearchResponse> =
        call { titles.getPopularAnime(page = page) }.openable()

    /** Without hits of a kind this build does not know (#438): it could neither open nor add them. */
    private fun ApiResult<SearchResponse>.openable() = map { page ->
        page.copy(results = page.results.filter { it.titleType != SearchHit.TitleType.unknown_default_open_api })
    }

    suspend fun logFilmWatched(request: LogMovieWatched): ApiResult<WatchEventResponse> =
        call { history.logMovieWatched(request) }

    /** Every season of a series with the caller's watched state already folded in. */
    suspend fun seasons(titleId: Long): ApiResult<SeasonsResponse> =
        call { titles.getSeasons(titleId) }

    /**
     * Marks everything up to and including one episode.
     *
     * One request rather than one per episode, and idempotent on the server:
     * a double tap cannot turn a season into rewatches.
     *
     * @param watchedAt when it was marked; when it arrives, if null
     */
    suspend fun markWatchedUpTo(episodeId: Long, watchedAt: Instant? = null): ApiResult<BulkMarkResponse> =
        call { history.markWatchedUpTo(MarkWatchedUpTo(episodeId, watchedAt?.atOffset(ZoneOffset.UTC))) }

    /**
     * Marks every aired episode of one season, and no other season.
     *
     * Idempotent on the server like [markWatchedUpTo], so finishing a
     * half-watched season adds no rewatches.
     *
     * @param watchedAt as for [markWatchedUpTo]
     */
    suspend fun markSeasonWatched(
        titleId: Long,
        seasonNumber: Int,
        watchedAt: Instant? = null,
    ): ApiResult<BulkMarkResponse> = call {
        history.markSeasonWatched(
            MarkSeasonWatched(
                seasonNumber = seasonNumber,
                titleId = titleId,
                watchedAt = watchedAt?.atOffset(ZoneOffset.UTC),
            )
        )
    }

    /**
     * Removes an episode from the watched history entirely.
     *
     * Idempotent server-side, so a retry after a dropped response is safe.
     *
     * @param undo whether this takes back a mark made by mistake
     */
    suspend fun unmarkEpisode(episodeId: Long, undo: Boolean = false): ApiResult<Unit> =
        call { history.unmarkEpisode(episodeId, undo) }

    /**
     * Deletes one history entry, leaving other rewatches of it intact.
     *
     * @param undo whether this takes back a mark made by mistake
     */
    suspend fun deleteWatchEvent(eventId: Long, undo: Boolean = false): ApiResult<Unit> =
        call { history.deleteWatchEvent(eventId, undo) }

    /** The next unwatched episode of every series in progress. */
    suspend fun upNext(limit: Int = UP_NEXT_LIMIT): ApiResult<List<UpNextResponse>> =
        call { history.getUpNext(limit) }

    /** Episodes of the series in the library airing between two days, both inclusive, in calendar order. */
    suspend fun comingUp(from: LocalDate, to: LocalDate): ApiResult<List<ComingUpResponse>> =
        call { history.getComingUp(from, to) }

    /** Last calendar month in one card (#257). */
    suspend fun monthlyWrap(): ApiResult<MonthlyWrapResponse> = call { history.getMonthlyWrap() }

    /**
     * Aggregates over the viewing history.
     *
     * @param period which slice of the history every figure is about; streaks
     *   are always whole-history, whatever this says
     */
    suspend fun stats(
        months: Int = 12,
        period: WatchHistoryControllerApi.PeriodGetStats = WatchHistoryControllerApi.PeriodGetStats.ALL_TIME,
    ): ApiResult<WatchStats> = call { history.getStats(months, period) }.also { result ->
        // All time, every status: the size of the library, as a bucket.
        if (result is ApiResult.Success && period == WatchHistoryControllerApi.PeriodGetStats.ALL_TIME) {
            usage.setProperty(
                UsageEvent.UserProperty.LIBRARY_SIZE,
                UsageEvent.Bucket.count(result.value.byStatus.values.sum().toInt()),
            )
        }
    }

    /**
     * One page of viewing history, newest first.
     *
     * Dates rather than instants for the bounds, and both inclusive: a person
     * filtering their history thinks in days, and the server turns the upper
     * bound into the end of that day in their own zone.
     */
    suspend fun history(
        after: WatchEventResponse? = null,
        size: Int = 50,
        from: LocalDate? = null,
        to: LocalDate? = null,
        type: WatchHistoryControllerApi.TypeGetHistory? = null,
        serviceId: Long? = null,
        query: String? = null,
    ): ApiResult<List<WatchEventResponse>> = call {
        history.getHistory(
            size = size,
            from = from,
            to = to,
            type = type,
            serviceId = serviceId,
            query = query?.trim()?.ifBlank { null },
            beforeId = after?.id,
            beforeAt = after?.watchedAt,
        )
    }

    /** Rating, mood and note on the latest viewing of an episode, replaced together. */
    suspend fun reviewEpisodeWatch(episodeId: Long, review: ReviewWatch): ApiResult<WatchEventResponse> =
        call { history.reviewEpisodeWatch(episodeId, review) }

    /** The same on one entry of the history, whichever viewing it is (#456). */
    suspend fun reviewWatchEvent(eventId: Long, review: ReviewWatch): ApiResult<WatchEventResponse> =
        call { history.reviewWatchEvent(eventId, review) }

    /**
     * Corrects one entry: when it was watched, or where.
     *
     * Null leaves a field alone rather than clearing it, which is what lets a
     * screen send only the thing the user actually changed.
     */
    suspend fun updateWatchEvent(
        eventId: Long,
        watchedAt: OffsetDateTime? = null,
        serviceId: Long? = null,
    ): ApiResult<WatchEventResponse> = call {
        // Named, not positional: the generated model orders its fields
        // alphabetically, so the two nullable arguments sit in the opposite
        // order to this method's own.
        history.updateWatchEvent(
            eventId,
            UpdateWatchEvent(streamingServiceId = serviceId, watchedAt = watchedAt),
        )
    }

    /**
     * The services to offer in a picker (#537): the ones carried in the user's
     * country, most popular there first, without add-on channels and ad
     * tiers, then the connections (Plex, Jellyfin, Emby, Trakt).
     *
     * A server from before #537 does not have that list and answers "not
     * found"; then every service it knows is the answer, as it was before, so
     * a build from `dev` still works against the live server until the backend
     * is deployed.
     *
     * @param withHistory also every service the user's own viewings have.
     */
    suspend fun streamingServices(withHistory: Boolean = false): ApiResult<List<StreamingServiceResponse>> =
        when (val mine = call { streaming.listMyStreamingServices(withHistory) }) {
            ApiResult.Failure.NotFound -> everyStreamingService()
            else -> mine
        }

    /**
     * Every service the server knows, in no useful order: for the names of
     * services the user chose that their country's list no longer has.
     */
    suspend fun everyStreamingService(): ApiResult<List<StreamingServiceResponse>> =
        call { streaming.listStreamingServices() }

    /** Whether a media server is connected, and what it has sent lately. */
    suspend fun mediaServerStatus(service: String): ApiResult<MediaServerStatusResponse> =
        call { servers.getMediaServerStatus(service) }.also { result ->
            val counted = UsageEvent.Service.ofSlug(service)
            if (result is ApiResult.Success && counted != null) usage.noteConnection(counted, result.value.connected)
        }

    /**
     * Connects, or reconnects, a media server.
     *
     * The webhook URL comes back once and is never recoverable: the server
     * keeps only a hash of it. Calling this again issues a new URL and retires
     * the previous one, which is also the way out if somebody pasted theirs
     * where they should not have.
     *
     * @param accountName whose viewing counts. Required by Jellyfin and Emby,
     *   whose webhooks fire for everybody on the server; optional for Plex.
     */
    suspend fun connectMediaServer(
        service: String,
        accountName: String?,
    ): ApiResult<MediaServerConnectionResponse> = call {
        servers.connectMediaServer(service, ConnectMediaServer(accountName = accountName?.trim()?.ifBlank { null }))
    }.also { result -> if (result is ApiResult.Success) connected(UsageEvent.Service.ofSlug(service), true) }

    suspend fun disconnectMediaServer(service: String): ApiResult<Unit> =
        call { servers.disconnectMediaServer(service) }
            .also { result -> if (result is ApiResult.Success) connected(UsageEvent.Service.ofSlug(service), false) }

    /** Whether Trakt is connected, and what its last few syncs did. */
    suspend fun traktStatus(): ApiResult<TraktStatusResponse> = call { trakt.getTraktStatus() }.also { result ->
        if (result is ApiResult.Success) usage.noteConnection(UsageEvent.Service.TRAKT, result.value.connected)
    }

    /**
     * Starts an authorisation and returns where to send the user.
     *
     * Nothing is connected until the browser hands the result back and
     * [completeTrakt] succeeds.
     */
    suspend fun authorizeTrakt(): ApiResult<TraktAuthorizationResponse> =
        call { trakt.authorizeTrakt() }

    /**
     * Finishes an authorisation with what Trakt handed back, under this app's
     * session: the server connects Trakt only for the account that started it.
     */
    suspend fun completeTrakt(code: String, state: String): ApiResult<TraktStatusResponse> =
        call { trakt.completeTrakt(CompleteTrakt(code = code, state = state)) }.also { result ->
            if (result is ApiResult.Success && result.value.connected) connected(UsageEvent.Service.TRAKT, true)
        }

    /** Reads everything watched since the last sync, now. */
    suspend fun syncTrakt(): ApiResult<SyncResultResponse> =
        call { trakt.syncTrakt() }.counted(UsageEvent.Service.TRAKT, UsageEvent.SyncKind.NOW)

    suspend fun disconnectTrakt(): ApiResult<Unit> = call { trakt.disconnectTrakt() }.also { result ->
        if (result is ApiResult.Success) connected(UsageEvent.Service.TRAKT, false)
    }

    /**
     * Turns two-way Watchlist sync with Trakt on or off (#305). Turning it on
     * starts the first sync on the server in the background; the status that
     * comes back says it is running.
     */
    suspend fun setTraktWatchlistSync(enabled: Boolean): ApiResult<TraktStatusResponse> =
        call { trakt.setTraktWatchlistSync(SetWatchlistSync(enabled = enabled)) }

    /** Turns two-way Watchlist sync with the Plex account's Watchlist on or off (#307). */
    suspend fun setPlexWatchlistSync(enabled: Boolean): ApiResult<PlexAccountStatusResponse> =
        call { plex.setPlexWatchlistSync(SetWatchlistSync(enabled = enabled)) }

    /** Whether a Plex account is signed in, and what its last few syncs did. */
    suspend fun plexAccountStatus(): ApiResult<PlexAccountStatusResponse> =
        call { plex.getPlexAccountStatus() }.also { result ->
            if (result is ApiResult.Success) usage.noteConnection(UsageEvent.Service.PLEX_ACCOUNT, result.value.connected)
        }

    /** Starts a Plex sign-in and returns where to approve it. */
    suspend fun authorizePlexAccount(): ApiResult<PlexAuthorizationResponse> =
        call { plex.authorizePlexAccount() }

    /**
     * Finishes a Plex sign-in if the user approved it; `connected` is false
     * while they have not. Under this app's session, so the server finishes it
     * only for the account that started it.
     */
    suspend fun completePlexAccount(state: String, pinId: Long, code: String): ApiResult<PlexAccountStatusResponse> =
        call { plex.completePlexAccount(CompletePlex(code = code, pinId = pinId, state = state)) }.also { result ->
            // Not yet approved comes back as not connected: nothing to count.
            if (result is ApiResult.Success && result.value.connected) connected(UsageEvent.Service.PLEX_ACCOUNT, true)
        }

    suspend fun syncPlexAccount(): ApiResult<SyncResultResponse> =
        call { plex.syncPlexAccount() }.counted(UsageEvent.Service.PLEX_ACCOUNT, UsageEvent.SyncKind.NOW)

    /** Reads the whole Plex history again, in the background (#187). */
    suspend fun fullSyncPlexAccount(): ApiResult<SyncResultResponse> =
        call { plex.fullSyncPlexAccount() }.counted(UsageEvent.Service.PLEX_ACCOUNT, UsageEvent.SyncKind.FULL)

    suspend fun disconnectPlexAccount(): ApiResult<Unit> = call { plex.disconnectPlexAccount() }.also { result ->
        if (result is ApiResult.Success) connected(UsageEvent.Service.PLEX_ACCOUNT, false)
    }

    /** Counts a (dis)connection and keeps `connected_services` in step. */
    private fun connected(service: UsageEvent.Service?, connected: Boolean) {
        service ?: return
        usage.log(if (connected) UsageEvent.serviceConnected(service) else UsageEvent.serviceDisconnected(service))
        usage.noteConnection(service, connected)
    }

    private fun ApiResult<SyncResultResponse>.counted(
        service: UsageEvent.Service,
        kind: UsageEvent.SyncKind,
    ): ApiResult<SyncResultResponse> = also { result ->
        when (result) {
            is ApiResult.Success ->
                usage.log(UsageEvent.syncRun(service, kind, result.value.imported, result.value.running == true))
            // Every caller shows "That sync did not work" for this.
            is ApiResult.Failure -> usage.log(UsageEvent.errorShown(UsageEvent.ErrorArea.SYNC))
        }
    }

    /**
     * Says what a file would do, without doing any of it.
     *
     * The whole file goes up as text rather than as an upload, because it is a
     * CSV of a few hundred kilobytes and a multipart body would buy nothing
     * but a second content type to get wrong. The server caps the length; the
     * caller checks it first so an oversized file is refused on the device
     * rather than after a slow upload.
     */
    suspend fun previewImport(
        file: ImportFile,
        fileName: String?,
        stepwise: Boolean = false,
    ): ApiResult<ImportPreviewResponse> {
        val request = when (file) {
            is ImportFile.Text -> PreviewImport(
                content = file.text,
                fileName = fileName,
                stepwise = stepwise,
                paged = stepwise,
            )
            is ImportFile.Zip -> PreviewImport(
                contentBase64 = java.util.Base64.getEncoder().encodeToString(file.bytes),
                fileName = fileName,
                stepwise = stepwise,
                paged = stepwise,
            )
        }
        return call { imports.previewImport(request) }
    }

    /**
     * Matches the next batch of a file the server is holding from a stepwise
     * preview. Waits when the server is busy: giving up would cost the batches
     * already matched.
     */
    suspend fun continueImportPreview(continuation: String): ApiResult<ImportPreviewResponse> =
        call { whenNotBusy { imports.continueImportPreview(continuation) } }

    /**
     * A finished preview with every row of the file. A long one comes with its
     * first rows only, and the server hands out the rest a page at a time: in
     * one answer they would be several megabytes (#520).
     */
    suspend fun withAllRows(preview: ImportPreviewResponse): ApiResult<ImportPreviewResponse> {
        val continuation = preview.continuation ?: return ApiResult.Success(preview)
        val total = preview.totalRows ?: return ApiResult.Success(preview)
        val rows = preview.rows.toMutableList()
        while (rows.size < total) {
            when (val page = page(continuation, rows.size)) {
                is ApiResult.Success -> {
                    // Never the same question for ever.
                    if (page.value.rows.isEmpty()) return ApiResult.Failure.Unexpected(null, "a page without rows")
                    rows += page.value.rows
                }
                is ApiResult.Failure -> return page
            }
        }
        return ApiResult.Success(preview.copy(rows = rows, continuation = null))
    }

    /** One page, asked for up to three times: a lost answer must not cost the whole file. */
    private suspend fun page(continuation: String, from: Int): ApiResult<ImportRowsResponse> {
        repeat(2) {
            val page = call { whenNotBusy { imports.getImportPreviewRows(continuation, from) } }
            if (page !is ApiResult.Failure.Offline) return page
            delay(1_000)
        }
        return call { whenNotBusy { imports.getImportPreviewRows(continuation, from) } }
    }

    /** Writes the rows the user accepted, and nothing else. */
    suspend fun commitImport(request: CommitImport): ApiResult<ImportResultResponse> =
        call { imports.commitImport(request) }

    /**
     * Registers this install for push, or refreshes a token already known.
     *
     * Safe to repeat: the server treats a token it has already seen as the
     * same device, which is what lets the app send this on every launch
     * without first working out whether anything changed.
     */
    suspend fun registerDevice(request: RegisterDevice): ApiResult<Unit> =
        call { notifications.registerDevice(request) }

    /** Forgets one device. Used on sign-out, while the session still exists. */
    suspend fun unregisterDevice(token: String): ApiResult<Unit> =
        call { notifications.unregisterDevice(token) }

    suspend fun notificationSettings(): ApiResult<NotificationSettingsResponse> =
        call { notifications.getNotificationSettings() }

    /** The global switch. Off here beats any per-series setting. */
    suspend fun setNotificationsEnabled(enabled: Boolean): ApiResult<NotificationSettingsResponse> =
        call { notifications.updateNotificationSettings(UpdateNotificationSettings(enabled = enabled)) }
            .countedAsSetting()

    /**
     * Whether one series may produce new-episode notifications.
     *
     * Returns the whole settings object rather than the one series, so a screen
     * showing both switches cannot end up with a stale global one.
     */
    suspend fun setSeriesNotification(
        titleId: Long,
        newEpisodes: Boolean,
    ): ApiResult<NotificationSettingsResponse> =
        call {
            notifications.updateSeriesNotification(
                titleId = titleId,
                updateSeriesNotification = UpdateSeriesNotification(newEpisodes = newEpisodes),
            )
        }.countedAsSetting()

    private fun ApiResult<NotificationSettingsResponse>.countedAsSetting() = also { result ->
        if (result is ApiResult.Success) usage.log(UsageEvent.settingsChanged(UsageEvent.Setting.NOTIFICATIONS))
    }

    /**
     * Runs one call on the IO dispatcher.
     *
     * The status-to-failure mapping itself lives in [apiCall], shared with
     * [SessionRepository].
     */
    private suspend fun <T> call(block: suspend () -> Response<T>): ApiResult<T> =
        withContext(io) { apiCall(block) }
}

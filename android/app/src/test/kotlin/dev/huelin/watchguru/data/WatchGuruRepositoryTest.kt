package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.MeControllerApi
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.ImportPreviewResponse
import dev.huelin.watchguru.api.models.ImportRowResponse
import dev.huelin.watchguru.api.models.ImportRowsResponse
import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.api.models.SearchResponse
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UserResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.offline.FileStore
import dev.huelin.watchguru.data.offline.InMemoryFileStore
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.di.NetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import retrofit2.Response
import java.io.IOException
import java.time.OffsetDateTime
import org.junit.Test

/**
 * How backend outcomes become things the UI can act on.
 *
 * The mapping matters more than it looks. The backend deliberately keeps
 * serving a user's own library when TMDB is down, so "the catalogue is
 * unavailable" and "you are offline" are different situations with different
 * messages -- and only one of them means the user cannot see their own data.
 */
class WatchGuruRepositoryTest {

    /** Fails every call the same way, so one test can pin one behaviour. */
    private class StubTitles(
        private val responder: suspend () -> Response<SearchResponse>,
    ) : TitleControllerApi {
        override suspend fun searchTitles(query: String, page: Int?, language: String?, anime: Boolean?) = responder()
        override suspend fun getTitle(titleId: Long, region: String?) = notUsed()
        override suspend fun getTrending(page: Int?, language: String?) = responder()
        override suspend fun getPopularAnime(page: Int?, language: String?) = responder()
        override suspend fun importTitle(
            titleType: TitleControllerApi.TitleTypeImportTitle,
            providerId: Long,
            language: String?,
        ) = notUsed()
        override suspend fun getSeasons(titleId: Long) = notUsed()
        private fun notUsed(): Nothing = throw UnsupportedOperationException("not used in this test")
    }

    private class StubMe(private val responder: suspend () -> Response<UserResponse>) : MeControllerApi {
        override suspend fun getProfile() = responder()
        override suspend fun updateProfile(updateProfile: dev.huelin.watchguru.api.models.UpdateProfile) = responder()
        override suspend fun deleteAccount(): Response<Unit> = Response.success(Unit)
    }

    /** The library list, answered by the test; nothing else of it is used. */
    private class StubWatchlist(
        private val pages: suspend (page: Int?, size: Int?) -> Response<List<WatchlistItemResponse>>,
    ) : WatchlistControllerApi {
        override suspend fun addToWatchlist(addToWatchlist: dev.huelin.watchguru.api.models.AddToWatchlist) = notUsed()
        override suspend fun getTitleProgress(titleId: Long) = notUsed()
        override suspend fun listWatchlist(
            status: WatchlistControllerApi.StatusListWatchlist?,
            page: Int?,
            size: Int?,
        ) = pages(page, size)
        override suspend fun removeFromWatchlist(itemId: Long) = notUsed()
        override suspend fun updateWatchlistItem(
            itemId: Long,
            updateWatchlistItem: dev.huelin.watchguru.api.models.UpdateWatchlistItem,
        ) = notUsed()
        private fun notUsed(): Nothing = throw UnsupportedOperationException("not used in this test")
    }

    private fun repositoryWith(
        titles: TitleControllerApi = StubTitles { Response.success(emptyPage()) },
        me: MeControllerApi = StubMe { Response.success(user()) },
        watchlist: WatchlistControllerApi = StubWatchlist { _, _ -> throw UnsupportedOperationException() },
        streaming: dev.huelin.watchguru.api.apis.StreamingControllerApi = object : dev.huelin.watchguru.api.apis.StreamingControllerApi {
            override suspend fun listLinkedAccounts() = fail()
            override suspend fun listStreamingServices() = fail()
            override suspend fun listMyStreamingServices(withHistory: Boolean?) = fail()
            override suspend fun reconcileStreamingServices(region: String?) = fail()
            private fun fail(): Nothing = throw UnsupportedOperationException()
        },
        nextBatch: suspend () -> Response<ImportPreviewResponse> = { throw UnsupportedOperationException() },
        rowsFrom: suspend (Int) -> Response<ImportRowsResponse> = { throw UnsupportedOperationException() },
    ) = WatchGuruRepository(
        titles = titles,
        watchlist = watchlist,
        history = object : WatchHistoryControllerApi {
            override suspend fun getMonthlyWrap() = fail()
            override suspend fun getHistory(
                page: Int?,
                size: Int?,
                from: java.time.LocalDate?,
                to: java.time.LocalDate?,
                type: WatchHistoryControllerApi.TypeGetHistory?,
                serviceId: Long?,
                query: String?,
                beforeId: Long?,
                beforeAt: java.time.OffsetDateTime?,
            ) = fail()
            override suspend fun reviewWatchEvent(
                eventId: Long,
                reviewWatch: dev.huelin.watchguru.api.models.ReviewWatch,
            ) = fail()
            override suspend fun reviewEpisodeWatch(
                episodeId: Long,
                reviewWatch: dev.huelin.watchguru.api.models.ReviewWatch,
            ) = fail()
            override suspend fun updateWatchEvent(
                eventId: Long,
                updateWatchEvent: dev.huelin.watchguru.api.models.UpdateWatchEvent,
            ) = fail()
            override suspend fun getStats(
                months: Int?,
                period: WatchHistoryControllerApi.PeriodGetStats?,
            ) = fail()
            override suspend fun logEpisodeWatched(
                logEpisodeWatched: dev.huelin.watchguru.api.models.LogEpisodeWatched,
            ) = fail()
            override suspend fun logMovieWatched(
                logMovieWatched: dev.huelin.watchguru.api.models.LogMovieWatched,
            ) = fail()
            override suspend fun getUpNext(limit: Int?) = fail()
            override suspend fun getComingUp(from: java.time.LocalDate?, to: java.time.LocalDate?) = fail()
            override suspend fun unmarkEpisode(episodeId: Long, undo: Boolean?) = fail()
            override suspend fun deleteWatchEvent(eventId: Long, undo: Boolean?) = fail()
            override suspend fun markWatchedUpTo(
                markWatchedUpTo: dev.huelin.watchguru.api.models.MarkWatchedUpTo,
            ) = fail()
            override suspend fun markSeasonWatched(
                markSeasonWatched: dev.huelin.watchguru.api.models.MarkSeasonWatched,
            ) = fail()
            private fun fail(): Nothing = throw UnsupportedOperationException()
        },
        me = me,
        servers = object : dev.huelin.watchguru.api.apis.MediaServerControllerApi {
            override suspend fun connectMediaServer(
                service: String,
                connectMediaServer: dev.huelin.watchguru.api.models.ConnectMediaServer?,
            ) = fail()
            override suspend fun disconnectMediaServer(service: String) = fail()
            override suspend fun getMediaServerStatus(service: String) = fail()
            private fun fail(): Nothing = throw UnsupportedOperationException()
        },
        streaming = streaming,
        trakt = object : dev.huelin.watchguru.api.apis.TraktControllerApi {
            override suspend fun authorizeTrakt() = fail()
            override suspend fun completeTrakt(
                completeTrakt: dev.huelin.watchguru.api.models.CompleteTrakt,
            ) = fail()
            override suspend fun disconnectTrakt() = fail()
            override suspend fun getTraktStatus() = fail()
            override suspend fun setTraktWatchlistSync(
                setWatchlistSync: dev.huelin.watchguru.api.models.SetWatchlistSync,
            ) = fail()
            override suspend fun syncTrakt() = fail()
            private fun fail(): Nothing = throw UnsupportedOperationException()
        },
        plex = object : dev.huelin.watchguru.api.apis.PlexAccountControllerApi {
            override suspend fun authorizePlexAccount() = fail()
            override suspend fun completePlexAccount(
                completePlex: dev.huelin.watchguru.api.models.CompletePlex,
            ) = fail()
            override suspend fun disconnectPlexAccount() = fail()
            override suspend fun getPlexAccountStatus() = fail()
            override suspend fun setPlexWatchlistSync(
                setWatchlistSync: dev.huelin.watchguru.api.models.SetWatchlistSync,
            ) = fail()
            override suspend fun syncPlexAccount() = fail()
            override suspend fun fullSyncPlexAccount() = fail()
            private fun fail(): Nothing = throw UnsupportedOperationException()
        },
        imports = object : dev.huelin.watchguru.api.apis.ImportControllerApi {
            override suspend fun previewImport(
                previewImport: dev.huelin.watchguru.api.models.PreviewImport,
            ) = fail()
            override suspend fun commitImport(
                commitImport: dev.huelin.watchguru.api.models.CommitImport,
            ) = fail()
            override suspend fun continueImportPreview(continuation: String) = nextBatch()
            override suspend fun getImportPreviewRows(continuation: String, from: Int) = rowsFrom(from)
            private fun fail(): Nothing = throw UnsupportedOperationException()
        },
        notifications = object : dev.huelin.watchguru.api.apis.NotificationControllerApi {
            override suspend fun getNotificationSettings() = fail()
            override suspend fun registerDevice(
                registerDevice: dev.huelin.watchguru.api.models.RegisterDevice,
            ) = fail()
            override suspend fun unregisterDevice(token: String) = fail()
            override suspend fun updateNotificationSettings(
                updateNotificationSettings:
                    dev.huelin.watchguru.api.models.UpdateNotificationSettings,
            ) = fail()
            override suspend fun updateSeriesNotification(
                titleId: Long,
                updateSeriesNotification:
                    dev.huelin.watchguru.api.models.UpdateSeriesNotification,
            ) = fail()
            private fun fail(): Nothing = throw UnsupportedOperationException()
        },
        io = Dispatchers.Unconfined,
    )

    private fun emptyPage() = SearchResponse(results = emptyList(), page = 1, totalPages = 0, totalResults = 0)

    private fun user() = UserResponse(
        displayName = "Viewer", email = "viewer@example.com", id = 1L,
        language = "en-GB", region = "CH", timeZone = "Europe/Zurich",
    )

    private fun <T> errorResponse(code: Int): Response<T> =
        Response.error(code, "".toResponseBody("application/problem+json".toMediaType()))

    @Test
    fun `a search hit of a kind this build does not know is left out`() = runTest {
        // #438: it could neither be opened nor added.
        fun hit(id: Long, type: SearchHit.TitleType) = SearchHit(providerId = id, title = "Title $id", titleType = type)
        val page = emptyPage().copy(
            results = listOf(hit(1, SearchHit.TitleType.unknown_default_open_api), hit(2, SearchHit.TitleType.MOVIE)),
        )
        val repository = repositoryWith(titles = StubTitles { Response.success(page) })

        listOf(repository.search("title"), repository.trending(), repository.popularAnime()).forEach { result ->
            assertEquals(listOf(2L), result.valueOrNull()?.results?.map { it.providerId })
        }
    }

    /** A long import must not start over because others run at the same time (#520). */
    @Test
    fun `the next batch of an import is asked for again when the server is busy`() = runTest {
        var asked = 0
        val preview = ImportPreviewResponse(
            alreadyImported = 0, problems = emptyList(), rows = emptyList(),
            source = ImportPreviewResponse.Source.IMDB, warnings = emptyList(),
        )
        val result = repositoryWith(nextBatch = {
            if (++asked == 1) {
                Response.error(
                    "".toResponseBody(),
                    okhttp3.Response.Builder()
                        .request(okhttp3.Request.Builder().url("https://example.invalid/").build())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(429)
                        .message("busy")
                        .header("Retry-After", "1")
                        .build(),
                )
            } else {
                Response.success(preview)
            }
        }).continueImportPreview("the-file")

        assertEquals(ApiResult.Success(preview), result)
        assertEquals(2, asked)
    }

    private fun rows(numbers: IntRange) = numbers.map {
        ImportRowResponse(
            candidates = emptyList(), sourceRef = "row:$it",
            status = ImportRowResponse.Status.UNMATCHED, titleText = "Film $it",
        )
    }

    private fun firstOfFive() = ImportPreviewResponse(
        alreadyImported = 0, problems = emptyList(), rows = rows(0..1), warnings = listOf("a note"),
        source = ImportPreviewResponse.Source.NETFLIX, continuation = "the-file", pendingRows = 0, totalRows = 5,
    )

    @Test
    fun `the rows of a long preview are fetched page by page, in order`() = runTest {
        val asked = mutableListOf<Int>()
        val result = repositoryWith(rowsFrom = { from ->
            asked += from
            Response.success(ImportRowsResponse(rows(from..minOf(from + 1, 4))))
        }).withAllRows(firstOfFive())

        val whole = (result as ApiResult.Success).value
        assertEquals(rows(0..4), whole.rows)
        assertEquals(listOf("a note"), whole.warnings)
        assertEquals(listOf(2, 4), asked)
    }

    @Test
    fun `a page whose answer got lost is asked for again, twice at most`() = runTest {
        val asked = mutableListOf<Int>()
        val result = repositoryWith(rowsFrom = { from ->
            asked += from
            if (asked.size < 3) throw IOException("lost")
            Response.success(ImportRowsResponse(rows(from..4)))
        }).withAllRows(firstOfFive())
        assertEquals(rows(0..4), (result as ApiResult.Success).value.rows)
        assertEquals(listOf(2, 2, 2), asked)

        asked.clear()
        val offline = repositoryWith(rowsFrom = { asked += it; throw IOException("lost") }).withAllRows(firstOfFive())
        assertEquals(ApiResult.Failure.Offline, offline)
        assertEquals(3, asked.size)
    }

    @Test
    fun `a preview that is whole asks for nothing more`() = runTest {
        val whole = firstOfFive().copy(rows = rows(0..4), continuation = null)
        assertEquals(ApiResult.Success(whole), repositoryWith().withAllRows(whole))
    }

    @Test
    fun `a page that fails or is empty fails the preview`() = runTest {
        val gone = repositoryWith(rowsFrom = { errorResponse(404) }).withAllRows(firstOfFive())
        assertEquals(ApiResult.Failure.NotFound, gone)
        val empty = repositoryWith(rowsFrom = { Response.success(ImportRowsResponse(emptyList())) })
            .withAllRows(firstOfFive())
        assertTrue(empty is ApiResult.Failure)
    }

    @Test
    fun `a call whose caller has gone is no failure`() = runTest {
        var thrown: Throwable? = null
        try {
            repositoryWith(nextBatch = { throw kotlinx.coroutines.CancellationException("gone") })
                .continueImportPreview("the-file")
        } catch (e: kotlinx.coroutines.CancellationException) {
            thrown = e
        }
        assertEquals("gone", thrown?.message)
    }

    @Test
    fun `a successful call returns its body`() = runTest {
        val result = repositoryWith().search("breaking bad")

        assertTrue(result is ApiResult.Success)
        assertEquals(0L, (result as ApiResult.Success).value.totalResults)
    }

    @Test
    fun `a network failure reads as offline, not as an error`() = runTest {
        val result = repositoryWith(
            titles = StubTitles { throw IOException("no route to host") },
        ).search("breaking bad")

        // Timeouts, DNS failures and unreachable hosts are all one thing to a
        // user standing in a lift.
        assertEquals(ApiResult.Failure.Offline, result)
    }

    @Test
    fun `401 asks for re-authentication rather than showing an error`() = runTest {
        val result = repositoryWith(titles = StubTitles { errorResponse(401) }).search("x")

        assertEquals(ApiResult.Failure.Unauthorised, result)
    }

    @Test
    fun `403 is treated as unauthorised too`() = runTest {
        // The backend answers 404 rather than 403 for another user's item, so a
        // 403 here means the token itself is not acceptable.
        val result = repositoryWith(titles = StubTitles { errorResponse(403) }).search("x")

        assertEquals(ApiResult.Failure.Unauthorised, result)
    }

    @Test
    fun `a TMDB outage is distinct from being offline`() = runTest {
        // The backend reports an unreachable or unconfigured TMDB as 502/503
        // while still serving the user's own library. Collapsing this into
        // Offline would tell people their data is gone when it is not.
        assertEquals(ApiResult.Failure.Upstream, repositoryWith(titles = StubTitles { errorResponse(502) }).search("x"))
        assertEquals(ApiResult.Failure.Upstream, repositoryWith(titles = StubTitles { errorResponse(503) }).search("x"))
    }

    @Test
    fun `a server that says when to ask again is busy, not a catalogue that is down`() = runTest {
        val busy = Response.error<SearchResponse>(
            "{}".toResponseBody("application/problem+json".toMediaType()),
            okhttp3.Response.Builder()
                .request(okhttp3.Request.Builder().url("https://example.org/").build())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(503)
                .message("Service Unavailable")
                .header("Retry-After", "5")
                .build(),
        )
        assertEquals(
            ApiResult.Failure.Unexpected(503, "Service Unavailable", retryAfter = 5),
            repositoryWith(titles = StubTitles { busy }).search("x"),
        )
    }

    @Test
    fun `404 is its own case`() = runTest {
        assertEquals(ApiResult.Failure.NotFound, repositoryWith(titles = StubTitles { errorResponse(404) }).search("x"))
    }

    @Test
    fun `an unrecognised status keeps its code for the bug report`() = runTest {
        val result = repositoryWith(titles = StubTitles { errorResponse(418) }).search("x")

        assertTrue(result is ApiResult.Failure.Unexpected)
        assertEquals(418, (result as ApiResult.Failure.Unexpected).status)
    }

    @Test
    fun `a 204 with no body is a success, not a parse failure`() = runTest {
        // Retrofit hands back a null body for 204. Account deletion and item
        // removal both return 204, so treating null as failure would report
        // every successful delete as an error.
        val result = repositoryWith().deleteAccount()

        assertTrue(result is ApiResult.Success)
    }

    @Test
    fun `map transforms a success and passes a failure through untouched`() {
        val ok: ApiResult<Int> = ApiResult.Success(2)
        assertEquals(ApiResult.Success(4), ok.map { it * 2 })

        val failed: ApiResult<Int> = ApiResult.Failure.Offline
        assertEquals(ApiResult.Failure.Offline, failed.map { it * 2 })
    }

    @Test
    fun `trending fails the same way search does`() = runTest {
        // The shelf is the whole of the search screen before anything is typed,
        // so a failure there has to arrive as something the UI can act on
        // rather than as an empty list that reads as "nothing is trending".
        val result = repositoryWith(
            titles = StubTitles { throw IOException("no route to host") },
        ).trending()

        assertEquals(ApiResult.Failure.Offline, result)
    }

    // MARK: - The whole library (#400)

    private val json = NetworkModule.json()

    private fun item(id: Long) = WatchlistItemResponse(
        addedAt = OffsetDateTime.parse("2026-01-01T12:00:00Z"),
        favorite = false,
        id = id,
        priority = 0,
        status = WatchlistItemResponse.Status.WATCHLIST,
        title = TitleResponse(
            availability = emptyList(),
            genres = emptyList(),
            id = id,
            primaryTitle = "Title $id",
            providerId = id,
            titleType = TitleResponse.TitleType.MOVIE,
        ),
    )

    private fun items(ids: LongRange) = ids.map { item(it) }

    /** The offline layer over a server that answers the library list as the test says. */
    private fun offlineWith(
        files: FileStore,
        pages: suspend (page: Int?, size: Int?) -> Response<List<WatchlistItemResponse>>,
    ) = OfflineRepository(
        network = repositoryWith(watchlist = StubWatchlist(pages)),
        cache = SnapshotCache(files, json),
        queue = MutationQueue(InMemoryFileStore(), json),
        io = Dispatchers.Unconfined,
    )

    private fun ids(result: ApiResult<List<WatchlistItemResponse>>) =
        (result as ApiResult.Success).value.map { it.id }

    @Test
    fun `the library is read to its last page and kept whole for offline`() = runTest {
        val files = InMemoryFileStore()
        val asked = mutableListOf<Pair<Int?, Int?>>()
        val online = offlineWith(files) { page, size ->
            asked += page to size
            Response.success(if (page == 0) items(1L..100L) else items(101L..130L))
        }

        assertEquals((1L..130L).toList(), ids(online.library()))
        assertEquals(listOf<Pair<Int?, Int?>>(0 to 100, 1 to 100), asked)

        // No signal the next time: the whole list comes back, not its first page.
        val offline = offlineWith(files) { _, _ -> throw IOException("no route to host") }
        assertEquals((1L..130L).toList(), ids(offline.library()))
    }

    @Test
    fun `a page that fails gives the last whole library, never half of this one`() = runTest {
        val files = InMemoryFileStore()
        offlineWith(files) { page, _ ->
            Response.success(if (page == 0) items(1L..100L) else items(101L..101L))
        }.library()

        // The signal goes between the first page and the second.
        val result = offlineWith(files) { page, _ ->
            if (page == 0) Response.success(items(200L..299L)) else throw IOException("no route to host")
        }.library()

        assertEquals((1L..101L).toList(), ids(result))
    }

    @Test
    fun `a filtered list is read whole too, and is not what offline shows`() = runTest {
        val files = InMemoryFileStore()
        val asked = mutableListOf<Int?>()
        val result = offlineWith(files) { page, _ ->
            asked += page
            Response.success(if (page == 0) items(1L..100L) else items(101L..101L))
        }.library(WatchlistControllerApi.StatusListWatchlist.WATCHLIST)

        assertEquals(101, ids(result).size)
        assertEquals(listOf<Int?>(0, 1), asked)
        assertEquals(
            ApiResult.Failure.Offline,
            offlineWith(files) { _, _ -> throw IOException("no route to host") }.library(),
        )
    }

    @Test
    fun `a library read that outlives a sign-out is not kept`() = runTest {
        val files = InMemoryFileStore()
        val signedIn = arrayOfNulls<OfflineRepository>(1)
        val repository = offlineWith(files) { _, _ ->
            // Signed out while the answer was on its way.
            signedIn[0]?.clearLocalData()
            Response.success(items(1L..1L))
        }
        signedIn[0] = repository

        repository.library()

        assertEquals(
            ApiResult.Failure.Offline,
            offlineWith(files) { _, _ -> throw IOException("no route to host") }.library(),
        )
    }

    private class StubStreaming(
        private val mine: () -> Response<List<dev.huelin.watchguru.api.models.StreamingServiceResponse>>,
    ) : dev.huelin.watchguru.api.apis.StreamingControllerApi {
        val everyServiceAsked = mutableListOf<Unit>()
        override suspend fun listMyStreamingServices(withHistory: Boolean?) = mine()
        override suspend fun listStreamingServices(): Response<List<dev.huelin.watchguru.api.models.StreamingServiceResponse>> {
            everyServiceAsked += Unit
            return Response.success(listOf(
                dev.huelin.watchguru.api.models.StreamingServiceResponse(
                    id = 7, name = "Every", slug = "every", supportsSync = false),
            ))
        }
        override suspend fun listLinkedAccounts() = throw UnsupportedOperationException()
        override suspend fun reconcileStreamingServices(region: String?) = throw UnsupportedOperationException()
    }

    @Test
    fun `a server without the trimmed list is asked for every service instead`() = runTest {
        val streaming = StubStreaming { Response.error(404, "".toResponseBody("text/plain".toMediaType())) }

        val result = repositoryWith(streaming = streaming).streamingServices()

        assertEquals(listOf("Every"), (result as ApiResult.Success).value.map { it.name })
        assertEquals(1, streaming.everyServiceAsked.size)
    }

    @Test
    fun `any other failure of the trimmed list is reported, not papered over`() = runTest {
        val streaming = StubStreaming { Response.error(500, "".toResponseBody("text/plain".toMediaType())) }

        val result = repositoryWith(streaming = streaming).streamingServices()

        assertTrue(result is ApiResult.Failure)
        assertEquals(0, streaming.everyServiceAsked.size)
    }
}

package dev.huelin.watchguru.ui.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import dev.huelin.watchguru.api.apis.CastControllerApi
import dev.huelin.watchguru.api.apis.NotificationControllerApi
import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import dev.huelin.watchguru.api.models.SeriesNotificationResponse
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.BulkMarkResponse
import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.MarkSeasonWatched
import dev.huelin.watchguru.api.models.MarkWatchedUpTo
import dev.huelin.watchguru.api.models.ReviewWatch
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.TitleProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.CastRepository
import dev.huelin.watchguru.data.MyServices
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.offline.InMemoryFileStore
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.di.NetworkModule
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.OffsetDateTime

/**
 * The title screen around a change (#413, #414): on screen with the tap, kept
 * while it waits for a connection, and taken back with a word when the server
 * refuses it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TitleDetailViewModelTest {

    private val main = StandardTestDispatcher()

    // MARK: - The server

    private var online = true
    private val watched = mutableSetOf(101L)
    private var status: LibraryEntry.Status? = LibraryEntry.Status.WATCHING

    private var type = TitleResponse.TitleType.TV_SERIES

    /** When set, changes are held at the server until it is completed. */
    private var held: CompletableDeferred<Unit>? = null

    /** Which changes [held] is about; all of them unless a test says so. */
    private var holds: (call: String) -> Boolean = { true }

    /** The same for the list of episodes, which is made before the wait. */
    private var listHeld: CompletableDeferred<Unit>? = null
    private var titleHeld: CompletableDeferred<Unit>? = null
    private var refusal = 503
    private var refuses: (call: String) -> Boolean = { false }

    /** Whether the server makes the change it then answers with an error. */
    private var takesItAnyway = false
    private val calls = mutableListOf<String>()

    private suspend fun <T> change(call: String, body: () -> T): Response<T> {
        if (!online) throw IOException("no route to host")
        if (holds(call)) held?.await()
        calls += call
        if (refuses(call) && takesItAnyway) body()
        return if (refuses(call)) Response.error(refusal, "".toResponseBody("application/json".toMediaType()))
        else Response.success(body())
    }

    private fun <T> read(call: String, body: () -> T): Response<T> {
        if (!online) throw IOException("no route to host")
        calls += call
        return if (refuses(call)) Response.error(refusal, "".toResponseBody("application/json".toMediaType()))
        else Response.success(body())
    }

    private val titles = object : TitleControllerApi by unused<TitleControllerApi>() {
        override suspend fun getTitle(titleId: Long, region: String?): Response<TitleResponse> =
            read("title") { TitlePageTest.title(status).copy(titleType = type) }.also { titleHeld?.await() }

        override suspend fun getSeasons(titleId: Long): Response<SeasonsResponse> {
            val answer = read("seasons") { TitlePageTest.seasons(watched) }
            listHeld?.await()
            return answer
        }
    }

    private val watchlist = object : WatchlistControllerApi by unused<WatchlistControllerApi>() {
        override suspend fun getTitleProgress(titleId: Long): Response<TitleProgress> =
            read("progress") { TitlePageTest.progress(watched) }

        override suspend fun updateWatchlistItem(itemId: Long, updateWatchlistItem: UpdateWatchlistItem) =
            change("status ${updateWatchlistItem.status}") {
                updateWatchlistItem.status?.let { status = LibraryEntry.Status.valueOf(it.name) }
                if (updateWatchlistItem.status == UpdateWatchlistItem.Status.COMPLETED) {
                    watched += setOf(101L, 102L, 103L, 201L, 202L)
                }
                item()
            }

        override suspend fun removeFromWatchlist(itemId: Long): Response<Unit> =
            change("remove") { status = null }

        override suspend fun addToWatchlist(addToWatchlist: AddToWatchlist): Response<WatchlistItemResponse> =
            change("add") {
                status = LibraryEntry.Status.WATCHLIST
                item()
            }
    }

    private val history = object : WatchHistoryControllerApi by unused<WatchHistoryControllerApi>() {
        override suspend fun logEpisodeWatched(logEpisodeWatched: LogEpisodeWatched): Response<WatchEventResponse> =
            change("mark ${logEpisodeWatched.episodeId}") {
                watched += logEpisodeWatched.episodeId
                marksMoveStatus()
                WatchEventResponse(
                    id = 1,
                    primaryTitle = "Severance",
                    rewatch = false,
                    titleId = TitlePageTest.TITLE,
                    watchedAt = NOW,
                )
            }

        override suspend fun unmarkEpisode(episodeId: Long, undo: Boolean?): Response<Unit> =
            change("unmark $episodeId") {
                watched -= episodeId
                // Unticking never brings a series back to On hold or Dropped,
                // nor takes it from there.
                if (status != LibraryEntry.Status.ON_HOLD && status != LibraryEntry.Status.DROPPED && status != null) {
                    status = when {
                        watched.isEmpty() -> LibraryEntry.Status.WATCHLIST
                        watched.containsAll(AIRED) -> LibraryEntry.Status.COMPLETED
                        else -> LibraryEntry.Status.WATCHING
                    }
                }
            }

        override suspend fun reviewEpisodeWatch(
            episodeId: Long,
            reviewWatch: ReviewWatch,
        ): Response<WatchEventResponse> =
            change("review $episodeId ${reviewWatch.rating} ${reviewWatch.note}") {
                WatchEventResponse(
                    id = 1, primaryTitle = "Severance", rewatch = false,
                    titleId = TitlePageTest.TITLE, watchedAt = NOW,
                )
            }

        override suspend fun markWatchedUpTo(markWatchedUpTo: MarkWatchedUpTo): Response<BulkMarkResponse> =
            change("up to ${markWatchedUpTo.episodeId}") {
                watched += AIRED.takeWhile { it != markWatchedUpTo.episodeId } + markWatchedUpTo.episodeId
                marksMoveStatus()
                BulkMarkResponse(
                    airedEpisodes = 5, alreadyWatched = 0, newlyMarked = 0,
                    titleId = TitlePageTest.TITLE, watchedEpisodes = watched.size,
                )
            }

        override suspend fun markSeasonWatched(markSeasonWatched: MarkSeasonWatched): Response<BulkMarkResponse> =
            change("season ${markSeasonWatched.seasonNumber}") {
                watched += if (markSeasonWatched.seasonNumber == 1) setOf(101L, 102L, 103L) else setOf(201L, 202L)
                marksMoveStatus()
                BulkMarkResponse(
                    airedEpisodes = 5, alreadyWatched = 0, newlyMarked = 0,
                    titleId = TitlePageTest.TITLE, watchedEpisodes = watched.size,
                )
            }

        override suspend fun getStats(months: Int?, period: WatchHistoryControllerApi.PeriodGetStats?) =
            throw IOException("not asked here")
    }

    /** A mark by hand takes a series on, wherever it was (advanceSeriesStatus). */
    private fun marksMoveStatus() {
        status = if (watched.containsAll(AIRED)) LibraryEntry.Status.COMPLETED else LibraryEntry.Status.WATCHING
    }

    private var notificationSettings: NotificationSettingsResponse? = null

    private val notifications = object : NotificationControllerApi by unused<NotificationControllerApi>() {
        override suspend fun getNotificationSettings() =
            Response.success(notificationSettings ?: throw IOException("not asked here"))
    }

    private val casts = object : CastControllerApi by unused<CastControllerApi>() {
        override suspend fun getCast(titleId: Long) = throw IOException("not asked here")
    }

    private fun item() = WatchlistItemResponse(
        addedAt = NOW,
        favorite = false,
        id = TitlePageTest.ITEM,
        priority = 0,
        status = WatchlistItemResponse.Status.WATCHLIST,
        title = TitlePageTest.title(null),
    )

    // MARK: - The screen

    private val json = NetworkModule.json()
    private val files = InMemoryFileStore()
    private val network = WatchGuruRepository(
        titles = titles,
        watchlist = watchlist,
        history = history,
        me = unused(),
        servers = unused(),
        streaming = unused(),
        trakt = unused(),
        plex = unused(),
        imports = unused(),
        notifications = notifications,
        io = Dispatchers.Unconfined,
    )
    private val offline = OfflineRepository(
        network = network,
        cache = SnapshotCache(files, json),
        queue = MutationQueue(files, json),
        io = Dispatchers.Unconfined,
        background = CoroutineScope(main),
    )

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val events = ProfileEvents()

    private fun open(episodeId: Long? = null) = TitleDetailViewModel(
        repository = network,
        offline = offline,
        services = MyServices(files, json),
        castRepository = CastRepository(casts, Dispatchers.Unconfined),
        profileEvents = events,
        savedStateHandle = SavedStateHandle(
            mapOf(Routes.ARG_TITLE_ID to TitlePageTest.TITLE) +
                listOfNotNull(episodeId?.let { Routes.ARG_EPISODE_ID to it }),
        ),
    )

    private fun test(body: suspend TestScope.(TitleDetailViewModel) -> Unit) = runTest(main) {
        val screen = open()
        advanceUntilIdle()
        calls.clear()
        body(screen)
    }

    private val TitleDetailViewModel.ticked: Set<Long>
        get() = seasons.value!!.seasons.flatMap { it.episodes }.filter { it.watched }.map { it.id }.toSet()

    private val TitleDetailViewModel.entry: LibraryEntry?
        get() = (title.value as UiState.Content).value.library

    @Test
    fun `a notification's link opens its episode, and other ways in open none`() = runTest(main) {
        assertEquals(102L, open(episodeId = 102L).linkedEpisodeId)
        assertNull(open(episodeId = -1L).linkedEpisodeId)
        assertNull(open().linkedEpisodeId)
        advanceUntilIdle()
    }

    // MARK: - The bell (#422)

    private fun bell(settings: NotificationSettingsResponse): Boolean? {
        notificationSettings = settings
        var shown: Boolean? = null
        test { shown = it.notifyNewEpisodes.value }
        return shown
    }

    @Test
    fun `the bell is on unless the series is muted`() {
        val on = NotificationSettingsResponse(
            enabled = true,
            registeredDevices = 1,
            series = emptyList(),
            reachable = listOf(NotificationSettingsResponse.Reachable.ANDROID),
        )
        assertEquals(true, bell(on))
        val muted = SeriesNotificationResponse(titleId = TitlePageTest.TITLE, titleName = "Severance", newEpisodes = false)
        assertEquals(false, bell(on.copy(series = listOf(muted))))
        assertEquals(true, bell(on.copy(series = listOf(muted.copy(titleId = TitlePageTest.TITLE + 1)))))
    }

    @Test
    fun `there is no bell while nothing could ring`() {
        val off = NotificationSettingsResponse(enabled = false, registeredDevices = 1, series = emptyList(),
            reachable = listOf(NotificationSettingsResponse.Reachable.ANDROID))
        assertNull(bell(off))
    }

    @Test
    fun `there is no bell while the server cannot send to Android`() {
        val unreachable = NotificationSettingsResponse(enabled = true, registeredDevices = 0, series = emptyList(),
            reachable = listOf(NotificationSettingsResponse.Reachable.IOS))
        assertNull(bell(unreachable))
        assertNull(bell(unreachable.copy(reachable = null)))
    }

    // MARK: - At the touch

    @Test
    fun `a tick shows before the server has answered`() = test { screen ->
        held = CompletableDeferred()
        screen.toggleEpisode(102, currentlyWatched = false)
        runCurrent()

        assertEquals(setOf(101L, 102L), screen.ticked)
        assertEquals(2, screen.progress.value?.watchedEpisodes)
        assertEquals(103L, screen.progress.value?.nextEpisodeId)

        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L), screen.ticked)
        assertNull(screen.refused.value)
    }

    @Test
    fun `three ticks in a row all count, in order, and are read back once`() = test { screen ->
        held = CompletableDeferred()
        listOf(102L, 103L, 201L).forEach {
            screen.toggleEpisode(it, currentlyWatched = false)
            runCurrent()
        }
        assertEquals(setOf(101L, 102L, 103L, 201L), screen.ticked)

        held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            listOf("mark 102", "mark 103", "mark 201", "progress", "seasons"),
            calls,
        )
        assertEquals(setOf(101L, 102L, 103L, 201L), screen.ticked)
    }

    @Test
    fun `a tick taken back while it is on its way ends unticked`() = test { screen ->
        held = CompletableDeferred()
        screen.toggleEpisode(102, currentlyWatched = false)
        runCurrent()
        screen.toggleEpisode(102, currentlyWatched = true)
        runCurrent()
        assertEquals(setOf(101L), screen.ticked)

        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("mark 102", "unmark 102"), calls.take(2))
        assertEquals(setOf(101L), screen.ticked)
    }

    @Test
    fun `a list asked for before a tick does not take the tick away`() = test { screen ->
        listHeld = CompletableDeferred()
        screen.load()
        runCurrent()
        tickTwoAndSendOne(screen)
        assertEquals("mark 102", calls.last())

        // The old list lands with one mark made and one still on its way.
        listHeld?.complete(Unit)
        runCurrent()
        assertEquals(setOf(101L, 102L, 103L), screen.ticked)
        assertEquals(3, screen.progress.value?.watchedEpisodes)

        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L, 103L), screen.ticked)
    }

    /** 102 is made; 103 is at the server, which has not answered. */
    private fun TestScope.tickTwoAndSendOne(screen: TitleDetailViewModel) {
        val first = CompletableDeferred<Unit>()
        held = first
        screen.toggleEpisode(102, currentlyWatched = false)
        screen.toggleEpisode(103, currentlyWatched = false)
        runCurrent()
        held = CompletableDeferred()
        first.complete(Unit)
        runCurrent()
    }

    @Test
    fun `nothing is read again while a change is on its way`() = test { screen ->
        tickTwoAndSendOne(screen)
        assertEquals(listOf("mark 102"), calls)
        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("mark 102", "mark 103", "progress", "seasons"), calls)
    }

    @Test
    fun `a mark sent from the queue while a list was on its way stays`() = test { screen ->
        online = false
        screen.toggleEpisode(102, currentlyWatched = false)
        screen.toggleEpisode(103, currentlyWatched = false)
        advanceUntilIdle()

        online = true
        listHeld = CompletableDeferred()
        screen.load()
        runCurrent()
        // The queue goes out behind the list, and is held up half-way.
        held = CompletableDeferred()
        holds = { it == "mark 103" }
        launch { offline.sync() }
        runCurrent()
        assertEquals(setOf(101L, 102L), watched)

        listHeld?.complete(Unit)
        runCurrent()
        assertEquals(setOf(101L, 102L, 103L), screen.ticked)
        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L, 103L), screen.ticked)
    }

    @Test
    fun `the big button moves on with the tap, and a second tap does not log another`() = test { screen ->
        held = CompletableDeferred()
        screen.markNextEpisodeWatched()
        runCurrent()
        assertTrue(screen.marking.value)
        assertEquals("S01E03", screen.progress.value?.nextEpisodeCode)
        screen.markNextEpisodeWatched()

        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, calls.count { it.startsWith("mark") })
        assertFalse(screen.marking.value)
        assertEquals(102L, screen.loggedEpisode.value?.episodeId)
        assertEquals("S01E03", screen.loggedEpisode.value?.next?.code)
    }

    @Test
    fun `the sheet says when an episode was the last of its season, and stops when Next moves on`() = test { screen ->
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        assertNull(screen.loggedEpisode.value?.milestone)

        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        assertEquals(Milestone(Milestone.Kind.Season(1)), screen.loggedEpisode.value?.milestone)

        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        assertNull(screen.loggedEpisode.value?.milestone)
    }

    // MARK: - What the log sheet holds when it closes (#439)

    private suspend fun TestScope.closeWithANote(screen: TitleDetailViewModel) {
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        calls.clear()
        online = false
        screen.editReview { it.copy(rating = 8, note = " Loved it ") }
        screen.dismissLoggedEpisode()
        advanceUntilIdle()
    }

    @Test
    fun `a note on a sheet closed without a connection is sent later`() = test { screen ->
        closeWithANote(screen)
        assertEquals(1, offline.pending.value)
        assertNull(screen.refused.value)

        online = true
        offline.sync()
        assertEquals(listOf("review 102 8 Loved it"), calls.filter { it.startsWith("review") })
        assertEquals(0, offline.pending.value)
    }

    @Test
    fun `a note that failed on the open sheet is kept when it closes`() = test { screen ->
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        online = false
        screen.editReview { it.copy(note = "Loved it") }
        screen.saveReview()
        advanceUntilIdle()
        assertEquals(true, screen.loggedEpisode.value?.reviewFailed)

        screen.dismissLoggedEpisode()
        advanceUntilIdle()
        assertEquals(1, offline.pending.value)
    }

    @Test
    fun `a refused note says so, and Retry sends it again`() = test { screen ->
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        refuses = { it.startsWith("review") }
        screen.editReview { it.copy(note = "Loved it") }
        screen.dismissLoggedEpisode()
        advanceUntilIdle()
        val refused = checkNotNull(screen.refused.value)
        assertEquals("S01E02", refused.episode)

        refuses = { false }
        calls.clear()
        refused.retry()
        advanceUntilIdle()
        assertEquals(listOf("review 102 null Loved it"), calls)
    }

    @Test
    fun `a note on a viewing that is gone is nothing to report`() = test { screen ->
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        refusal = 404
        refuses = { it.startsWith("review") }
        screen.editReview { it.copy(note = "Loved it") }
        screen.dismissLoggedEpisode()
        advanceUntilIdle()
        assertNull(screen.refused.value)
        assertEquals(0, offline.pending.value)
    }

    @Test
    fun `a note does not go with the screen`() = test { screen ->
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        calls.clear()
        // The sheet's own request is held; the screen goes before it is done.
        held = CompletableDeferred()
        screen.editReview { it.copy(rating = 8) }
        screen.saveReview()
        runCurrent()
        screen.editReview { it.copy(note = "Loved it") }
        screen.dismissLoggedEpisode()
        runCurrent()
        ViewModelStore().apply { put("screen", screen) }.clear()
        held?.complete(Unit)
        advanceUntilIdle()
        assertTrue("review 102 8 Loved it" in calls)
    }

    @Test
    fun `a status shows with the tap`() = test { screen ->
        held = CompletableDeferred()
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.ON_HOLD)
        runCurrent()
        assertEquals(LibraryEntry.Status.ON_HOLD, screen.entry?.status)
        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(LibraryEntry.Status.ON_HOLD, screen.entry?.status)
    }

    // MARK: - A film rated high (#430)

    private fun film(body: suspend TestScope.(TitleDetailViewModel) -> Unit) {
        type = TitleResponse.TitleType.MOVIE
        test(body)
    }

    @Test
    fun `a film rated high is a happy moment, once`() = film { screen ->
        screen.setRating(TitlePageTest.ITEM, 8)
        advanceUntilIdle()
        val moment = screen.filmRatedHigh.value
        assertNotNull(moment)
        screen.filmRatedHighSeen(moment!!)
        assertNull(screen.filmRatedHigh.value)
    }

    @Test
    fun `a high rating corrected before it was answered is not`() = film { screen ->
        held = CompletableDeferred()
        screen.setRating(TitlePageTest.ITEM, 8)
        runCurrent()
        screen.setRating(TitlePageTest.ITEM, 4)
        held?.complete(Unit)
        advanceUntilIdle()
        assertNull(screen.filmRatedHigh.value)
    }

    @Test
    fun `nor one that waits for a connection`() = film { screen ->
        online = false
        screen.setRating(TitlePageTest.ITEM, 10)
        advanceUntilIdle()
        assertNull(screen.filmRatedHigh.value)
    }

    @Test
    fun `nor a series, which has moments of its own`() = test { screen ->
        screen.setRating(TitlePageTest.ITEM, 10)
        advanceUntilIdle()
        assertNull(screen.filmRatedHigh.value)
    }

    // MARK: - Without a connection

    @Test
    fun `changes made offline show, and the screen stays`() = test { screen ->
        online = false
        screen.toggleEpisode(102, currentlyWatched = false)
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.ON_HOLD)
        advanceUntilIdle()

        assertEquals(setOf(101L, 102L), screen.ticked)
        assertEquals(LibraryEntry.Status.ON_HOLD, screen.entry?.status)
        assertEquals(2, offline.pending.value)
        assertNull(screen.refused.value)

        // A reload that fails changes nothing either.
        screen.load()
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L), screen.ticked)
        assertNotNull(screen.progress.value)
    }

    @Test
    fun `a title added offline says so, and has its entry once it was sent`() {
        status = null
        test { screen ->
            online = false
            screen.addToLibrary((screen.title.value as UiState.Content).value)
            advanceUntilIdle()
            assertEquals(TitleDetailViewModel.Adding.WAITING, screen.adding.value)
            assertNull(screen.entry)

            online = true
            offline.sync()
            advanceUntilIdle()
            assertEquals(TitleDetailViewModel.Adding.NO, screen.adding.value)
            assertEquals(LibraryEntry.Status.WATCHLIST, screen.entry?.status)
        }
    }

    @Test
    fun `a screen opened while a mark waits shows the mark`() = test { screen ->
        online = false
        screen.toggleEpisode(102, currentlyWatched = false)
        advanceUntilIdle()

        // Back online, and read before the queue has been sent.
        online = true
        screen.load()
        advanceUntilIdle()
        assertEquals(setOf(101L), watched)
        assertEquals(setOf(101L, 102L), screen.ticked)
        assertEquals(2, screen.progress.value?.watchedEpisodes)
    }

    @Test
    fun `a change the server would not take after all is taken off the screen`() = test { screen ->
        online = false
        screen.toggleEpisode(102, currentlyWatched = false)
        advanceUntilIdle()

        online = true
        refusal = 422
        refuses = { it.startsWith("mark") }
        offline.sync()
        advanceUntilIdle()
        assertEquals(1, offline.lost.value)
        assertEquals(setOf(101L), screen.ticked)
    }

    // MARK: - Many at once, and back (#415)

    @Test
    fun `Watched on a series can be undone, episodes and status`() = test { screen ->
        watched += 103L
        screen.load()
        advanceUntilIdle()
        assertEquals(3, screen.episodesLeft())

        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L, 103L, 201L, 202L), watched)
        val marked = checkNotNull(screen.marked.value)
        assertEquals(listOf(102L, 201L, 202L), marked.ids)
        calls.clear()

        screen.undo(marked)
        // On screen with the tap, all of it.
        assertEquals(setOf(101L, 103L), screen.ticked)
        assertEquals(LibraryEntry.Status.WATCHING, screen.entry?.status)
        assertNull(screen.marked.value)
        advanceUntilIdle()
        assertEquals(setOf(101L, 103L), watched)
        assertEquals(LibraryEntry.Status.WATCHING, status)
        assertEquals(listOf("unmark 202", "unmark 201", "unmark 102", "status WATCHING"), calls.take(4))
        assertEquals(setOf(101L, 103L), screen.ticked)
    }

    @Test
    fun `the undo leaves a status chosen since`() = test { screen ->
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
        advanceUntilIdle()
        val marked = checkNotNull(screen.marked.value)
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.ON_HOLD)
        advanceUntilIdle()

        screen.undo(marked)
        advanceUntilIdle()
        assertEquals(setOf(101L), watched)
        assertEquals(LibraryEntry.Status.ON_HOLD, status)
    }

    @Test
    fun `undoing Watched on a series that was Watched does not tick it all again`() {
        status = LibraryEntry.Status.COMPLETED
        watched += setOf(102L, 103L, 201L)
        test { screen ->
            screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
            advanceUntilIdle()
            screen.undo(checkNotNull(screen.marked.value))
            advanceUntilIdle()
            assertEquals(setOf(101L, 102L, 103L, 201L), watched)
        }
    }

    @Test
    fun `a status that ticks nothing, or was refused, offers no undo`() = test { screen ->
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()
        assertNull(screen.marked.value)

        refuses = { it.startsWith("status") }
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
        advanceUntilIdle()
        assertNull(screen.marked.value)

        // Made after all with Retry, it does.
        refuses = { false }
        checkNotNull(screen.refused.value).retry()
        advanceUntilIdle()
        assertEquals(listOf(102L, 103L, 201L, 202L), screen.marked.value?.ids)
    }

    @Test
    fun `the first mark says that it put the series in the library, once`() {
        status = null
        watched.clear()
        test { screen ->
            val told = mutableListOf<TitleDetailViewModel.Added>()
            backgroundScope.launch { screen.added.collect { if (it != null) told += it } }
            // The second is made while the first is on its way.
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            held = first
            screen.toggleEpisode(101, currentlyWatched = false)
            runCurrent()
            held = second
            screen.toggleEpisode(102, currentlyWatched = false)
            runCurrent()
            first.complete(Unit)
            runCurrent()
            assertEquals(1, told.size)
            second.complete(Unit)
            runCurrent()
            assertEquals(1, told.size)
            advanceUntilIdle()
            assertEquals(LibraryEntry.Status.WATCHING, screen.entry?.status)
            val added = checkNotNull(screen.added.value)
            assertEquals("Severance", added.title)
            screen.addedShown(added)

            screen.toggleEpisode(103, currentlyWatched = false)
            advanceUntilIdle()
            assertNull(screen.added.value)
        }
    }

    @Test
    fun `so do the big button, a season and all up to here`() {
        status = null
        watched.clear()
        test { screen ->
            screen.markNextEpisodeWatched()
            advanceUntilIdle()
            assertNotNull(screen.added.value)
        }
        status = null
        watched.clear()
        test { screen ->
            screen.markSeason(1)
            advanceUntilIdle()
            assertEquals(true, screen.marked.value?.added)
            assertNull(screen.added.value)
        }
        status = null
        watched.clear()
        test { screen ->
            screen.markSeason(2)
            advanceUntilIdle()
            assertNotNull(screen.catchUpOffer.value)
            assertNotNull(screen.added.value)
        }
        status = null
        watched.clear()
        test { screen ->
            screen.markUpTo(102)
            advanceUntilIdle()
            assertEquals(true, screen.marked.value?.added)
        }
    }

    @Test
    fun `a mark that waits, is refused or takes a tick back says nothing of the library`() {
        status = null
        test { screen ->
            screen.toggleEpisode(101, currentlyWatched = true)
            advanceUntilIdle()
            assertNull(screen.added.value)

            refuses = { it.startsWith("mark") }
            screen.toggleEpisode(102, currentlyWatched = false)
            advanceUntilIdle()
            assertNull(screen.added.value)

            refuses = { false }
            online = false
            screen.toggleEpisode(102, currentlyWatched = false)
            advanceUntilIdle()
            assertNull(screen.added.value)
        }
    }

    @Test
    fun `a season marked offers its undo, or what comes before it`() = test { screen ->
        screen.markSeason(1)
        advanceUntilIdle()
        assertEquals(listOf(102L, 103L), screen.marked.value?.ids)
        assertNull(screen.catchUpOffer.value)

        screen.undo(checkNotNull(screen.marked.value))
        advanceUntilIdle()
        assertEquals(setOf(101L), watched)

        // One question at a time, and the gap is the one worth asking about.
        screen.markSeason(2)
        advanceUntilIdle()
        assertNull(screen.marked.value)
        assertEquals(2, screen.catchUpOffer.value?.earlier)
    }

    @Test
    fun `a season marked unwatched goes at once and stays gone`() = test { screen ->
        screen.markSeason(1)
        advanceUntilIdle()
        held = CompletableDeferred()
        screen.unmarkSeason(1)
        runCurrent()
        assertEquals(emptySet<Long>(), screen.ticked)
        assertEquals(101L, screen.progress.value?.nextEpisodeId)
        assertNull(screen.marked.value)

        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptySet<Long>(), watched)
        assertEquals(emptySet<Long>(), screen.ticked)
    }

    @Test
    fun `a season unwatched only in part says so, and Retry does the rest`() = test { screen ->
        screen.markSeason(1)
        advanceUntilIdle()
        calls.clear()
        refuses = { it == "unmark 102" }
        refusal = 422
        screen.unmarkSeason(1)
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L), screen.ticked)
        assertFalse("unmark 101" in calls)

        refuses = { false }
        calls.clear()
        checkNotNull(screen.refused.value).retry()
        advanceUntilIdle()
        assertEquals(listOf("unmark 102", "unmark 101"), calls.take(2))
        assertEquals(emptySet<Long>(), screen.ticked)
    }

    /** Watched by mistake and taken back, with the server busy on the first of it. */
    private fun whileTakenBack(then: (TitleDetailViewModel) -> Unit) = test { screen ->
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
        advanceUntilIdle()
        calls.clear()
        held = CompletableDeferred()
        screen.undo(checkNotNull(screen.marked.value))
        runCurrent()
        then(screen)
        runCurrent()
        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(
            listOf("unmark 202", "unmark 201", "unmark 103", "unmark 102", "status WATCHING"),
            calls.take(5),
        )
    }

    @Test
    fun `an episode ticked while the undo is on its way stays ticked`() {
        whileTakenBack { it.toggleEpisode(102, currentlyWatched = false) }
        assertEquals(setOf(101L, 102L), watched)
    }

    @Test
    fun `so does the one from the big button`() {
        whileTakenBack { it.markNextEpisodeWatched() }
        assertEquals(setOf(101L, 102L), watched)
    }

    @Test
    fun `a status chosen while the undo is on its way holds`() {
        whileTakenBack { it.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.ON_HOLD) }
        assertEquals(setOf(101L), watched)
        assertEquals(LibraryEntry.Status.ON_HOLD, status)
    }

    @Test
    fun `an undo does not go over a status that is still on its way`() = test { screen ->
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
        advanceUntilIdle()
        held = CompletableDeferred()
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.DROPPED)
        runCurrent()
        screen.undo(checkNotNull(screen.marked.value))
        runCurrent()
        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(LibraryEntry.Status.DROPPED, status)
        assertEquals(setOf(101L), watched)
    }

    @Test
    fun `an undo does not go over a status chosen on another screen`() = test { screen ->
        screen.markSeason(1)
        advanceUntilIdle()
        offline.updateLibraryItem(TitlePageTest.ITEM, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.DROPPED))
        screen.undo(checkNotNull(screen.marked.value))
        advanceUntilIdle()
        assertEquals(LibraryEntry.Status.DROPPED, status)
        assertEquals(setOf(101L), watched)
    }

    @Test
    fun `an undo does not put On hold back for a series taken up again before`() {
        status = LibraryEntry.Status.ON_HOLD
        test { screen ->
            held = CompletableDeferred()
            screen.toggleEpisode(102, currentlyWatched = false)
            runCurrent()
            // Before anything was read again.
            screen.markSeason(1)
            runCurrent()
            held?.complete(Unit)
            advanceUntilIdle()
            screen.undo(checkNotNull(screen.marked.value))
            advanceUntilIdle()
            assertEquals(setOf(101L, 102L), watched)
            assertEquals(LibraryEntry.Status.WATCHING, status)
        }
    }

    @Test
    fun `an undo does not put On hold back once a later episode was ticked`() {
        status = LibraryEntry.Status.ON_HOLD
        test { screen ->
            screen.markSeason(1)
            advanceUntilIdle()
            val marked = checkNotNull(screen.marked.value)
            screen.toggleEpisode(201, currentlyWatched = false)
            advanceUntilIdle()
            screen.undo(marked)
            advanceUntilIdle()
            assertEquals(LibraryEntry.Status.WATCHING, status)
        }
    }

    @Test
    fun `an undo does not go over a status chosen in Search`() = test { screen ->
        screen.markSeason(1)
        advanceUntilIdle()
        val marked = checkNotNull(screen.marked.value)
        offline.statusChosen(TitlePageTest.ITEM)
        status = LibraryEntry.Status.DROPPED
        screen.undo(marked)
        advanceUntilIdle()
        assertEquals(LibraryEntry.Status.DROPPED, status)
    }

    @Test
    fun `the offer to mark what came before takes the place of an undo`() = test { screen ->
        screen.markUpTo(102)
        advanceUntilIdle()
        assertNotNull(screen.marked.value)
        screen.toggleEpisode(201, currentlyWatched = false)
        advanceUntilIdle()
        assertNotNull(screen.catchUpOffer.value)
        assertNull(screen.marked.value)
    }

    @Test
    fun `an undo puts On hold back after a season and after all up to here`() {
        status = LibraryEntry.Status.ON_HOLD
        test { screen ->
            screen.markSeason(1)
            advanceUntilIdle()
            assertEquals(LibraryEntry.Status.WATCHING, status)
            screen.undo(checkNotNull(screen.marked.value))
            advanceUntilIdle()
            assertEquals(LibraryEntry.Status.ON_HOLD, status)
            assertEquals(LibraryEntry.Status.ON_HOLD, screen.entry?.status)

            screen.markUpTo(201)
            advanceUntilIdle()
            assertEquals(listOf(102L, 103L, 201L), screen.marked.value?.ids)
            screen.undo(checkNotNull(screen.marked.value))
            advanceUntilIdle()
            assertEquals(setOf(101L), watched)
            assertEquals(LibraryEntry.Status.ON_HOLD, status)
        }
    }

    @Test
    fun `Retry of an undo does not go over a status chosen since`() = test { screen ->
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
        advanceUntilIdle()
        refusal = 422
        refuses = { it == "status WATCHING" }
        screen.undo(checkNotNull(screen.marked.value))
        advanceUntilIdle()
        val refused = checkNotNull(screen.refused.value)
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()

        refuses = { false }
        refused.retry()
        advanceUntilIdle()
        assertEquals(LibraryEntry.Status.DROPPED, status)
        assertEquals(setOf(101L), watched)
    }

    @Test
    fun `an undo tells the screens behind, and the server is asked again`() = test { screen ->
        screen.markSeason(1)
        advanceUntilIdle()
        val told = events.watches.value
        calls.clear()
        screen.undo(checkNotNull(screen.marked.value))
        advanceUntilIdle()
        assertTrue(events.watches.value > told)
        assertTrue("seasons" in calls)
        assertTrue("title" in calls)
    }

    @Test
    fun `how many episodes are left is not guessed before they are read`() {
        refuses = { it == "seasons" || it == "progress" }
        test { screen -> assertNull(screen.episodesLeft()) }
        // The count alone is enough to ask with a number.
        refuses = { it == "seasons" }
        test { screen -> assertEquals(4, screen.episodesLeft()) }
    }

    @Test
    fun `Watched takes the place of the offer to mark what came before`() = test { screen ->
        screen.toggleEpisode(201, currentlyWatched = false)
        advanceUntilIdle()
        assertNotNull(screen.catchUpOffer.value)
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.COMPLETED)
        advanceUntilIdle()
        assertNull(screen.catchUpOffer.value)
        assertNotNull(screen.marked.value)
    }

    @Test
    fun `an undo made offline shows, and is sent later`() = test { screen ->
        screen.markSeason(1)
        advanceUntilIdle()
        online = false
        screen.undo(checkNotNull(screen.marked.value))
        advanceUntilIdle()
        assertEquals(setOf(101L), screen.ticked)
        assertNull(screen.refused.value)

        online = true
        offline.sync()
        advanceUntilIdle()
        assertEquals(setOf(101L), watched)
        assertEquals(setOf(101L), screen.ticked)
    }

    // MARK: - Refused

    @Test
    fun `a refused tick goes back and says so, and Retry makes it again`() = test { screen ->
        refuses = { it.startsWith("mark") }
        screen.toggleEpisode(102, currentlyWatched = false)
        advanceUntilIdle()

        assertEquals(setOf(101L), screen.ticked)
        assertEquals(102L, screen.progress.value?.nextEpisodeId)
        // Read again: a server that failed may have taken it all the same.
        assertTrue("seasons" in calls)
        val refused = checkNotNull(screen.refused.value)
        assertEquals("S01E02", refused.episode)
        screen.refusalShown(refused)
        assertNull(screen.refused.value)

        refuses = { false }
        refused.retry()
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L), screen.ticked)
    }

    @Test
    fun `a refused tick takes back only itself`() = test { screen ->
        refuses = { it == "mark 103" }
        screen.toggleEpisode(102, currentlyWatched = false)
        screen.toggleEpisode(103, currentlyWatched = false)
        screen.toggleEpisode(201, currentlyWatched = false)
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L, 201L), screen.ticked)
        assertEquals("S01E03", screen.refused.value?.episode)
    }

    @Test
    fun `a refused tick leaves those still on their way`() = test { screen ->
        val first = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        refuses = { it == "mark 103" }
        held = first
        listOf(102L, 103L, 201L).forEach { screen.toggleEpisode(it, currentlyWatched = false) }
        runCurrent()
        // Held again for the last: 103 is refused while 201 is on its way.
        holds = { it == "mark 201" }
        held = last
        first.complete(Unit)
        runCurrent()
        assertEquals(listOf("mark 102", "mark 103"), calls)
        assertEquals(setOf(101L, 102L, 201L), screen.ticked)
        assertEquals("S01E03", screen.refused.value?.episode)

        last.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L, 201L), screen.ticked)
    }

    @Test
    fun `several refusals are told as one, and Retry makes them all again`() = test { screen ->
        refuses = { it.startsWith("mark") }
        listOf(102L, 103L).forEach { screen.toggleEpisode(it, currentlyWatched = false) }
        advanceUntilIdle()
        val refused = checkNotNull(screen.refused.value)
        assertNull(refused.episode)

        refuses = { false }
        screen.refusalShown(refused)
        refused.retry()
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L, 103L), screen.ticked)
    }

    @Test
    fun `one Retry for several goes in the order they were made`() = test { screen ->
        refuses = { it.startsWith("status") }
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.ON_HOLD)
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()
        val refused = checkNotNull(screen.refused.value)

        refuses = { false }
        refused.retry()
        advanceUntilIdle()
        assertEquals(LibraryEntry.Status.DROPPED, status)
    }

    @Test
    fun `Retry does not go over what was chosen instead`() = test { screen ->
        refuses = { it.startsWith("status") }
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()
        val refused = checkNotNull(screen.refused.value)

        refuses = { false }
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.ON_HOLD)
        advanceUntilIdle()
        refused.retry()
        advanceUntilIdle()
        assertEquals(LibraryEntry.Status.ON_HOLD, status)
    }

    @Test
    fun `Retry marks nothing the server has taken after all`() = test { screen ->
        refuses = { it.startsWith("mark") }
        takesItAnyway = true
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        val button = checkNotNull(screen.refused.value)
        assertEquals("S01E02", button.episode)
        assertEquals(103L, screen.progress.value?.nextEpisodeId)
        screen.refusalShown(button)
        screen.toggleEpisode(201, currentlyWatched = false)
        advanceUntilIdle()
        val row = checkNotNull(screen.refused.value)

        refuses = { false }
        calls.clear()
        button.retry()
        row.retry()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), calls)
        assertEquals(setOf(101L, 102L, 201L), watched)
    }

    @Test
    fun `Retry of the big button marks the episode it named`() = test { screen ->
        refuses = { it.startsWith("mark") }
        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        val refused = checkNotNull(screen.refused.value)

        // The user goes on with the one after it meanwhile.
        refuses = { false }
        screen.toggleEpisode(103, currentlyWatched = false)
        advanceUntilIdle()
        assertEquals(201L, screen.progress.value?.nextEpisodeId)
        refused.retry()
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L, 103L), watched)
    }

    @Test
    fun `the big button, a status and a removal say so too`() = test { screen ->
        refuses = { it.startsWith("mark") || it.startsWith("status") || it == "remove" }

        screen.markNextEpisodeWatched()
        advanceUntilIdle()
        assertNotNull(screen.refused.value)
        assertNull(screen.loggedEpisode.value)
        assertFalse(screen.marking.value)
        screen.refusalShown(screen.refused.value!!)

        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()
        assertNotNull(screen.refused.value)
        assertEquals(LibraryEntry.Status.WATCHING, screen.entry?.status)
        screen.refusalShown(screen.refused.value!!)

        screen.removeFromLibrary(TitlePageTest.ITEM)
        advanceUntilIdle()
        assertNotNull(screen.refused.value)
        assertEquals(LibraryEntry.Status.WATCHING, screen.entry?.status)
    }

    // MARK: - Reading again

    @Test
    fun `a reload that fails half-way leaves the screen whole`() = test { screen ->
        refuses = { it == "seasons" }
        screen.load()
        advanceUntilIdle()
        assertTrue(screen.title.value is UiState.Content)
        assertEquals(setOf(101L), screen.ticked)
        assertNotNull(screen.progress.value)
    }

    @Test
    fun `a reload the server answers with an error is no error page`() = test { screen ->
        refuses = { it == "title" }
        screen.load()
        advanceUntilIdle()
        assertTrue(screen.title.value is UiState.Content)
    }

    @Test
    fun `what could not be read is read when the connection is back`() {
        status = null
        test { screen ->
            refuses = { it == "title" }
            screen.addToLibrary((screen.title.value as UiState.Content).value)
            advanceUntilIdle()
            assertEquals(TitleDetailViewModel.Adding.SENDING, screen.adding.value)

            refuses = { false }
            screen.makeUpForReads()
            advanceUntilIdle()
            assertEquals(LibraryEntry.Status.WATCHLIST, screen.entry?.status)

            // And nothing more once it has been read.
            calls.clear()
            screen.makeUpForReads()
            advanceUntilIdle()
            assertEquals(emptyList<String>(), calls)
        }
    }

    @Test
    fun `a first read that failed half-way is made up for`() = test {
        refuses = { it == "seasons" }
        val screen = open()
        advanceUntilIdle()
        assertNull(screen.seasons.value)

        refuses = { false }
        screen.makeUpForReads()
        advanceUntilIdle()
        assertEquals(setOf(101L), screen.ticked)
    }

    @Test
    fun `a read that began before the connection was back is made up for`() = test { screen ->
        refuses = { it == "seasons" }
        titleHeld = CompletableDeferred()
        screen.load()
        runCurrent()
        // Back, with the old read still under way.
        screen.makeUpForReads()
        watched += 102L
        launch { titleHeld?.complete(Unit) }
        refuses = { call -> (call == "seasons").also { if (it) refuses = { false } } }
        advanceUntilIdle()
        assertEquals(setOf(101L, 102L), screen.ticked)
    }

    @Test
    fun `a title opened while the queue adds it gets its entry`() {
        status = null
        test { before ->
            online = false
            before.addToLibrary((before.title.value as UiState.Content).value)
            advanceUntilIdle()

            // The answer is made before the add arrives and lands after it.
            online = true
            titleHeld = CompletableDeferred()
            val screen = open()
            runCurrent()
            launch { offline.sync() }
            runCurrent()
            assertEquals(LibraryEntry.Status.WATCHLIST, status)
            titleHeld?.complete(Unit)
            advanceUntilIdle()
            assertEquals(TitleDetailViewModel.Adding.NO, screen.adding.value)
            assertEquals(LibraryEntry.Status.WATCHLIST, screen.entry?.status)
        }
    }

    @Test
    fun `a change to another title that stays in the queue does not hold this one up`() = test { screen ->
        online = false
        screen.setStatus(TitlePageTest.ITEM, UpdateWatchlistItem.Status.ON_HOLD)
        advanceUntilIdle()
        offline.markEpisodeWatched(999, titleId = 1, source = UsageEvent.EpisodeSource.UP_NEXT)
        advanceUntilIdle()

        online = true
        refuses = { it == "mark 999" }
        offline.sync()
        advanceUntilIdle()
        assertEquals(1, offline.pending.value)
        assertTrue("title" in calls)
    }

    @Test
    fun `the screens behind are told once about a run of ticks`() = test { screen ->
        val before = events.watches.value
        held = CompletableDeferred()
        listOf(102L, 103L, 201L).forEach { screen.toggleEpisode(it, currentlyWatched = false) }
        runCurrent()
        held?.complete(Unit)
        advanceUntilIdle()
        assertEquals(before + 1, events.watches.value)
    }

    @Test
    fun `they are told of the ticks before one that was refused, and not of that one`() = test { screen ->
        val before = events.watches.value
        refuses = { it == "mark 103" }
        listOf(102L, 103L).forEach { screen.toggleEpisode(it, currentlyWatched = false) }
        advanceUntilIdle()
        assertEquals(before + 1, events.watches.value)

        screen.toggleEpisode(103, currentlyWatched = false)
        advanceUntilIdle()
        assertEquals(before + 1, events.watches.value)
    }

    private companion object {
        val AIRED = listOf(101L, 102L, 103L, 201L, 202L)
        val NOW: OffsetDateTime = OffsetDateTime.parse("2026-01-01T12:00:00Z")
    }
}

/** An API nothing in a test is meant to call. */
private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { _, method, _ -> throw IOException("${method.name} is not asked here") } as T

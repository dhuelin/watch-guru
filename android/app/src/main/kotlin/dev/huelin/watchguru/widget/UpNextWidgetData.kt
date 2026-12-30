package dev.huelin.watchguru.widget

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.AppearanceStore
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.TokenStore

/**
 * The app's own singletons, reached from a widget.
 *
 * A Glance widget runs inside this same application, so it can use the very
 * repository the screens use -- which is why nothing here fetches or caches
 * anything of its own. Hilt cannot inject a `GlanceAppWidget` (it is not an
 * Android component with a lifecycle Hilt hooks), so the graph is entered by
 * hand through this door rather than with `@AndroidEntryPoint`.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetDependencies {
    fun offline(): OfflineRepository
    fun tokens(): TokenStore
    fun appearance(): AppearanceStore
    fun widgets(): HomeScreenWidgets
}

fun Context.widgetDependencies(): WidgetDependencies =
    EntryPointAccessors.fromApplication(applicationContext, WidgetDependencies::class.java)

/**
 * Reads what the Up Next widget shows. All of it, although only the first
 * rows are drawn: the answer is also the copy the app opens on without a
 * connection, and a row can only be told from one that was watched elsewhere
 * by a list that goes past the last one drawn.
 *
 * Signed-in is decided by the presence of a session rather than by a 401 from
 * the server: asking first costs a request that is certain to fail, and on a
 * home screen that request happens every time the widget refreshes.
 *
 * A failure of any kind shows the last list there is (#417). Nothing on the
 * home screen can be retried by hand, and the next refresh may be hours away.
 */
internal suspend fun readUpNext(
    offline: OfflineRepository,
    tokens: TokenStore,
): WidgetReading<UpNextWidgetState> {
    if (tokens.tokens() == null) return WidgetReading(UpNextWidgetState.SignedOut, fresh = true)
    val result = offline.upNextNow(limit = WidgetTicks.UP_NEXT_READ)
    if (result is ApiResult.Success) return WidgetReading(result.value.toState(), fresh = true)
    // The renewal may have been refused just now, which ends the session. Any
    // other refusal leaves them signed in, and telling them to sign in would
    // send them somewhere that will not help.
    if (tokens.tokens() == null) return WidgetReading(UpNextWidgetState.SignedOut, fresh = true)
    return WidgetReading(
        lastUpNext(offline, tokens)
            ?: UpNextWidgetState.Unavailable(offline = result is ApiResult.Failure.Offline),
        fresh = false,
    )
}

/** The last list there is on the phone, or null. */
internal fun lastUpNext(offline: OfflineRepository, tokens: TokenStore): UpNextWidgetState? =
    if (tokens.tokens() == null) UpNextWidgetState.SignedOut else offline.keptUpNext()?.toState()

private fun List<UpNextResponse>.toState(): UpNextWidgetState =
    if (isEmpty()) UpNextWidgetState.Empty else UpNextWidgetState.Ready(map { it.toEntry() })

private fun UpNextResponse.toEntry() = UpNextWidgetEntry(
    titleId = titleId,
    episodeId = nextEpisodeId,
    title = primaryTitle,
    episodeCode = nextEpisodeCode,
    episodeName = nextEpisodeName,
    watchedEpisodes = watchedEpisodes,
    airedEpisodes = airedEpisodes,
    posterUrl = posterUrl,
    stillUrl = nextEpisodeStillUrl ?: posterUrl,
)

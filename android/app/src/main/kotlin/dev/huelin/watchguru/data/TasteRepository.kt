package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.TasteControllerApi
import dev.huelin.watchguru.api.models.TasteCard
import dev.huelin.watchguru.api.models.TasteGenreShare
import dev.huelin.watchguru.api.models.TastePreferences
import dev.huelin.watchguru.api.models.TasteProfileResponse
import dev.huelin.watchguru.api.models.TasteSwipe
import dev.huelin.watchguru.api.models.TasteSwipeResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import retrofit2.Response

/**
 * The swipe-based taste setup (#120).
 *
 * The server builds the deck and keeps every verdict, so both apps show the
 * same cards and a reinstall carries on where the person left off.
 */
class TasteRepository(
    private val api: TasteControllerApi,
    private val io: CoroutineDispatcher,
    /** Told about swipes and onboarding, for analytics (docs/ANALYTICS.md). */
    private val usage: UsageReporter = UsageReporter.NONE,
) {

    /** Without the genres this build has no name for (#438); saving the picks could not send them either. */
    suspend fun profile(): ApiResult<TasteProfileResponse> = call { api.getTasteProfile() }.map { profile ->
        profile.copy(
            genres = profile.genres.filter { it != TasteProfileResponse.Genres.unknown_default_open_api },
            topGenres = profile.topGenres.filter { it.genre != TasteGenreShare.Genre.unknown_default_open_api },
        )
    }.also { result ->
        if (result is ApiResult.Success) {
            usage.setProperty(UsageEvent.UserProperty.ONBOARDED, if (result.value.onboardedAt == null) "no" else "yes")
        }
    }

    /** Without titles of a kind this build cannot open or swipe (#438). */
    suspend fun deck(count: Int = 10): ApiResult<List<TasteCard>> = call { api.getTasteDeck(count) }.map { deck ->
        deck.cards.filter { it.titleType != TasteCard.TitleType.unknown_default_open_api }
    }

    suspend fun swipe(swipe: TasteSwipe): ApiResult<TasteSwipeResponse> = call { api.recordTasteSwipe(swipe) }.also {
        // "Still watching?" sends the same swipe again with a flag: one swipe.
        if (it is ApiResult.Success && swipe.stillWatching == null) usage.log(UsageEvent.tasteSwipe(swipe.verdict.value))
    }

    suspend fun undo(titleType: TasteCard.TitleType, providerId: Long): ApiResult<Unit> =
        call { api.undoTasteSwipe(titleType.value, providerId) }

    suspend fun savePreferences(preferences: TastePreferences): ApiResult<Unit> =
        call { api.updateTastePreferences(preferences) }

    /** Finished or skipped: not offered after sign-in again. */
    suspend fun finish(): ApiResult<Unit> = call { api.finishTasteSetup() }

    private suspend fun <T> call(block: suspend () -> Response<T>): ApiResult<T> =
        withContext(io) { apiCall(block) }
}

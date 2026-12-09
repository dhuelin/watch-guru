package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.TasteControllerApi
import dev.huelin.watchguru.api.models.TasteCard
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
) {

    suspend fun profile(): ApiResult<TasteProfileResponse> = call { api.getTasteProfile() }

    suspend fun deck(count: Int = 10): ApiResult<List<TasteCard>> = when (val result = call { api.getTasteDeck(count) }) {
        is ApiResult.Success -> ApiResult.Success(result.value.cards)
        is ApiResult.Failure -> result
    }

    suspend fun swipe(swipe: TasteSwipe): ApiResult<TasteSwipeResponse> = call { api.recordTasteSwipe(swipe) }

    suspend fun undo(titleType: TasteCard.TitleType, providerId: Long): ApiResult<Unit> =
        call { api.undoTasteSwipe(titleType.value, providerId) }

    suspend fun savePreferences(preferences: TastePreferences): ApiResult<Unit> =
        call { api.updateTastePreferences(preferences) }

    /** Finished or skipped: not offered after sign-in again. */
    suspend fun finish(): ApiResult<Unit> = call { api.finishTasteSetup() }

    private suspend fun <T> call(block: suspend () -> Response<T>): ApiResult<T> =
        withContext(io) { apiCall(block) }
}

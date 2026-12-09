package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.FavouritesControllerApi
import dev.huelin.watchguru.api.models.FavouriteTitleResponse
import dev.huelin.watchguru.api.models.SetFavourites
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import retrofit2.Response

/**
 * The profile's favourite four: up to four titles, in the order the user
 * chose. Saving replaces the whole list, so the order on screen is the order
 * kept.
 */
class FavouritesRepository(
    private val api: FavouritesControllerApi,
    private val io: CoroutineDispatcher,
) {

    suspend fun favourites(): ApiResult<List<FavouriteTitleResponse>> = call { api.getFavourites() }

    suspend fun save(titleIds: List<Long>): ApiResult<List<FavouriteTitleResponse>> =
        call { api.setFavourites(SetFavourites(titleIds)) }

    private suspend fun <T> call(block: suspend () -> Response<T>): ApiResult<T> =
        withContext(io) { apiCall(block) }
}

package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.CastControllerApi
import dev.huelin.watchguru.api.models.CastMemberResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** A title's main cast, for the cast row on the title screen. */
class CastRepository(
    private val api: CastControllerApi,
    private val io: CoroutineDispatcher,
) {
    suspend fun cast(titleId: Long): ApiResult<List<CastMemberResponse>> =
        withContext(io) { apiCall { api.getCast(titleId) } }
}

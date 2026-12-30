package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.CompleteTrakt
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.SetWatchlistSync
import dev.huelin.watchguru.api.models.SyncResultResponse
import dev.huelin.watchguru.api.models.TraktAuthorizationResponse
import dev.huelin.watchguru.api.models.TraktStatusResponse

interface TraktControllerApi {
    /**
     * POST api/v1/me/streaming-accounts/trakt/authorize
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [TraktAuthorizationResponse]
     */
    @POST("api/v1/me/streaming-accounts/trakt/authorize")
    suspend fun authorizeTrakt(): Response<TraktAuthorizationResponse>

    /**
     * POST api/v1/me/streaming-accounts/trakt/complete
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param completeTrakt 
     * @return [TraktStatusResponse]
     */
    @POST("api/v1/me/streaming-accounts/trakt/complete")
    suspend fun completeTrakt(@Body completeTrakt: CompleteTrakt): Response<TraktStatusResponse>

    /**
     * DELETE api/v1/me/streaming-accounts/trakt
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [Unit]
     */
    @DELETE("api/v1/me/streaming-accounts/trakt")
    suspend fun disconnectTrakt(): Response<Unit>

    /**
     * GET api/v1/me/streaming-accounts/trakt
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [TraktStatusResponse]
     */
    @GET("api/v1/me/streaming-accounts/trakt")
    suspend fun getTraktStatus(): Response<TraktStatusResponse>

    /**
     * PUT api/v1/me/streaming-accounts/trakt/watchlist-sync
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param setWatchlistSync 
     * @return [TraktStatusResponse]
     */
    @PUT("api/v1/me/streaming-accounts/trakt/watchlist-sync")
    suspend fun setTraktWatchlistSync(@Body setWatchlistSync: SetWatchlistSync): Response<TraktStatusResponse>

    /**
     * POST api/v1/me/streaming-accounts/trakt/sync
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [SyncResultResponse]
     */
    @POST("api/v1/me/streaming-accounts/trakt/sync")
    suspend fun syncTrakt(): Response<SyncResultResponse>

}

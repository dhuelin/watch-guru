package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.CompletePlex
import dev.huelin.watchguru.api.models.PlexAccountStatusResponse
import dev.huelin.watchguru.api.models.PlexAuthorizationResponse
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.SetWatchlistSync
import dev.huelin.watchguru.api.models.SyncResultResponse

interface PlexAccountControllerApi {
    /**
     * POST api/v1/me/streaming-accounts/plex-account/authorize
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [PlexAuthorizationResponse]
     */
    @POST("api/v1/me/streaming-accounts/plex-account/authorize")
    suspend fun authorizePlexAccount(): Response<PlexAuthorizationResponse>

    /**
     * POST api/v1/me/streaming-accounts/plex-account/complete
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param completePlex 
     * @return [PlexAccountStatusResponse]
     */
    @POST("api/v1/me/streaming-accounts/plex-account/complete")
    suspend fun completePlexAccount(@Body completePlex: CompletePlex): Response<PlexAccountStatusResponse>

    /**
     * DELETE api/v1/me/streaming-accounts/plex-account
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [Unit]
     */
    @DELETE("api/v1/me/streaming-accounts/plex-account")
    suspend fun disconnectPlexAccount(): Response<Unit>

    /**
     * POST api/v1/me/streaming-accounts/plex-account/full-sync
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [SyncResultResponse]
     */
    @POST("api/v1/me/streaming-accounts/plex-account/full-sync")
    suspend fun fullSyncPlexAccount(): Response<SyncResultResponse>

    /**
     * GET api/v1/me/streaming-accounts/plex-account
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [PlexAccountStatusResponse]
     */
    @GET("api/v1/me/streaming-accounts/plex-account")
    suspend fun getPlexAccountStatus(): Response<PlexAccountStatusResponse>

    /**
     * PUT api/v1/me/streaming-accounts/plex-account/watchlist-sync
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param setWatchlistSync 
     * @return [PlexAccountStatusResponse]
     */
    @PUT("api/v1/me/streaming-accounts/plex-account/watchlist-sync")
    suspend fun setPlexWatchlistSync(@Body setWatchlistSync: SetWatchlistSync): Response<PlexAccountStatusResponse>

    /**
     * POST api/v1/me/streaming-accounts/plex-account/sync
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [SyncResultResponse]
     */
    @POST("api/v1/me/streaming-accounts/plex-account/sync")
    suspend fun syncPlexAccount(): Response<SyncResultResponse>

}

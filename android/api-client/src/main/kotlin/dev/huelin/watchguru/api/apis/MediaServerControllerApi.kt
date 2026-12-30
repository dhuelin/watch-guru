package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ConnectMediaServer
import dev.huelin.watchguru.api.models.MediaServerConnectionResponse
import dev.huelin.watchguru.api.models.MediaServerStatusResponse
import dev.huelin.watchguru.api.models.ProblemResponse

interface MediaServerControllerApi {
    /**
     * POST api/v1/me/streaming-accounts/servers/{service}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param service 
     * @param connectMediaServer  (optional)
     * @return [MediaServerConnectionResponse]
     */
    @POST("api/v1/me/streaming-accounts/servers/{service}")
    suspend fun connectMediaServer(@Path("service") service: kotlin.String, @Body connectMediaServer: ConnectMediaServer? = null): Response<MediaServerConnectionResponse>

    /**
     * DELETE api/v1/me/streaming-accounts/servers/{service}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param service 
     * @return [Unit]
     */
    @DELETE("api/v1/me/streaming-accounts/servers/{service}")
    suspend fun disconnectMediaServer(@Path("service") service: kotlin.String): Response<Unit>

    /**
     * GET api/v1/me/streaming-accounts/servers/{service}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param service 
     * @return [MediaServerStatusResponse]
     */
    @GET("api/v1/me/streaming-accounts/servers/{service}")
    suspend fun getMediaServerStatus(@Path("service") service: kotlin.String): Response<MediaServerStatusResponse>

}

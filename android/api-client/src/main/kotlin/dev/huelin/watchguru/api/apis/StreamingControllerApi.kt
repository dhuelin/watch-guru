package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.LinkedAccountResponse
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.StreamingServiceResponse

interface StreamingControllerApi {
    /**
     * GET api/v1/me/streaming-accounts
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [kotlin.collections.List<LinkedAccountResponse>]
     */
    @GET("api/v1/me/streaming-accounts")
    suspend fun listLinkedAccounts(): Response<kotlin.collections.List<LinkedAccountResponse>>

    /**
     * GET api/v1/me/streaming-services
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param withHistory  (optional, default to false)
     * @return [kotlin.collections.List<StreamingServiceResponse>]
     */
    @GET("api/v1/me/streaming-services")
    suspend fun listMyStreamingServices(@Query("withHistory") withHistory: kotlin.Boolean? = false): Response<kotlin.collections.List<StreamingServiceResponse>>

    /**
     * GET api/v1/streaming-services
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [kotlin.collections.List<StreamingServiceResponse>]
     */
    @GET("api/v1/streaming-services")
    suspend fun listStreamingServices(): Response<kotlin.collections.List<StreamingServiceResponse>>

    /**
     * POST api/v1/streaming-services/reconcile
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param region  (optional)
     * @return [kotlin.collections.Map<kotlin.String, kotlin.Any?>]
     */
    @POST("api/v1/streaming-services/reconcile")
    suspend fun reconcileStreamingServices(@Query("region") region: kotlin.String? = null): Response<kotlin.collections.Map<kotlin.String, kotlin.Any?>>

}

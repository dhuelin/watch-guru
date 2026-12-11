package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.PublicProfileResponse

interface PublicProfileControllerApi {
    /**
     * GET api/v1/public/profiles/{handle}
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param handle 
     * @return [PublicProfileResponse]
     */
    @GET("api/v1/public/profiles/{handle}")
    suspend fun getPublicProfile(@Path("handle") handle: kotlin.String): Response<PublicProfileResponse>

}

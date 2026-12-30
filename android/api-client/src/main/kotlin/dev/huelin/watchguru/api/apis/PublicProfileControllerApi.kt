package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.PublicProfileResponse

interface PublicProfileControllerApi {
    /**
     * GET api/v1/public/profiles/{handle}
     * A public web profile; 404 unless its owner turned it on
     * 
     * Responses:
     *  - 200: The profile
     *  - 404: No such page: unknown, switched off, private, hidden or banned
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [PublicProfileResponse]
     */
    @GET("api/v1/public/profiles/{handle}")
    suspend fun getPublicProfile(@Path("handle") handle: kotlin.String): Response<PublicProfileResponse>

}

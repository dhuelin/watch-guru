package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.PublicTitleResponse

interface PublicTitleControllerApi {
    /**
     * GET api/v1/public/titles/{kind}/{providerId}
     * A title as its public web page shows it
     * 
     * Responses:
     *  - 200: The title
     *  - 404: Not in the catalogue, or not for everyone
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param kind 
     * @param providerId 
     * @return [PublicTitleResponse]
     */
    @GET("api/v1/public/titles/{kind}/{providerId}")
    suspend fun getPublicTitle(@Path("kind") kind: kotlin.String, @Path("providerId") providerId: kotlin.Long): Response<PublicTitleResponse>

}

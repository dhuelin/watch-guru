package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.CastMemberResponse
import dev.huelin.watchguru.api.models.ProblemResponse

interface CastControllerApi {
    /**
     * GET api/v1/titles/{titleId}/cast
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleId 
     * @return [kotlin.collections.List<CastMemberResponse>]
     */
    @GET("api/v1/titles/{titleId}/cast")
    suspend fun getCast(@Path("titleId") titleId: kotlin.Long): Response<kotlin.collections.List<CastMemberResponse>>

}

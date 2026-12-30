package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.UpdateProfile
import dev.huelin.watchguru.api.models.UserResponse

interface MeControllerApi {
    /**
     * DELETE api/v1/me
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [Unit]
     */
    @DELETE("api/v1/me")
    suspend fun deleteAccount(): Response<Unit>

    /**
     * GET api/v1/me
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [UserResponse]
     */
    @GET("api/v1/me")
    suspend fun getProfile(): Response<UserResponse>

    /**
     * PATCH api/v1/me
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param updateProfile 
     * @return [UserResponse]
     */
    @PATCH("api/v1/me")
    suspend fun updateProfile(@Body updateProfile: UpdateProfile): Response<UserResponse>

}

package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.TasteDeckResponse
import dev.huelin.watchguru.api.models.TastePreferences
import dev.huelin.watchguru.api.models.TasteProfileResponse
import dev.huelin.watchguru.api.models.TasteSwipe
import dev.huelin.watchguru.api.models.TasteSwipeResponse

interface TasteControllerApi {
    /**
     * POST api/v1/me/taste/finish
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [Unit]
     */
    @POST("api/v1/me/taste/finish")
    suspend fun finishTasteSetup(): Response<Unit>

    /**
     * GET api/v1/me/taste/deck
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param count  (optional, default to 10)
     * @param language  (optional)
     * @return [TasteDeckResponse]
     */
    @GET("api/v1/me/taste/deck")
    suspend fun getTasteDeck(@Query("count") count: kotlin.Int? = 10, @Query("language") language: kotlin.String? = null): Response<TasteDeckResponse>

    /**
     * GET api/v1/me/taste
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [TasteProfileResponse]
     */
    @GET("api/v1/me/taste")
    suspend fun getTasteProfile(): Response<TasteProfileResponse>

    /**
     * POST api/v1/me/taste/swipes
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param tasteSwipe 
     * @return [TasteSwipeResponse]
     */
    @POST("api/v1/me/taste/swipes")
    suspend fun recordTasteSwipe(@Body tasteSwipe: TasteSwipe): Response<TasteSwipeResponse>


    /**
    * enum for parameter titleType
    */
    @Serializable
    enum class TitleTypeUndoTasteSwipe(val value: kotlin.String) {
            @SerialName(value = "MOVIE") MOVIE("MOVIE"),
            @SerialName(value = "TV_SERIES") TV_SERIES("TV_SERIES"),
    }

    /**
     * DELETE api/v1/me/taste/swipes/{titleType}/{providerId}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleType 
     * @param providerId 
     * @return [Unit]
     */
    @DELETE("api/v1/me/taste/swipes/{titleType}/{providerId}")
    suspend fun undoTasteSwipe(@Path("titleType") titleType: kotlin.String, @Path("providerId") providerId: kotlin.Long): Response<Unit>

    /**
     * PUT api/v1/me/taste/preferences
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param tastePreferences 
     * @return [Unit]
     */
    @PUT("api/v1/me/taste/preferences")
    suspend fun updateTastePreferences(@Body tastePreferences: TastePreferences): Response<Unit>

}

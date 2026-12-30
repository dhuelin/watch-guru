package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.FavouriteTitleResponse
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.SetFavourites

interface FavouritesControllerApi {
    /**
     * GET api/v1/me/favourites
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [kotlin.collections.List<FavouriteTitleResponse>]
     */
    @GET("api/v1/me/favourites")
    suspend fun getFavourites(): Response<kotlin.collections.List<FavouriteTitleResponse>>

    /**
     * PUT api/v1/me/favourites
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param setFavourites 
     * @return [kotlin.collections.List<FavouriteTitleResponse>]
     */
    @PUT("api/v1/me/favourites")
    suspend fun setFavourites(@Body setFavourites: SetFavourites): Response<kotlin.collections.List<FavouriteTitleResponse>>

}

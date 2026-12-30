package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.SearchResponse
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.TitleResponse

interface TitleControllerApi {
    /**
     * GET api/v1/titles/anime
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param page  (optional, default to 1)
     * @param language  (optional)
     * @return [SearchResponse]
     */
    @GET("api/v1/titles/anime")
    suspend fun getPopularAnime(@Query("page") page: kotlin.Int? = 1, @Query("language") language: kotlin.String? = null): Response<SearchResponse>

    /**
     * GET api/v1/titles/{titleId}/seasons
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleId 
     * @return [SeasonsResponse]
     */
    @GET("api/v1/titles/{titleId}/seasons")
    suspend fun getSeasons(@Path("titleId") titleId: kotlin.Long): Response<SeasonsResponse>

    /**
     * GET api/v1/titles/{titleId}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleId 
     * @param region  (optional)
     * @return [TitleResponse]
     */
    @GET("api/v1/titles/{titleId}")
    suspend fun getTitle(@Path("titleId") titleId: kotlin.Long, @Query("region") region: kotlin.String? = null): Response<TitleResponse>

    /**
     * GET api/v1/titles/trending
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param page  (optional, default to 1)
     * @param language  (optional)
     * @return [SearchResponse]
     */
    @GET("api/v1/titles/trending")
    suspend fun getTrending(@Query("page") page: kotlin.Int? = 1, @Query("language") language: kotlin.String? = null): Response<SearchResponse>


    /**
    * enum for parameter titleType
    */
    @Serializable
    enum class TitleTypeImportTitle(val value: kotlin.String) {
            @SerialName(value = "MOVIE") MOVIE("MOVIE"),
            @SerialName(value = "TV_SERIES") TV_SERIES("TV_SERIES"),
    }

    /**
     * POST api/v1/titles/import
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleType 
     * @param providerId 
     * @param language  (optional)
     * @return [TitleResponse]
     */
    @POST("api/v1/titles/import")
    suspend fun importTitle(@Query("titleType") titleType: TitleTypeImportTitle, @Query("providerId") providerId: kotlin.Long, @Query("language") language: kotlin.String? = null): Response<TitleResponse>

    /**
     * GET api/v1/titles/search
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param query 
     * @param page  (optional, default to 1)
     * @param language  (optional)
     * @param anime  (optional)
     * @return [SearchResponse]
     */
    @GET("api/v1/titles/search")
    suspend fun searchTitles(@Query("query") query: kotlin.String, @Query("page") page: kotlin.Int? = 1, @Query("language") language: kotlin.String? = null, @Query("anime") anime: kotlin.Boolean? = null): Response<SearchResponse>

}

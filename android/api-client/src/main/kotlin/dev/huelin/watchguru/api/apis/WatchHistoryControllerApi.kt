package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.BulkMarkResponse
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.LogMovieWatched
import dev.huelin.watchguru.api.models.MarkSeasonWatched
import dev.huelin.watchguru.api.models.MarkWatchedUpTo
import dev.huelin.watchguru.api.models.MonthlyWrapResponse
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.ReviewWatch
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchEvent
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchStats

interface WatchHistoryControllerApi {
    /**
     * DELETE api/v1/me/watch-events/{eventId}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param eventId 
     * @param undo  (optional, default to false)
     * @return [Unit]
     */
    @DELETE("api/v1/me/watch-events/{eventId}")
    suspend fun deleteWatchEvent(@Path("eventId") eventId: kotlin.Long, @Query("undo") undo: kotlin.Boolean? = false): Response<Unit>

    /**
     * GET api/v1/me/coming-up
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param from  (optional)
     * @param to  (optional)
     * @return [kotlin.collections.List<ComingUpResponse>]
     */
    @GET("api/v1/me/coming-up")
    suspend fun getComingUp(@Query("from") from: java.time.LocalDate? = null, @Query("to") to: java.time.LocalDate? = null): Response<kotlin.collections.List<ComingUpResponse>>


    /**
    * enum for parameter type
    */
    @Serializable
    enum class TypeGetHistory(val value: kotlin.String) {
            @SerialName(value = "MOVIE") MOVIE("MOVIE"),
            @SerialName(value = "TV_SERIES") TV_SERIES("TV_SERIES"),
    }

    /**
     * GET api/v1/me/history
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param page  (optional, default to 0)
     * @param size  (optional, default to 50)
     * @param from  (optional)
     * @param to  (optional)
     * @param type  (optional)
     * @param serviceId  (optional)
     * @param query  (optional)
     * @param beforeId  (optional)
     * @param beforeAt  (optional)
     * @return [kotlin.collections.List<WatchEventResponse>]
     */
    @GET("api/v1/me/history")
    suspend fun getHistory(@Query("page") page: kotlin.Int? = 0, @Query("size") size: kotlin.Int? = 50, @Query("from") from: java.time.LocalDate? = null, @Query("to") to: java.time.LocalDate? = null, @Query("type") type: TypeGetHistory? = null, @Query("serviceId") serviceId: kotlin.Long? = null, @Query("query") query: kotlin.String? = null, @Query("beforeId") beforeId: kotlin.Long? = null, @Query("beforeAt") beforeAt: java.time.OffsetDateTime? = null): Response<kotlin.collections.List<WatchEventResponse>>

    /**
     * GET api/v1/me/stats/wrap
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [MonthlyWrapResponse]
     */
    @GET("api/v1/me/stats/wrap")
    suspend fun getMonthlyWrap(): Response<MonthlyWrapResponse>


    /**
    * enum for parameter period
    */
    @Serializable
    enum class PeriodGetStats(val value: kotlin.String) {
            @SerialName(value = "MONTH") MONTH("MONTH"),
            @SerialName(value = "YEAR") YEAR("YEAR"),
            @SerialName(value = "ALL_TIME") ALL_TIME("ALL_TIME"),
    }

    /**
     * GET api/v1/me/stats
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param months  (optional, default to 12)
     * @param period  (optional, default to Period.ALL_TIME)
     * @return [WatchStats]
     */
    @GET("api/v1/me/stats")
    suspend fun getStats(@Query("months") months: kotlin.Int? = 12, @Query("period") period: PeriodGetStats? = PeriodGetStats.ALL_TIME): Response<WatchStats>

    /**
     * GET api/v1/me/up-next
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param limit  (optional, default to 20)
     * @return [kotlin.collections.List<UpNextResponse>]
     */
    @GET("api/v1/me/up-next")
    suspend fun getUpNext(@Query("limit") limit: kotlin.Int? = 20): Response<kotlin.collections.List<UpNextResponse>>

    /**
     * POST api/v1/me/watch-events/episode
     * 
     * 
     * Responses:
     *  - 201: Created
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param logEpisodeWatched 
     * @return [WatchEventResponse]
     */
    @POST("api/v1/me/watch-events/episode")
    suspend fun logEpisodeWatched(@Body logEpisodeWatched: LogEpisodeWatched): Response<WatchEventResponse>

    /**
     * POST api/v1/me/watch-events/movie
     * 
     * 
     * Responses:
     *  - 201: Created
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param logMovieWatched 
     * @return [WatchEventResponse]
     */
    @POST("api/v1/me/watch-events/movie")
    suspend fun logMovieWatched(@Body logMovieWatched: LogMovieWatched): Response<WatchEventResponse>

    /**
     * POST api/v1/me/watch-events/episodes/season
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param markSeasonWatched 
     * @return [BulkMarkResponse]
     */
    @POST("api/v1/me/watch-events/episodes/season")
    suspend fun markSeasonWatched(@Body markSeasonWatched: MarkSeasonWatched): Response<BulkMarkResponse>

    /**
     * POST api/v1/me/watch-events/episodes/up-to
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param markWatchedUpTo 
     * @return [BulkMarkResponse]
     */
    @POST("api/v1/me/watch-events/episodes/up-to")
    suspend fun markWatchedUpTo(@Body markWatchedUpTo: MarkWatchedUpTo): Response<BulkMarkResponse>

    /**
     * PUT api/v1/me/watch-events/episodes/{episodeId}/review
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param episodeId 
     * @param reviewWatch 
     * @return [WatchEventResponse]
     */
    @PUT("api/v1/me/watch-events/episodes/{episodeId}/review")
    suspend fun reviewEpisodeWatch(@Path("episodeId") episodeId: kotlin.Long, @Body reviewWatch: ReviewWatch): Response<WatchEventResponse>

    /**
     * PUT api/v1/me/watch-events/{eventId}/review
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param eventId 
     * @param reviewWatch 
     * @return [WatchEventResponse]
     */
    @PUT("api/v1/me/watch-events/{eventId}/review")
    suspend fun reviewWatchEvent(@Path("eventId") eventId: kotlin.Long, @Body reviewWatch: ReviewWatch): Response<WatchEventResponse>

    /**
     * DELETE api/v1/me/watch-events/episodes/{episodeId}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param episodeId 
     * @param undo  (optional, default to false)
     * @return [Unit]
     */
    @DELETE("api/v1/me/watch-events/episodes/{episodeId}")
    suspend fun unmarkEpisode(@Path("episodeId") episodeId: kotlin.Long, @Query("undo") undo: kotlin.Boolean? = false): Response<Unit>

    /**
     * PATCH api/v1/me/watch-events/{eventId}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param eventId 
     * @param updateWatchEvent 
     * @return [WatchEventResponse]
     */
    @PATCH("api/v1/me/watch-events/{eventId}")
    suspend fun updateWatchEvent(@Path("eventId") eventId: kotlin.Long, @Body updateWatchEvent: UpdateWatchEvent): Response<WatchEventResponse>

}

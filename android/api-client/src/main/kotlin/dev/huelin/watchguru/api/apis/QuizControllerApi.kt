package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.AnswerQuiz
import dev.huelin.watchguru.api.models.CreateQuiz
import dev.huelin.watchguru.api.models.FlagQuiz
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.QuizResponse
import dev.huelin.watchguru.api.models.QuizResultResponse
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.api.models.RateQuiz
import dev.huelin.watchguru.api.models.ReportUser
import dev.huelin.watchguru.api.models.UpdateQuiz

interface QuizControllerApi {
    /**
     * POST api/v1/social/quizzes/{id}/attempts
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @param answerQuiz 
     * @return [QuizResultResponse]
     */
    @POST("api/v1/social/quizzes/{id}/attempts")
    suspend fun answerQuiz(@Path("id") id: kotlin.Long, @Body answerQuiz: AnswerQuiz): Response<QuizResultResponse>

    /**
     * POST api/v1/social/quizzes
     * 
     * 
     * Responses:
     *  - 201: Created
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param createQuiz 
     * @return [QuizResponse]
     */
    @POST("api/v1/social/quizzes")
    suspend fun createQuiz(@Body createQuiz: CreateQuiz): Response<QuizResponse>

    /**
     * DELETE api/v1/social/quizzes/{id}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @return [Unit]
     */
    @DELETE("api/v1/social/quizzes/{id}")
    suspend fun deleteQuiz(@Path("id") id: kotlin.Long): Response<Unit>

    /**
     * POST api/v1/social/quizzes/{id}/flags
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @param flagQuiz 
     * @return [Unit]
     */
    @POST("api/v1/social/quizzes/{id}/flags")
    suspend fun flagQuiz(@Path("id") id: kotlin.Long, @Body flagQuiz: FlagQuiz): Response<Unit>

    /**
     * GET api/v1/social/quizzes/{id}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @return [QuizResponse]
     */
    @GET("api/v1/social/quizzes/{id}")
    suspend fun getQuiz(@Path("id") id: kotlin.Long): Response<QuizResponse>


    /**
    * enum for parameter sort
    */
    @Serializable
    enum class SortListQuizzes(val value: kotlin.String) {
            @SerialName(value = "DEFAULT") DEFAULT("DEFAULT"),
            @SerialName(value = "TOP") TOP("TOP"),
            @SerialName(value = "POPULAR") POPULAR("POPULAR"),
            @SerialName(value = "NEW") NEW("NEW"),
    }


    /**
    * enum for parameter difficulty
    */
    @Serializable
    enum class DifficultyListQuizzes(val value: kotlin.String) {
            @SerialName(value = "EASY") EASY("EASY"),
            @SerialName(value = "MEDIUM") MEDIUM("MEDIUM"),
            @SerialName(value = "HARD") HARD("HARD"),
    }

    /**
     * GET api/v1/social/quizzes
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleId  (optional)
     * @param page  (optional, default to 0)
     * @param sort  (optional)
     * @param difficulty  (optional)
     * @return [kotlin.collections.List<QuizSummaryResponse>]
     */
    @GET("api/v1/social/quizzes")
    suspend fun listQuizzes(@Query("titleId") titleId: kotlin.Long? = null, @Query("page") page: kotlin.Int? = 0, @Query("sort") sort: SortListQuizzes? = null, @Query("difficulty") difficulty: DifficultyListQuizzes? = null): Response<kotlin.collections.List<QuizSummaryResponse>>

    /**
     * PUT api/v1/social/quizzes/{id}/rating
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @param rateQuiz 
     * @return [QuizSummaryResponse]
     */
    @PUT("api/v1/social/quizzes/{id}/rating")
    suspend fun rateQuiz(@Path("id") id: kotlin.Long, @Body rateQuiz: RateQuiz): Response<QuizSummaryResponse>

    /**
     * POST api/v1/social/quizzes/{id}/report
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @param reportUser 
     * @return [Unit]
     */
    @POST("api/v1/social/quizzes/{id}/report")
    suspend fun reportQuiz(@Path("id") id: kotlin.Long, @Body reportUser: ReportUser): Response<Unit>

    /**
     * PUT api/v1/social/quizzes/{id}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @param updateQuiz 
     * @return [QuizResponse]
     */
    @PUT("api/v1/social/quizzes/{id}")
    suspend fun updateQuiz(@Path("id") id: kotlin.Long, @Body updateQuiz: UpdateQuiz): Response<QuizResponse>

}

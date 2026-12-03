package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.AnswerQuiz
import dev.huelin.watchguru.api.models.CreateQuiz
import dev.huelin.watchguru.api.models.QuizResponse
import dev.huelin.watchguru.api.models.QuizResultResponse
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.api.models.ReportUser

interface QuizControllerApi {
    /**
     * POST api/v1/social/quizzes/{id}/attempts
     * 
     * 
     * Responses:
     *  - 200: OK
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
     *
     * @param id 
     * @return [Unit]
     */
    @DELETE("api/v1/social/quizzes/{id}")
    suspend fun deleteQuiz(@Path("id") id: kotlin.Long): Response<Unit>

    /**
     * GET api/v1/social/quizzes/{id}
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param id 
     * @return [QuizResponse]
     */
    @GET("api/v1/social/quizzes/{id}")
    suspend fun getQuiz(@Path("id") id: kotlin.Long): Response<QuizResponse>

    /**
     * GET api/v1/social/quizzes
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param titleId  (optional)
     * @param page  (optional, default to 0)
     * @return [kotlin.collections.List<QuizSummaryResponse>]
     */
    @GET("api/v1/social/quizzes")
    suspend fun listQuizzes(@Query("titleId") titleId: kotlin.Long? = null, @Query("page") page: kotlin.Int? = 0): Response<kotlin.collections.List<QuizSummaryResponse>>

    /**
     * POST api/v1/social/quizzes/{id}/report
     * 
     * 
     * Responses:
     *  - 204: No Content
     *
     * @param id 
     * @param reportUser 
     * @return [Unit]
     */
    @POST("api/v1/social/quizzes/{id}/report")
    suspend fun reportQuiz(@Path("id") id: kotlin.Long, @Body reportUser: ReportUser): Response<Unit>

}

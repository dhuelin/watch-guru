package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.FeedPageResponse
import dev.huelin.watchguru.api.models.FollowResponse
import dev.huelin.watchguru.api.models.HandleCheckResponse
import dev.huelin.watchguru.api.models.LikeActivityResponse
import dev.huelin.watchguru.api.models.LikesResponse
import dev.huelin.watchguru.api.models.OwnSocialProfileResponse
import dev.huelin.watchguru.api.models.ProblemResponse
import dev.huelin.watchguru.api.models.Recommend
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.api.models.ReportUser
import dev.huelin.watchguru.api.models.SaveSocialProfile
import dev.huelin.watchguru.api.models.SocialProfileResponse
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.api.models.TitleWatchersResponse

interface SocialControllerApi {
    /**
     * POST api/v1/social/requests/{handle}/accept
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [Unit]
     */
    @POST("api/v1/social/requests/{handle}/accept")
    suspend fun acceptFollowRequest(@Path("handle") handle: kotlin.String): Response<Unit>

    /**
     * PUT api/v1/social/blocks/{handle}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [Unit]
     */
    @PUT("api/v1/social/blocks/{handle}")
    suspend fun blockUser(@Path("handle") handle: kotlin.String): Response<Unit>

    /**
     * GET api/v1/social/handles/{handle}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [HandleCheckResponse]
     */
    @GET("api/v1/social/handles/{handle}")
    suspend fun checkSocialHandle(@Path("handle") handle: kotlin.String): Response<HandleCheckResponse>

    /**
     * DELETE api/v1/social/requests/{handle}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [Unit]
     */
    @DELETE("api/v1/social/requests/{handle}")
    suspend fun declineFollowRequest(@Path("handle") handle: kotlin.String): Response<Unit>

    /**
     * DELETE api/v1/social/me
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [Unit]
     */
    @DELETE("api/v1/social/me")
    suspend fun deleteSocialProfile(): Response<Unit>

    /**
     * DELETE api/v1/social/recommendations/{id}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param id 
     * @return [Unit]
     */
    @DELETE("api/v1/social/recommendations/{id}")
    suspend fun dismissRecommendation(@Path("id") id: kotlin.Long): Response<Unit>

    /**
     * PUT api/v1/social/users/{handle}/follow
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [FollowResponse]
     */
    @PUT("api/v1/social/users/{handle}/follow")
    suspend fun followUser(@Path("handle") handle: kotlin.String): Response<FollowResponse>

    /**
     * GET api/v1/social/feed
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param cursor  (optional)
     * @return [FeedPageResponse]
     */
    @GET("api/v1/social/feed")
    suspend fun getSocialFeed(@Query("cursor") cursor: kotlin.String? = null): Response<FeedPageResponse>

    /**
     * GET api/v1/social/users/{handle}
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [SocialProfileResponse]
     */
    @GET("api/v1/social/users/{handle}")
    suspend fun getSocialProfile(@Path("handle") handle: kotlin.String): Response<SocialProfileResponse>

    /**
     * GET api/v1/social/me
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [SocialStatusResponse]
     */
    @GET("api/v1/social/me")
    suspend fun getSocialStatus(): Response<SocialStatusResponse>

    /**
     * GET api/v1/social/users/{handle}/watching
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @param cursor  (optional)
     * @return [FeedPageResponse]
     */
    @GET("api/v1/social/users/{handle}/watching")
    suspend fun getSocialWatching(@Path("handle") handle: kotlin.String, @Query("cursor") cursor: kotlin.String? = null): Response<FeedPageResponse>

    /**
     * GET api/v1/social/titles/{titleId}/watchers
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param titleId 
     * @return [TitleWatchersResponse]
     */
    @GET("api/v1/social/titles/{titleId}/watchers")
    suspend fun getTitleWatchers(@Path("titleId") titleId: kotlin.Long): Response<TitleWatchersResponse>

    /**
     * PUT api/v1/social/viewings/{viewingId}/like
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param viewingId 
     * @return [LikesResponse]
     */
    @PUT("api/v1/social/viewings/{viewingId}/like")
    suspend fun likeViewing(@Path("viewingId") viewingId: kotlin.Long): Response<LikesResponse>

    /**
     * GET api/v1/social/blocks
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param page  (optional, default to 0)
     * @return [kotlin.collections.List<SocialUserResponse>]
     */
    @GET("api/v1/social/blocks")
    suspend fun listBlockedUsers(@Query("page") page: kotlin.Int? = 0): Response<kotlin.collections.List<SocialUserResponse>>

    /**
     * GET api/v1/social/requests
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param page  (optional, default to 0)
     * @return [kotlin.collections.List<SocialUserResponse>]
     */
    @GET("api/v1/social/requests")
    suspend fun listFollowRequests(@Query("page") page: kotlin.Int? = 0): Response<kotlin.collections.List<SocialUserResponse>>

    /**
     * GET api/v1/social/likes
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param page  (optional, default to 0)
     * @return [kotlin.collections.List<LikeActivityResponse>]
     */
    @GET("api/v1/social/likes")
    suspend fun listLikes(@Query("page") page: kotlin.Int? = 0): Response<kotlin.collections.List<LikeActivityResponse>>

    /**
     * GET api/v1/social/recommendations
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param page  (optional, default to 0)
     * @return [kotlin.collections.List<RecommendationResponse>]
     */
    @GET("api/v1/social/recommendations")
    suspend fun listRecommendations(@Query("page") page: kotlin.Int? = 0): Response<kotlin.collections.List<RecommendationResponse>>

    /**
     * GET api/v1/social/users/{handle}/followers
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @param page  (optional, default to 0)
     * @param q Only people whose handle starts with this, or whose name has a word starting with each word of it, as in people search. (optional)
     * @return [kotlin.collections.List<SocialUserResponse>]
     */
    @GET("api/v1/social/users/{handle}/followers")
    suspend fun listSocialFollowers(@Path("handle") handle: kotlin.String, @Query("page") page: kotlin.Int? = 0, @Query("q") q: kotlin.String? = null): Response<kotlin.collections.List<SocialUserResponse>>

    /**
     * GET api/v1/social/users/{handle}/following
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @param page  (optional, default to 0)
     * @param q Only people whose handle starts with this, or whose name has a word starting with each word of it, as in people search. (optional)
     * @return [kotlin.collections.List<SocialUserResponse>]
     */
    @GET("api/v1/social/users/{handle}/following")
    suspend fun listSocialFollowing(@Path("handle") handle: kotlin.String, @Query("page") page: kotlin.Int? = 0, @Query("q") q: kotlin.String? = null): Response<kotlin.collections.List<SocialUserResponse>>

    /**
     * GET api/v1/social/viewings/{viewingId}/likers
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param viewingId 
     * @return [kotlin.collections.List<SocialUserResponse>]
     */
    @GET("api/v1/social/viewings/{viewingId}/likers")
    suspend fun listViewingLikers(@Path("viewingId") viewingId: kotlin.Long): Response<kotlin.collections.List<SocialUserResponse>>

    /**
     * POST api/v1/social/likes/seen
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param through  (optional)
     * @return [Unit]
     */
    @POST("api/v1/social/likes/seen")
    suspend fun markLikesSeen(@Query("through") through: java.time.OffsetDateTime? = null): Response<Unit>

    /**
     * POST api/v1/social/recommendations/seen
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param through  (optional)
     * @return [Unit]
     */
    @POST("api/v1/social/recommendations/seen")
    suspend fun markRecommendationsSeen(@Query("through") through: kotlin.Long? = null): Response<Unit>

    /**
     * POST api/v1/social/recommendations
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param recommend 
     * @return [Unit]
     */
    @POST("api/v1/social/recommendations")
    suspend fun recommendTitle(@Body recommend: Recommend): Response<Unit>

    /**
     * DELETE api/v1/social/followers/{handle}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [Unit]
     */
    @DELETE("api/v1/social/followers/{handle}")
    suspend fun removeFollower(@Path("handle") handle: kotlin.String): Response<Unit>

    /**
     * POST api/v1/social/recommendations/{id}/report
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
    @POST("api/v1/social/recommendations/{id}/report")
    suspend fun reportRecommendation(@Path("id") id: kotlin.Long, @Body reportUser: ReportUser): Response<Unit>

    /**
     * POST api/v1/social/users/{handle}/report
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @param reportUser 
     * @return [Unit]
     */
    @POST("api/v1/social/users/{handle}/report")
    suspend fun reportUser(@Path("handle") handle: kotlin.String, @Body reportUser: ReportUser): Response<Unit>

    /**
     * PUT api/v1/social/me
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param saveSocialProfile 
     * @return [OwnSocialProfileResponse]
     */
    @PUT("api/v1/social/me")
    suspend fun saveSocialProfile(@Body saveSocialProfile: SaveSocialProfile): Response<OwnSocialProfileResponse>

    /**
     * GET api/v1/social/users
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param query 
     * @return [kotlin.collections.List<SocialUserResponse>]
     */
    @GET("api/v1/social/users")
    suspend fun searchSocialUsers(@Query("query") query: kotlin.String): Response<kotlin.collections.List<SocialUserResponse>>

    /**
     * DELETE api/v1/social/blocks/{handle}
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [Unit]
     */
    @DELETE("api/v1/social/blocks/{handle}")
    suspend fun unblockUser(@Path("handle") handle: kotlin.String): Response<Unit>

    /**
     * DELETE api/v1/social/users/{handle}/follow
     * 
     * 
     * Responses:
     *  - 204: No Content
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param handle 
     * @return [Unit]
     */
    @DELETE("api/v1/social/users/{handle}/follow")
    suspend fun unfollowUser(@Path("handle") handle: kotlin.String): Response<Unit>

    /**
     * DELETE api/v1/social/viewings/{viewingId}/like
     * 
     * 
     * Responses:
     *  - 200: OK
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @param viewingId 
     * @return [LikesResponse]
     */
    @DELETE("api/v1/social/viewings/{viewingId}/like")
    suspend fun unlikeViewing(@Path("viewingId") viewingId: kotlin.Long): Response<LikesResponse>

}

package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.apis.SocialControllerApi
import dev.huelin.watchguru.api.models.AnswerQuiz
import dev.huelin.watchguru.api.models.CreateQuiz
import dev.huelin.watchguru.api.models.FlagQuiz
import dev.huelin.watchguru.api.models.RateQuiz
import dev.huelin.watchguru.api.models.UpdateQuiz
import dev.huelin.watchguru.api.models.QuizQuestion
import dev.huelin.watchguru.api.models.QuizResponse
import dev.huelin.watchguru.api.models.QuizResultResponse
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.api.models.FollowState
import dev.huelin.watchguru.api.models.FeedPageResponse
import dev.huelin.watchguru.api.models.HandleCheckResponse
import dev.huelin.watchguru.api.models.LikesResponse
import dev.huelin.watchguru.api.models.OwnSocialProfileResponse
import dev.huelin.watchguru.api.models.Recommend
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.api.models.ReportReason
import dev.huelin.watchguru.api.models.ReportUser
import dev.huelin.watchguru.api.models.SaveSocialProfile
import dev.huelin.watchguru.api.models.SocialProfileResponse
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.api.models.LikeActivityResponse
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.api.models.TitleWatchersResponse
import dev.huelin.watchguru.api.models.Visibility
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.Response

/**
 * Profiles, following, blocking and reporting (#90).
 *
 * Separate from [WatchGuruRepository] because it answers differently when
 * something is refused. The server says *why* in a `code` ("handle_taken",
 * "user_not_found"), and the screens here have a sentence for each, where the
 * rest of the app only ever needs "it failed". A refusal with a code comes
 * back as [SocialRefusal]; everything else maps as [apiCall] maps it.
 */
class SocialRepository(
    private val api: SocialControllerApi,
    private val quizzes: QuizControllerApi,
    private val io: CoroutineDispatcher,
    /** Told about what is worth counting, once it has succeeded (docs/ANALYTICS.md). */
    private val onUsage: (UsageEvent) -> Unit = {},
    /** Told how many people the user follows, for the `friends` user property. */
    private val onFollowing: (Int) -> Unit = {},
    /**
     * Milliseconds on a clock that only goes forward and counts time asleep
     * (SystemClock.elapsedRealtime in the app), for how old the remembered
     * status is.
     */
    private val now: () -> Long,
) {

    private val _badge = MutableStateFlow(0)

    /**
     * Follow requests and recommendations waiting, for the badge on the
     * Friends tab. Follows every status read, and the answers that change it.
     */
    val badge: StateFlow<Int> = _badge.asStateFlow()

    private val _peopleChanges = MutableStateFlow(0)

    /**
     * Moves after blocking somebody, so the feed and the lists behind the
     * profile stop showing them without a pull to refresh.
     */
    val peopleChanges: StateFlow<Int> = _peopleChanges.asStateFlow()

    /** The last answer of GET /social/me and when it came (#184). */
    private class Remembered(val status: SocialStatusResponse, val atMillis: Long)

    @Volatile
    private var remembered: Remembered? = null

    /**
     * Moves on every forget, so a read that was already on its way when the
     * profile changed or the session ended cannot put its older answer back.
     */
    private val epoch = java.util.concurrent.atomic.AtomicLong()

    /** Asks the server, always. Every answer refreshes the remembered one. */
    suspend fun status(): ApiResult<SocialStatusResponse> {
        val asked = epoch.get()
        return call { api.getSocialStatus() }.also { result ->
            if (result is ApiResult.Success) {
                synchronized(epoch) {
                    if (epoch.get() == asked) remembered = Remembered(result.value, now())
                }
                _badge.value = badgeCount(result.value)
                onFollowing(result.value.profile?.following ?: 0)
            }
        }
    }

    /**
     * The remembered status while it is younger than [maxAgeMillis], else a
     * fresh one. For the title screen and the like, which open often and only
     * need the caller's own handle and visibility; the Friends tab and the
     * badge keep asking every time.
     */
    suspend fun recentStatus(maxAgeMillis: Long = STATUS_MAX_AGE_MILLIS): ApiResult<SocialStatusResponse> {
        val last = remembered
        if (last != null && now() - last.atMillis < maxAgeMillis) return ApiResult.Success(last.status)
        return status()
    }

    /** Drops the remembered status: after a profile change, a refused Friends action, and when the session ends. */
    fun forgetStatus() {
        synchronized(epoch) {
            epoch.incrementAndGet()
            remembered = null
        }
    }

    /**
     * A refused Friends action may mean the remembered status is out of date
     * (banned, Friends switched off, profile hidden elsewhere), so the next
     * title screen asks again. Not for a dropped connection.
     */
    private fun forgetIfRefused(result: ApiResult<*>) {
        if (result is ApiResult.Failure.Unexpected && (result.status ?: 0) in 400..499) forgetStatus()
    }

    /** Re-reads the badge; quietly keeps the last count when it cannot. */
    suspend fun refreshBadge() {
        status()
    }

    /** Whether a handle being typed could be the caller's. */
    suspend fun checkHandle(handle: String): ApiResult<HandleCheckResponse.Result> =
        when (val result = call { api.checkSocialHandle(handle) }) {
            is ApiResult.Success -> ApiResult.Success(result.value.result)
            is ApiResult.Failure -> result
        }

    suspend fun saveProfile(
        handle: String,
        name: String,
        visibility: Visibility,
        acceptedGuidelinesVersion: Int?,
        shareWatching: Boolean,
        webProfile: Boolean,
    ): ApiResult<OwnSocialProfileResponse> = try {
        call {
            api.saveSocialProfile(
                SaveSocialProfile(handle, name, visibility, acceptedGuidelinesVersion, shareWatching, webProfile),
            )
        }
    } finally {
        forgetStatus()
    }

    suspend fun feed(cursor: String?): ApiResult<FeedPageResponse> = call { api.getSocialFeed(cursor) }

    suspend fun watching(handle: String, cursor: String?): ApiResult<FeedPageResponse> =
        call { api.getSocialWatching(handle, cursor) }

    /** Likes a feed entry by its id, or takes the like back. */
    suspend fun setLiked(viewingId: Long, liked: Boolean): ApiResult<LikesResponse> =
        call { if (liked) api.likeViewing(viewingId) else api.unlikeViewing(viewingId) }

    suspend fun titleWatchers(titleId: Long): ApiResult<TitleWatchersResponse> =
        call { api.getTitleWatchers(titleId) }

    /** Forgets the remembered status also when it fails: whether it got through is not known. */
    suspend fun leave(): ApiResult<Unit> = try {
        call { api.deleteSocialProfile() }
    } finally {
        forgetStatus()
    }

    suspend fun search(query: String): ApiResult<List<SocialUserResponse>> =
        call { api.searchSocialUsers(query) }

    suspend fun profile(handle: String): ApiResult<SocialProfileResponse> =
        call { api.getSocialProfile(handle) }

    /** [query] narrows the list as people search matches; null for all of it. */
    suspend fun followers(handle: String, page: Int, query: String? = null): ApiResult<List<SocialUserResponse>> =
        call { api.listSocialFollowers(handle, page, query) }

    /** [query] narrows the list as people search matches; null for all of it. */
    suspend fun following(handle: String, page: Int, query: String? = null): ApiResult<List<SocialUserResponse>> =
        call { api.listSocialFollowing(handle, page, query) }

    suspend fun follow(handle: String): ApiResult<FollowState> =
        call { api.followUser(handle) }.counted(UsageEvent.USER_FOLLOWED).map { it.followState }

    suspend fun unfollow(handle: String): ApiResult<Unit> = call { api.unfollowUser(handle) }

    suspend fun removeFollower(handle: String): ApiResult<Unit> = call { api.removeFollower(handle) }

    suspend fun requests(page: Int): ApiResult<List<SocialUserResponse>> = call { api.listFollowRequests(page) }

    suspend fun accept(handle: String): ApiResult<Unit> =
        call { api.acceptFollowRequest(handle) }.also { if (it is ApiResult.Success) refreshBadge() }

    suspend fun decline(handle: String): ApiResult<Unit> =
        call { api.declineFollowRequest(handle) }.also { if (it is ApiResult.Success) refreshBadge() }

    suspend fun blocked(page: Int): ApiResult<List<SocialUserResponse>> = call { api.listBlockedUsers(page) }

    suspend fun block(handle: String): ApiResult<Unit> = call { api.blockUser(handle) }.also {
        if (it is ApiResult.Success) {
            _peopleChanges.update { n -> n + 1 }
            refreshBadge()
        }
    }

    suspend fun unblock(handle: String): ApiResult<Unit> = call { api.unblockUser(handle) }

    suspend fun report(handle: String, reason: ReportReason, note: String?): ApiResult<Unit> =
        call { api.reportUser(handle, ReportUser(reason, note?.trim()?.ifEmpty { null })) }

    suspend fun recommend(to: List<String>, titleId: Long, note: String?): ApiResult<Unit> =
        call { api.recommendTitle(Recommend(titleId = titleId, to = to, note = note?.trim()?.ifEmpty { null })) }
            .also(::forgetIfRefused)
            .counted(UsageEvent.RECOMMENDATION_SENT)

    suspend fun recommendations(page: Int): ApiResult<List<RecommendationResponse>> =
        call { api.listRecommendations(page) }

    /** Marks as seen everything up to [throughId], the newest one shown. */
    suspend fun recommendationsSeen(throughId: Long): ApiResult<Unit> =
        call { api.markRecommendationsSeen(throughId) }.also { if (it is ApiResult.Success) refreshBadge() }

    /** Likes on the caller's own viewings, newest first, 20 a page (#186). */
    suspend fun likes(page: Int): ApiResult<List<LikeActivityResponse>> = call { api.listLikes(page) }

    /** Clears the likes badge up to [through], the newest like shown. */
    suspend fun likesSeen(through: java.time.OffsetDateTime): ApiResult<Unit> =
        call { api.markLikesSeen(through) }.also { if (it is ApiResult.Success) refreshBadge() }

    /** Who likes one of the caller's own viewings, the whole binge. */
    suspend fun likers(viewingId: Long): ApiResult<List<SocialUserResponse>> = call { api.listViewingLikers(viewingId) }

    suspend fun dismissRecommendation(id: Long): ApiResult<Unit> = call { api.dismissRecommendation(id) }

    suspend fun reportRecommendation(id: Long, reason: ReportReason, note: String?): ApiResult<Unit> =
        call { api.reportRecommendation(id, ReportUser(reason, note?.trim()?.ifEmpty { null })) }

    /** Quizzes the caller may take, 30 a page; about one title when [titleId] is given. */
    suspend fun quizzes(
        titleId: Long?,
        page: Int,
        sort: QuizControllerApi.SortListQuizzes? = null,
        difficulty: QuizLevel? = null,
    ): ApiResult<List<QuizSummaryResponse>> =
        call {
            quizzes.listQuizzes(
                titleId, page, sort,
                difficulty?.let { level -> QuizControllerApi.DifficultyListQuizzes.entries.first { it.value == level.value } },
            )
        }

    suspend fun quiz(id: Long): ApiResult<QuizResponse> = call { quizzes.getQuiz(id) }

    suspend fun answerQuiz(id: Long, answers: List<Int>): ApiResult<QuizResultResponse> =
        call { quizzes.answerQuiz(id, AnswerQuiz(answers)) }.counted(UsageEvent.QUIZ_COMPLETED)

    suspend fun createQuiz(
        titleId: Long,
        questions: List<QuizQuestion>,
        difficulty: QuizLevel,
        upToSeason: Int?,
    ): ApiResult<QuizResponse> =
        call {
            quizzes.createQuiz(
                CreateQuiz(
                    questions = questions,
                    titleId = titleId,
                    difficulty = CreateQuiz.Difficulty.entries.first { it.value == difficulty.value },
                    upToSeason = upToSeason,
                ),
            )
        }.also(::forgetIfRefused).counted(UsageEvent.QUIZ_PUBLISHED)

    /** Changes one of the caller's own quizzes (#151). */
    suspend fun updateQuiz(
        id: Long,
        questions: List<QuizQuestion>,
        difficulty: QuizLevel,
        upToSeason: Int?,
    ): ApiResult<QuizResponse> =
        call {
            quizzes.updateQuiz(
                id,
                UpdateQuiz(
                    questions = questions,
                    difficulty = UpdateQuiz.Difficulty.entries.first { it.value == difficulty.value },
                    upToSeason = upToSeason,
                ),
            )
        }

    /** Rates a quiz the caller took: stars, how hard it felt, or both (#151). */
    suspend fun rateQuiz(id: Long, stars: Int?, difficulty: QuizLevel?): ApiResult<QuizSummaryResponse> =
        call {
            quizzes.rateQuiz(
                id,
                RateQuiz(
                    stars = stars,
                    difficulty = difficulty?.let { level -> RateQuiz.Difficulty.entries.first { it.value == level.value } },
                ),
            )
        }

    /** Flags a quiz, or one question of it (#151). */
    suspend fun flagQuiz(id: Long, questionId: Long?, reason: FlagQuiz.Reason, note: String?): ApiResult<Unit> =
        call { quizzes.flagQuiz(id, FlagQuiz(reason = reason, questionId = questionId, note = note?.trim()?.ifEmpty { null })) }

    suspend fun deleteQuiz(id: Long): ApiResult<Unit> = call { quizzes.deleteQuiz(id) }

    suspend fun reportQuiz(id: Long, reason: ReportReason, note: String?): ApiResult<Unit> =
        call { quizzes.reportQuiz(id, ReportUser(reason, note?.trim()?.ifEmpty { null })) }

    private fun <T> ApiResult<T>.counted(event: UsageEvent): ApiResult<T> =
        also { if (it is ApiResult.Success) onUsage(event) }

    private suspend fun <T> call(block: suspend () -> Response<T>): ApiResult<T> =
        withContext(io) {
            try {
                val response = block()
                val code = if (response.isSuccessful) null else problemCode(response.errorBody()?.string())
                if (code != null) SocialRefusal(response.code(), code) else apiCall { response }
            } catch (e: java.io.IOException) {
                ApiResult.Failure.Offline
            } catch (e: Exception) {
                ApiResult.Failure.Unexpected(null, e.message)
            }
        }

    companion object {
        /** How long the title screen and its sheets trust the remembered status. */
        const val STATUS_MAX_AGE_MILLIS = 5 * 60 * 1000L

        /** The `code` of an RFC 9457 problem body, or null when there is none. */
        internal fun problemCode(body: String?): String? = try {
            body?.let { Json.parseToJsonElement(it).jsonObject["code"]?.jsonPrimitive?.content }
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * The server understood the request and said no, with a reason the screen can
 * name. Codes are listed in the backend's `SocialException`.
 *
 * Carried as an [ApiResult.Failure.Unexpected] so every existing `when` over
 * failures still covers it, with the code where the message would be.
 */
@Suppress("FunctionName")
fun SocialRefusal(status: Int, code: String): ApiResult.Failure = ApiResult.Failure.Unexpected(status, code)

/** The server's reason for refusing a social request, if that is what [this] is. */
val ApiResult.Failure.socialCode: String?
    get() = (this as? ApiResult.Failure.Unexpected)?.message?.takeIf { status != null && it.matches(CODE) }

private val ApiResult.Failure.status: Int?
    get() = (this as? ApiResult.Failure.Unexpected)?.status

private val CODE = Regex("^[a-z_]+$")

/** Codes the screens tell apart. */
object SocialCodes {
    const val DISABLED = "social_disabled"
    const val PROFILE_REQUIRED = "social_profile_required"
    const val GUIDELINES_REQUIRED = "guidelines_not_accepted"
    const val HANDLE_TAKEN = "handle_taken"
    const val HANDLE_INVALID = "handle_invalid"
    const val NAME_INVALID = "name_invalid"
    const val NOT_ALLOWED = "content_not_allowed"
    const val USER_NOT_FOUND = "user_not_found"
    const val CONNECTIONS_PRIVATE = "connections_private"
    const val TOO_MANY_REPORTS = "too_many_reports"
    const val TOO_MANY_FOLLOWS = "too_many_follows"
    const val HIDDEN = "profile_hidden"
    const val BANNED = "social_banned"
    const val TOO_MANY_RECOMMENDATIONS = "too_many_recommendations"
    const val NOTE_INVALID = "note_invalid"
    const val TITLE_NOT_FOUND = "title_not_found"
    const val PROFILE_PRIVATE = "profile_private"
    const val QUIZ_NOT_FOUND = "quiz_not_found"
    const val QUIZ_INVALID = "quiz_invalid"
    const val TOO_MANY_QUIZZES = "too_many_quizzes"
}

/**
 * Requests waiting for an answer plus recommendations and likes not yet seen; 0 without
 * a profile, with Friends switched off, or for a hidden profile.
 */
internal fun badgeCount(status: SocialStatusResponse): Int {
    val own = status.profile ?: return 0
    if (!status.enabled || !own.guidelinesAccepted || own.hidden) return 0
    return own.pendingRequests + own.unseenRecommendations + (own.unseenLikes ?: 0)
}

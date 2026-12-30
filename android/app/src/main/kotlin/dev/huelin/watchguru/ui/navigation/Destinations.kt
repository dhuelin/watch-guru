package dev.huelin.watchguru.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.ui.graphics.vector.ImageVector
import dev.huelin.watchguru.R

/**
 * The five tabs, in bar order.
 *
 * [route] names the tab's nested graph, and [rootRoute] the screen that graph
 * opens on. They are different on purpose: every screen reached from a tab
 * lives inside that tab's graph, so the bar can highlight the tab for any of
 * them by walking the destination's hierarchy, and reselecting a tab can pop
 * back to [rootRoute] without leaving the graph.
 */
enum class TopLevelDestination(
    val route: String,
    @StringRes val label: Int,
    val icon: ImageVector,
) {
    HOME("home", R.string.tab_home, Icons.Outlined.Home),
    SEARCH("search", R.string.tab_search, Icons.Outlined.Search),
    LIBRARY("library", R.string.tab_library, Icons.Outlined.VideoLibrary),
    FRIENDS("friends", R.string.tab_friends, Icons.Outlined.Groups),
    PROFILE("profile", R.string.tab_profile, Icons.Outlined.Person),
    ;

    val rootRoute: String get() = "$route/root"
}

/**
 * The backend's own id for a title, as opposed to the provider's (TMDB's).
 *
 * A type rather than a bare Long because the two used to be confused: search
 * results carry only a provider id, and passing it where a title id was
 * expected opened a 404 -- or, once ids collide, a different title entirely.
 * The only ways to make one are from a response that carries the internal id,
 * so a provider id cannot reach the detail route by accident.
 */
@JvmInline
value class TitleId(val value: Long)

/** Screens reached from within a tab rather than from the bar. */
object Routes {
    const val HISTORY = "history"
    const val STATS = "stats"
    /** One route for every media server; the slug says which. */
    const val MEDIA_SERVER = "server/{service}"
    const val TRAKT = "trakt"
    const val PLEX_ACCOUNT = "plex-account"
    const val IMPORT = "import"
    const val NOTIFICATIONS = "notifications"
    const val MY_SERVICES = "my-services"
    const val SETTINGS = "settings"
    const val DIAGNOSTICS = "settings/diagnostics"

    /** Custom lists (#256), under Library. */
    const val LISTS = "library/lists"
    const val LIST_DETAIL = "library/lists/{listId}"
    /** A list somebody shared (#295); opened from watchguru://lists/shared/{token}. */
    const val SHARED_LIST = "library/lists/shared/{token}"
    const val SHARED_LIST_DEEP_LINK = "watchguru://lists/shared/{token}"

    /** The same list by its web address, an App Link (#256). */
    const val SHARED_LIST_WEB_LINK = "https://watchguru.moonwiselabs.com/l/{token}"

    /** And with the trailing slash the page also answers to. */
    const val SHARED_LIST_WEB_LINK_SLASH = "https://watchguru.moonwiselabs.com/l/{token}/"

    /** A title somebody shared, by its web address (#466): TMDB's kind and number, not our id. */
    const val LINKED_TITLE = "search/shared-title/{kind}/{providerId}"
    const val TITLE_WEB_LINK = "https://watchguru.moonwiselabs.com/t/{kind}/{providerId}"
    const val TITLE_WEB_LINK_SLASH = "https://watchguru.moonwiselabs.com/t/{kind}/{providerId}/"
    const val ARG_TITLE_KIND = "kind"
    const val ARG_PROVIDER_ID = "providerId"
    /** A series, from a widget (#226, #281), and any title from its page on the web; opens under Home. */
    const val TITLE_DEEP_LINK = "watchguru://titles/{titleId}"
    /** The same with one of its episodes open, from a notification (#422). */
    const val EPISODE_DEEP_LINK = "watchguru://titles/{titleId}/episodes/{episodeId}"
    const val ARG_EPISODE_ID = "episodeId"
    /** Coming up on Home, from its widget (#281). MainActivity picks the half. */
    const val COMING_UP_DEEP_LINK = "watchguru://coming-up"

    fun listDetail(listId: Long) = "library/lists/$listId"

    /**
     * Title detail, once per tab that can open it.
     *
     * Prefixed with the tab so the same screen sits inside each tab's graph: a
     * title opened from Library stays under Library in the bar, and Back
     * returns to the list it came from.
     */
    fun titleDetailPattern(tab: TopLevelDestination) = "${tab.route}/title/{$ARG_TITLE_ID}"

    fun titleDetail(tab: TopLevelDestination, titleId: TitleId) = "${tab.route}/title/${titleId.value}"

    fun mediaServer(service: String) = "server/$service"

    /**
     * Quizzes (#90), once per tab like title detail, since a title's quizzes
     * open from its detail screen in whichever tab it is.
     */
    fun quizListPattern(tab: TopLevelDestination) = "${tab.route}/quizzes?$ARG_TITLE_ID={$ARG_TITLE_ID}"

    fun quizList(tab: TopLevelDestination, titleId: Long? = null) =
        if (titleId == null) "${tab.route}/quizzes" else "${tab.route}/quizzes?$ARG_TITLE_ID=$titleId"

    /**
     * A Friends profile opened from a title screen in another tab, so the
     * person stays in that tab's stack. "person", not "user": under Friends
     * the plain route already exists.
     */
    fun titlePersonPattern(tab: TopLevelDestination) = "${tab.route}/person/{$ARG_HANDLE}"

    fun titlePerson(tab: TopLevelDestination, handle: String) = "${tab.route}/person/$handle"

    /** Followers or following of a person opened from another tab's title screen. */
    fun titlePeoplePattern(tab: TopLevelDestination) = "${tab.route}/people/{$ARG_LIST}?handle={$ARG_HANDLE}"

    fun titlePeople(tab: TopLevelDestination, list: String, handle: String) = "${tab.route}/people/$list?handle=$handle"

    fun quizPattern(tab: TopLevelDestination) = "${tab.route}/quiz/{$ARG_QUIZ_ID}"

    fun quiz(tab: TopLevelDestination, quizId: Long) = "${tab.route}/quiz/$quizId"

    fun writeQuizPattern(tab: TopLevelDestination) = "${tab.route}/quiz/new/{$ARG_TITLE_ID}"

    fun writeQuiz(tab: TopLevelDestination, titleId: Long) = "${tab.route}/quiz/new/$titleId"

    fun editQuizPattern(tab: TopLevelDestination) = "${tab.route}/quiz/{$ARG_QUIZ_ID}/edit"

    fun editQuiz(tab: TopLevelDestination, quizId: Long) = "${tab.route}/quiz/$quizId/edit"

    /** Friends (#90). People are addressed by handle, which is URL-safe by construction. */
    const val SOCIAL_EDIT = "friends/edit"

    /** The same screen opened from Profile, so that the tab stays (#455). */
    const val PROFILE_SOCIAL_EDIT = "profile/friends/edit"
    const val SOCIAL_USER = "friends/user/{handle}"

    /** The same profile, from its page on the web (#428). */
    const val SOCIAL_USER_DEEP_LINK = "watchguru://profiles/{handle}"
    const val SOCIAL_PEOPLE = "friends/people/{list}?handle={handle}"
    const val SOCIAL_RECOMMENDATIONS = "friends/recommendations"
    const val SOCIAL_LIKES = "friends/likes"
    fun socialLikers(viewingId: Long) = "friends/likers/$viewingId"

    fun socialUser(handle: String) = "friends/user/$handle"

    fun socialPeople(list: String, handle: String? = null) =
        if (handle == null) "friends/people/$list" else "friends/people/$list?handle=$handle"

    const val ARG_TITLE_ID = "titleId"
    const val ARG_QUIZ_ID = "quizId"
    const val ARG_SERVICE = "service"
    const val ARG_HANDLE = "handle"
    const val ARG_VIEWING_ID = "viewingId"
    const val ARG_LIST = "list"
    const val ARG_LIST_ID = "listId"
    const val ARG_SHARE_TOKEN = "token"

    /** Who liked one of your own viewings (#186); after the ARG_ names it builds on. */
    const val SOCIAL_LIKERS = "friends/likers/{$ARG_VIEWING_ID}"
}

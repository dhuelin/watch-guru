package dev.huelin.watchguru.analytics

import dev.huelin.watchguru.ui.navigation.Routes

/**
 * The name a navigation route is reported under, for Firebase's screen_view.
 *
 * Built from the route *pattern*, never the filled-in route, so no title id or
 * handle reaches Analytics. The tab prefix that title detail and the quiz
 * screens carry, because they sit in every tab's graph, is dropped: "title"
 * opened from Home and from Search is one screen in the reports, which is
 * what "how often is it opened" wants. iOS reports the same names
 * (ScreenName in UsageAnalytics.swift).
 *
 *   home/root               -> home
 *   search/title/{titleId}  -> title
 *   library/quiz/new/{id}   -> quiz/new
 *   friends/user/{handle}   -> friends/user
 *   server/{service}        -> server
 */
object ScreenNames {

    private val tabs = setOf("home", "search", "library", "friends", "profile")

    /**
     * Screens that live in more than one tab's graph (Routes.titleDetailPattern,
     * the quiz routes, and the Friends profile's settings under Profile).
     */
    private val inEveryTab = setOf("title", "quizzes", "quiz", "friends")

    fun forRoute(route: String?): String? {
        // LINKED_TITLE is on the way to a title, which counts itself (#466).
        if (route.isNullOrBlank() || route == Routes.LINKED_TITLE) return null
        val segments = route.substringBefore('?')
            .split('/')
            .filter { it.isNotEmpty() && !it.startsWith('{') }
        val withoutRoot = if (segments.lastOrNull() == "root") segments.dropLast(1) else segments
        val name = if (withoutRoot.size > 1 && withoutRoot[0] in tabs && withoutRoot[1] in inEveryTab) {
            withoutRoot.drop(1)
        } else {
            withoutRoot
        }
        return name.joinToString("/").ifEmpty { null }
    }
}

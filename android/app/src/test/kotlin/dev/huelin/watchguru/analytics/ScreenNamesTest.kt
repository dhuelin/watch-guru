package dev.huelin.watchguru.analytics

import dev.huelin.watchguru.ui.navigation.Routes
import dev.huelin.watchguru.ui.navigation.TopLevelDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The names screens are reported under. They must match iOS (ScreenName in UsageAnalytics.swift). */
class ScreenNamesTest {

    @Test
    fun `a tab root is the tab`() {
        TopLevelDestination.entries.forEach {
            assertEquals(it.route, ScreenNames.forRoute(it.rootRoute))
        }
    }

    @Test
    fun `a screen reached from several tabs has one name and no ids`() {
        TopLevelDestination.entries.forEach { tab ->
            assertEquals("title", ScreenNames.forRoute(Routes.titleDetailPattern(tab)))
            assertEquals("quizzes", ScreenNames.forRoute(Routes.quizListPattern(tab)))
            assertEquals("quiz", ScreenNames.forRoute(Routes.quizPattern(tab)))
            assertEquals("quiz/new", ScreenNames.forRoute(Routes.writeQuizPattern(tab)))
        }
    }

    @Test
    fun `a shared title counts once, on its own screen`() {
        assertNull(ScreenNames.forRoute(Routes.LINKED_TITLE))
    }

    @Test
    fun `other screens`() {
        assertEquals("stats", ScreenNames.forRoute(Routes.STATS))
        assertEquals("server", ScreenNames.forRoute(Routes.MEDIA_SERVER))
        assertEquals("friends/user", ScreenNames.forRoute(Routes.SOCIAL_USER))
        assertEquals("friends/people", ScreenNames.forRoute(Routes.SOCIAL_PEOPLE))
        assertEquals("friends/edit", ScreenNames.forRoute(Routes.SOCIAL_EDIT))
        assertEquals("friends/edit", ScreenNames.forRoute(Routes.PROFILE_SOCIAL_EDIT))
        assertEquals("friends/recommendations", ScreenNames.forRoute(Routes.SOCIAL_RECOMMENDATIONS))
        assertEquals("friends/likes", ScreenNames.forRoute(Routes.SOCIAL_LIKES))
        assertEquals("friends/likers", ScreenNames.forRoute(Routes.SOCIAL_LIKERS))
    }

    /**
     * Every route the app has, against the list in docs/ANALYTICS.md that the
     * iOS ScreenNameTests checks too, so the two apps report the same names.
     */
    @Test
    fun `names match the documented list`() {
        val routes = TopLevelDestination.entries.flatMap { tab ->
            listOf(
                tab.rootRoute,
                Routes.titleDetailPattern(tab),
                Routes.quizListPattern(tab),
                Routes.quizPattern(tab),
                Routes.writeQuizPattern(tab),
            )
        } + listOf(
            Routes.HISTORY, Routes.STATS, Routes.MEDIA_SERVER, Routes.TRAKT, Routes.PLEX_ACCOUNT, Routes.IMPORT,
            Routes.NOTIFICATIONS, Routes.MY_SERVICES, Routes.SOCIAL_EDIT, Routes.PROFILE_SOCIAL_EDIT, Routes.SOCIAL_USER,
            Routes.SOCIAL_PEOPLE, Routes.SOCIAL_RECOMMENDATIONS, Routes.SOCIAL_LIKES, Routes.SOCIAL_LIKERS,
        )
        val documented = setOf(
            "home",
            "search",
            "library",
            "friends",
            "profile",
            "title",
            "quizzes",
            "quiz",
            "quiz/new",
            "friends/user",
            "friends/people",
            "friends/edit",
            "friends/recommendations",
            "friends/likes",
            "friends/likers",
            "history",
            "stats",
            "server",
            "trakt",
            "plex-account",
            "import",
            "notifications",
            "my-services",
        )
        assertEquals(documented, routes.mapNotNull(ScreenNames::forRoute).toSet())
    }

    @Test
    fun `nothing to name`() {
        assertNull(ScreenNames.forRoute(null))
        assertNull(ScreenNames.forRoute(""))
    }
}

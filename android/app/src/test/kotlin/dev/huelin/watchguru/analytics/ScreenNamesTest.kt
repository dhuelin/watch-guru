package dev.huelin.watchguru.analytics

import dev.huelin.watchguru.ui.navigation.Routes
import dev.huelin.watchguru.ui.navigation.TopLevelDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The names screens are reported under. They must match iOS (ScreenNames.swift). */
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
    fun `other screens`() {
        assertEquals("stats", ScreenNames.forRoute(Routes.STATS))
        assertEquals("server", ScreenNames.forRoute(Routes.MEDIA_SERVER))
        assertEquals("friends/user", ScreenNames.forRoute(Routes.SOCIAL_USER))
        assertEquals("friends/people", ScreenNames.forRoute(Routes.SOCIAL_PEOPLE))
        assertEquals("friends/edit", ScreenNames.forRoute(Routes.SOCIAL_EDIT))
        assertEquals("friends/recommendations", ScreenNames.forRoute(Routes.SOCIAL_RECOMMENDATIONS))
    }

    @Test
    fun `nothing to name`() {
        assertNull(ScreenNames.forRoute(null))
        assertNull(ScreenNames.forRoute(""))
    }
}

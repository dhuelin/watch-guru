package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.models.AppVersionResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The update prompt (#327): when it blocks, when it suggests, and when it stays quiet. */
class AppUpdateTest {

    private val store = "https://play.google.com/store/apps/details?id=dev.huelin.watchguru"
    private fun versions(minimum: String?, recommended: String?) =
        AppVersionResponse(minimumVersion = minimum, recommendedVersion = recommended, storeUrl = null)

    @Test
    fun versionsCompareNumberByNumber() {
        assertTrue(AppVersion.isOlder("1.9", "1.10"))
        assertFalse(AppVersion.isOlder("1.2.0", "1.2"))
        assertFalse(AppVersion.isOlder("2.0", "1.99.9"))
        assertTrue(AppVersion.isOlder("1.0.1", "1.0.2"))
    }

    @Test
    fun belowTheMinimumTheAppMustBeUpdated() {
        assertEquals(UpdateNeed.Required(store), AppUpdate.decide(versions("1.2.0", null), "1.1.9", null, store))
        assertEquals(UpdateNeed.None, AppUpdate.decide(versions("1.0.0", null), "1.0", null, store))
        assertEquals(UpdateNeed.None, AppUpdate.decide(versions("1.0.1", null), "1.0.1-debug", null, store))
    }

    @Test
    fun belowTheRecommendedVersionItSuggestsOncePerVersion() {
        assertEquals(UpdateNeed.Recommended("1.3", store), AppUpdate.decide(versions(null, "1.3"), "1.2", null, store))
        assertEquals(UpdateNeed.None, AppUpdate.decide(versions(null, "1.3"), "1.2", "1.3", store))
        assertEquals(UpdateNeed.Recommended("1.4", store), AppUpdate.decide(versions(null, "1.4"), "1.2", "1.3", store))
    }

    @Test
    fun anUpToDateAppSaysNothing() {
        assertEquals(UpdateNeed.None, AppUpdate.decide(versions("1.0", "1.1"), "1.1", null, store))
        assertEquals(UpdateNeed.None, AppUpdate.decide(versions(null, null), "0.1", null, store))
    }
}

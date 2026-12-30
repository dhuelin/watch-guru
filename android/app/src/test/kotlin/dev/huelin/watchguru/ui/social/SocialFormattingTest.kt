package dev.huelin.watchguru.ui.social

import dev.huelin.watchguru.api.models.HandleCheckResponse
import dev.huelin.watchguru.api.models.Visibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialFormattingTest {

    @Test
    fun `a handle is cleaned as it is typed`() {
        assertEquals("walt_white", cleanHandle("@Walt_White"))
        assertEquals("waltwhite99", cleanHandle(" walt white 99! "))
        assertEquals("a".repeat(30), cleanHandle("a".repeat(40)))
        assertEquals("jrgen", cleanHandle("Jürgen"))
    }

    @Test
    fun `the avatar shows the first character a reader would see`() {
        assertEquals("W", initial("walter"))
        assertEquals("É", initial("  émile"))
        assertEquals("#", initial("   "))
        // A whole emoji, not half of a surrogate pair.
        assertEquals("🎬", initial("🎬 Film club"))
    }

    @Test
    fun `a name is cut at whole code points`() {
        assertEquals("abc", "abc".takeCodePoints(50))
        // 49 letters and an emoji fit; the emoji is never split.
        val name = "a".repeat(49) + "🎬🎬"
        assertEquals("a".repeat(49) + "🎬", name.takeCodePoints(50))
    }

    @Test
    fun `a profile is not saved with a visibility this build does not know`() {
        // #438: the server would refuse it each time, whatever else was changed.
        val form = EditSocialProfileViewModel.Form(handle = "walt", name = "Walt")
        assertTrue(form.complete(null))
        assertFalse(form.copy(visibility = Visibility.unknown_default_open_api).complete(null))
        assertFalse(form.complete(HandleCheckResponse.Result.TAKEN))
        assertFalse(form.copy(name = " ").complete(null))
    }
}

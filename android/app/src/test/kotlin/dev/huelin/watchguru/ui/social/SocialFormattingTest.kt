package dev.huelin.watchguru.ui.social

import org.junit.Assert.assertEquals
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
}

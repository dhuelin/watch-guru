package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageTest {

    @Test
    fun `each language is named in its own language`() {
        assertEquals("Deutsch", AppLanguage.name("de"))
        assertEquals("English", AppLanguage.name("en"))
    }

    @Test
    fun `a language that names itself in lower case is capitalised`() {
        assertEquals("Français", AppLanguage.name("fr"))
    }
}

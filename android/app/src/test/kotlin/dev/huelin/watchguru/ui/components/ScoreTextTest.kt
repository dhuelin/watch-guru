package dev.huelin.watchguru.ui.components

import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** Scores in the reader's own number format (#459). */
class ScoreTextTest {

    @Test
    fun `the decimal sign is the language's`() {
        assertEquals("7.8", scoreText(BigDecimal("7.80"), Locale.US))
        assertEquals("7,8", scoreText(BigDecimal("7.80"), Locale.GERMANY))
        assertEquals("7,8", scoreText(BigDecimal("7.80"), Locale.FRANCE))
        assertEquals("7,8", scoreText(BigDecimal("7.80"), Locale.forLanguageTag("pt-BR")))
    }

    @Test
    fun `always one decimal`() {
        assertEquals("8.0", scoreText(BigDecimal("8.00"), Locale.US))
        assertEquals("7.9", scoreText(BigDecimal("7.85"), Locale.US))
        assertEquals("10.0", scoreText(BigDecimal.TEN, Locale.US))
    }
}

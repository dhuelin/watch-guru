package dev.huelin.watchguru.ui.components

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/**
 * A score out of ten as the reader's language writes it, always with one
 * decimal: "7.8", "8.0", in German "7,8" (#459). iOS does the same.
 */
internal fun scoreText(score: BigDecimal, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
        roundingMode = RoundingMode.HALF_UP
    }.format(score)

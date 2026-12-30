package dev.huelin.watchguru.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The days a viewing can have: nobody has watched anything tomorrow. Refusing
 * the future in the picker is kinder than a server error after the fact, and
 * it is the only bound worth having: films can be rewatched decades after they
 * came out.
 */
@OptIn(ExperimentalMaterial3Api::class)
internal class DatesUntil(private val today: LocalDate) : SelectableDates {

    // The picker works in UTC midnights.
    override fun isSelectableDate(utcTimeMillis: Long): Boolean =
        !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isAfter(today)

    override fun isSelectableYear(year: Int): Boolean = year <= today.year
}

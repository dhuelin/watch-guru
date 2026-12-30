package dev.huelin.watchguru.data

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The monthly wrap on Up Next (#257): when it shows, and which month's card
 * was hidden, kept on this device.
 */
@Singleton
class WrapStore(private val prefs: SharedPreferences) {

    @Inject
    constructor(@ApplicationContext context: Context) :
        this(context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))

    /** The month whose card was hidden ("2026-11"), or null. */
    val dismissed: String? get() = prefs.getString(KEY_DISMISSED, null)

    fun dismiss(year: Int, month: Int) {
        prefs.edit().putString(KEY_DISMISSED, key(year, month)).apply()
    }

    companion object {
        // The same file as the layouts and appearance: this device's settings.
        private const val FILE_NAME = "watch_guru_settings"
        private const val KEY_DISMISSED = "wrap_dismissed"

        /**
         * The days of a month the card shows on: long enough to be seen by
         * somebody who opens the app weekly, short enough to stay about
         * "last month".
         */
        val SHOWN_DAYS = 1..7

        fun isShown(today: LocalDate): Boolean = today.dayOfMonth in SHOWN_DAYS

        /** What a dismissal is remembered under: one month's card, not all. */
        fun key(year: Int, month: Int): String = String.format(java.util.Locale.ROOT, "%04d-%02d", year, month)

        /** The month before [today] on this phone's calendar, as [key] writes it. */
        fun previousMonthKey(today: LocalDate): String = today.minusMonths(1).let { key(it.year, it.monthValue) }
    }
}

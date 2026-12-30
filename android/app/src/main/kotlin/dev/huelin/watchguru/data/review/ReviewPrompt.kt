package dev.huelin.watchguru.data.review

import android.content.Context

/**
 * When to ask for a Play Store rating (#255): at a happy moment, rarely.
 *
 * A happy moment is closing the log sheet after rating an episode 4 stars or
 * more (8 of 10), or with a streak of a week or longer; rating a film that
 * high; or marking the last episode there is of a series on Up Next, once its
 * Undo has gone (#430). Even then the app only
 * asks when somebody has used it for a while (3 days, 10 logged viewings), not
 * within 120 days of the last ask, and once per version. Play adds its own
 * quota and may show nothing at all; the app never knows, so it never asks
 * twice in a row hoping for a dialog.
 *
 * The same rules live in the iOS app's `ReviewPrompt`.
 */
class ReviewPrompt(
    private val store: Store,
    private val now: () -> Long = System::currentTimeMillis,
    private val version: String,
) {

    /** Where the counters live: SharedPreferences in the app, a map in tests. */
    interface Store {
        fun getLong(key: String): Long?
        fun putLong(key: String, value: Long)
        fun getString(key: String): String?
        fun putString(key: String, value: String)
    }

    /**
     * Counts one viewing the user recorded, wherever they did
     * (`OfflineRepository`). A season or a catch-up is one action and counts once.
     */
    fun record() {
        if (store.getLong(FIRST_SEEN) == null) store.putLong(FIRST_SEEN, now())
        store.putLong(LOGS, (store.getLong(LOGS) ?: 0) + 1)
    }

    /** Whether anything has ever been recorded on this phone. */
    fun hasRecorded(): Boolean = (store.getLong(LOGS) ?: 0) > 0

    /**
     * Whether to ask now, on Done in the log sheet: a deliberate end of a
     * task, never in the middle of a binge (Next). Answering yes files the
     * ask, whether or not Play then shows anything.
     */
    fun shouldAsk(rating: Int?, streak: Int?): Boolean {
        val happy = (rating ?: 0) >= HAPPY_RATING || (streak ?: 0) >= HAPPY_STREAK
        return happy && shouldAsk()
    }

    /**
     * The same at a moment that is happy by itself: a series watched to its
     * end, a film rated high.
     */
    fun shouldAsk(): Boolean {
        val today = now()
        if ((store.getLong(LOGS) ?: 0) < MINIMUM_LOGS) return false
        val firstSeen = store.getLong(FIRST_SEEN) ?: return false
        if (today - firstSeen < MINIMUM_DAYS_INSTALLED * DAY) return false
        val lastAsked = store.getLong(LAST_ASKED)
        if (lastAsked != null && today - lastAsked < DAYS_BETWEEN_ASKS * DAY) return false
        if (store.getString(LAST_VERSION) == version) return false

        store.putLong(LAST_ASKED, today)
        store.putString(LAST_VERSION, version)
        return true
    }

    companion object {
        const val MINIMUM_DAYS_INSTALLED = 3L
        const val MINIMUM_LOGS = 10L
        const val DAYS_BETWEEN_ASKS = 120L
        const val HAPPY_RATING = 8
        const val HAPPY_STREAK = 7
        private const val DAY = 86_400_000L

        private const val FIRST_SEEN = "first_seen"
        private const val LOGS = "logs"
        private const val LAST_ASKED = "last_asked"
        private const val LAST_VERSION = "last_version"

        /** The app's instance, kept in its own preferences file. */
        fun forApp(context: Context, version: String): ReviewPrompt {
            val prefs = context.getSharedPreferences("review_prompt", Context.MODE_PRIVATE)
            return ReviewPrompt(
                store = object : Store {
                    override fun getLong(key: String) = if (prefs.contains(key)) prefs.getLong(key, 0) else null
                    override fun putLong(key: String, value: Long) = prefs.edit().putLong(key, value).apply()
                    override fun getString(key: String) = prefs.getString(key, null)
                    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
                },
                version = version,
            )
        }
    }
}

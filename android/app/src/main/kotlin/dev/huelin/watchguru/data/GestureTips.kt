package dev.huelin.watchguru.data

/**
 * The one-time tips for gestures nothing on screen shows (#336): swiping or
 * touching and holding an episode, touching and holding a title in Library.
 *
 * The same rules as iOS's TipKit tips: a tip waits until the person has used
 * its screen on [VISITS] different days, so a first look, or a first
 * afternoon, is never covered by advice;
 * once shown it stays until closed or until its gesture is used; and a second
 * tip waits a day after the first, so no screen ever shows two and nobody
 * gets a run of them. Kept on this device, like the layout choice.
 *
 * Pure rules over a [Storage], so they are tested on a plain JVM; the app's
 * instance (GestureTipStore) keeps them in SharedPreferences.
 */
class GestureTips(
    private val storage: Storage,
    private val usage: UsageReporter = UsageReporter.NONE,
    private val now: () -> Long = System::currentTimeMillis,
    /** Today as a day number in the person's time zone. */
    private val today: () -> Long = { java.time.LocalDate.now().toEpochDay() },
) {

    /** Where the counts live: a key per number, all starting at 0. */
    interface Storage {
        fun get(key: String): Long

        fun put(key: String, value: Long)
    }

    /**
     * A visit to [tip]'s screen. True when the tip should show on this visit;
     * the answer holds for the whole visit, so a tip does not appear halfway.
     */
    fun visit(tip: UsageEvent.Tip): Boolean {
        if (storage.get(doneKey(tip)) != 0L) return false
        val shownAt = storage.get(shownKey(tip))
        if (shownAt != 0L) return true
        // At most one visit a day: going into a title and back, switching
        // tabs or turning the phone is not a visit of its own. Stored plus one,
        // since an unset key reads as 0.
        val day = today() + 1
        if (storage.get(dayKey(tip)) == day) return false
        storage.put(dayKey(tip), day)
        val visits = storage.get(visitsKey(tip)) + 1
        storage.put(visitsKey(tip), visits)
        if (visits < VISITS) return false
        val lastOther = UsageEvent.Tip.entries.filter { it != tip }.maxOfOrNull { storage.get(shownKey(it)) } ?: 0L
        if (lastOther != 0L && now() - lastOther < DAY_MS) return false
        storage.put(shownKey(tip), now())
        return true
    }

    /** The tip's card is on screen: `tip_shown`, once per tip and device. */
    fun shown(tip: UsageEvent.Tip) {
        if (storage.get(loggedKey(tip)) != 0L) return
        storage.put(loggedKey(tip), 1)
        usage.log(UsageEvent.tipShown(tip))
    }

    /** The tip's close button. */
    fun close(tip: UsageEvent.Tip) = finish(tip, UsageEvent.TipOutcome.CLOSED)

    /**
     * The gesture the tip is about was used. Someone who found it alone never
     * needs the tip, so it is never shown after this either.
     */
    fun used(tip: UsageEvent.Tip) = finish(tip, UsageEvent.TipOutcome.USED)

    private fun finish(tip: UsageEvent.Tip, outcome: UsageEvent.TipOutcome) {
        if (storage.get(doneKey(tip)) != 0L) return
        storage.put(doneKey(tip), 1)
        // Only a tip that was on screen has an outcome worth counting.
        if (storage.get(loggedKey(tip)) != 0L) usage.log(UsageEvent.tipClosed(tip, outcome))
    }

    private fun visitsKey(tip: UsageEvent.Tip) = "tip_${tip.value}_visits"

    private fun shownKey(tip: UsageEvent.Tip) = "tip_${tip.value}_shown_at"

    private fun doneKey(tip: UsageEvent.Tip) = "tip_${tip.value}_done"

    private fun dayKey(tip: UsageEvent.Tip) = "tip_${tip.value}_visit_day"

    private fun loggedKey(tip: UsageEvent.Tip) = "tip_${tip.value}_logged"

    companion object {
        /** The day of use a tip first shows on. */
        const val VISITS = 3L

        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}

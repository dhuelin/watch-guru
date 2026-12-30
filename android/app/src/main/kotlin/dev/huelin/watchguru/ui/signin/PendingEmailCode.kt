package dev.huelin.watchguru.ui.signin

import androidx.lifecycle.SavedStateHandle

/**
 * The code step of an email sign-up or reset, kept while the person is in
 * their mail app: Android may end the process meanwhile (#444).
 *
 * In the view model's saved state, like the pending Apple sign-in. Never the
 * password and never the code: a sign-up asks for its password once more.
 */
class PendingEmailCode(private val saved: SavedStateHandle) {

    /**
     * @property verifier what the mailed code belongs to; see `DeviceProof`
     * @property sentAt when the last code was asked for, on the flow's clock
     */
    class Waiting(
        val step: EmailSignIn.Step,
        val email: String,
        val verifier: String,
        val sentAt: Long,
        val codesAsked: Int,
        val wrongCodes: Int,
    )

    fun save(waiting: Waiting) {
        saved[KEY_STEP] = waiting.step.name
        saved[KEY_EMAIL] = waiting.email
        saved[KEY_VERIFIER] = waiting.verifier
        saved[KEY_SENT] = waiting.sentAt
        saved[KEY_ASKED] = waiting.codesAsked
        saved[KEY_WRONG] = waiting.wrongCodes
    }

    /** What was kept, or null when there is nothing or its code has run out by [now]. */
    fun load(now: Long): Waiting? {
        val sent = saved.get<Long>(KEY_SENT) ?: return null
        // The clock counts from the phone's start: a later time is from before a restart.
        if (now < sent || now - sent >= EmailSignIn.CODE_LIFETIME_MS) {
            clear()
            return null
        }
        return Waiting(
            step = EmailSignIn.Step.entries.firstOrNull { it.name == saved.get<String>(KEY_STEP) } ?: return null,
            email = saved.get<String>(KEY_EMAIL) ?: return null,
            verifier = saved.get<String>(KEY_VERIFIER) ?: return null,
            sentAt = sent,
            codesAsked = saved.get<Int>(KEY_ASKED) ?: 1,
            wrongCodes = saved.get<Int>(KEY_WRONG) ?: 0,
        )
    }

    fun clear() {
        listOf(KEY_STEP, KEY_EMAIL, KEY_VERIFIER, KEY_SENT, KEY_ASKED, KEY_WRONG).forEach { saved.remove<Any>(it) }
    }

    private companion object {
        const val KEY_STEP = "email_code_step"
        const val KEY_EMAIL = "email_code_address"
        const val KEY_VERIFIER = "email_code_verifier"
        const val KEY_SENT = "email_code_sent"
        const val KEY_ASKED = "email_code_asked"
        const val KEY_WRONG = "email_code_wrong"
    }
}

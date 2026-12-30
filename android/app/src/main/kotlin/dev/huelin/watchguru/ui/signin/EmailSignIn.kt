package dev.huelin.watchguru.ui.signin

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.DeviceProof
import dev.huelin.watchguru.data.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Sign up, sign in and reset a password with an email address (#213).
 *
 * Every route ends with a session from the server, handed to [finish]; a new
 * account or a new password exists only once the six-digit code the server
 * mailed comes back (docs/AUTHENTICATION.md). No Android types, so it is
 * tested on the JVM.
 *
 * A code is good only in the flow that asked for it: [proof] goes along
 * with every request for a code and with every code. It lives as long as
 * this flow does, so a code asked for again here works, and one from an
 * earlier flow, or from somebody else, does not. A flow whose process was
 * ended while the code was read goes on from [waiting] (#444).
 */
class EmailSignIn(
    private val sessions: SessionRepository,
    private val scope: CoroutineScope,
    /** The code step to go on with after the process was ended, or null to begin at signing in. */
    waiting: PendingEmailCode.Waiting? = null,
    private val proof: DeviceProof = waiting?.let { DeviceProof(it.verifier) } ?: DeviceProof.make(),
    /** Seconds before another code can be asked for: an address is sent only a few. */
    private val resendPause: Int = 30,
    /** Milliseconds that go on while the app is away; the app hands in the phone's own clock. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Told what to keep in case the process is ended; null once no code is good any more. */
    private val keep: (PendingEmailCode.Waiting?) -> Unit = {},
    private val finish: suspend (SessionRepository.SignedIn) -> Unit,
) {

    enum class Step {
        SIGN_IN,
        SIGN_UP,

        /** Enter the code mailed after signing up. */
        VERIFY,

        /** Ask for a code to set a new password. */
        FORGOT,

        /** Enter that code and the new password. */
        RESET,
    }

    /**
     * A refusal in the app's words.
     *
     * @param count set when [text] is a plural, for its number
     * @param more a second sentence
     */
    data class Message(val text: Int, val count: Int? = null, @StringRes val more: Int? = null)

    data class State(
        val step: Step = Step.SIGN_IN,
        val email: String = "",
        val password: String = "",
        val code: String = "",
        val busy: Boolean = false,
        val error: Message? = null,
        /** A quiet confirmation, such as a code sent again. */
        @StringRes val notice: Int? = null,
        /** How many codes were asked for in this flow. */
        val codesAsked: Int = 0,
        /** When the last code was asked for; null once its tries are spent. */
        val codeSentAt: Long? = null,
        /** Wrong codes since then. Each counts against every code of this flow that is still open. */
        val wrongCodes: Int = 0,
        /** Whether "Discard this code?" shows. Here, so that it goes with the flow. */
        val asksToDiscard: Boolean = false,
        /** Seconds until another code can be asked for. */
        val resendIn: Int = 0,
        /**
         * Whether the code step asks for the sign-up's password once more: it
         * goes along with the code, and is not kept when the process ends.
         */
        val asksPassword: Boolean = false,
        /** Set once a session arrived, just before the dialog closes. */
        val signedIn: Boolean = false,
    ) {
        val trimmedEmail: String get() = email.trim()
        private val digits: String get() = code.filter(Char::isDigit)

        /** Whether a code is on its way, good only as long as this flow is open. */
        val awaitsCode: Boolean get() = step == Step.VERIFY || step == Step.RESET

        private val longEnough: Boolean get() = password.codePointCount(0, password.length) >= MIN_LENGTH

        /** Whether the main button can do anything yet. */
        val canSubmit: Boolean
            get() = !busy && '@' in trimmedEmail && when (step) {
                Step.SIGN_IN -> password.isNotEmpty()
                Step.SIGN_UP -> longEnough
                Step.VERIFY -> digits.length == 6 && longEnough
                Step.FORGOT -> true
                Step.RESET -> digits.length == 6 && longEnough
            }

        /** Whether asking for another code can do anything. A sign-up asks with its password. */
        val canResend: Boolean get() = !busy && resendIn == 0 && (step != Step.VERIFY || longEnough)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var countdown: Job? = null

    init {
        if (waiting != null) {
            _state.value = State(
                step = waiting.step,
                email = waiting.email,
                codesAsked = waiting.codesAsked,
                codeSentAt = waiting.sentAt,
                wrongCodes = waiting.wrongCodes,
                asksPassword = waiting.step == Step.VERIFY,
                resendIn = secondsLeft(waiting.sentAt),
            )
            countDown(waiting.sentAt)
        }
    }

    fun onEmail(value: String) = _state.update { it.copy(email = value, error = null) }

    fun onPassword(value: String) = _state.update { it.copy(password = value, error = null) }

    /** Digits only, at most six: what a pasted or autofilled code reduces to. */
    fun onCode(value: String) = _state.update { it.copy(code = value.filter(Char::isDigit).take(6), error = null) }

    /** The code as it is typed or filled in: the last digit confirms it, where nothing else is asked for. */
    fun enterCode(value: String) {
        val before = _state.value.code.length
        onCode(value)
        val now = _state.value
        if (now.step == Step.VERIFY && !now.asksPassword && before < 6 && now.code.length == 6) submit()
    }

    fun askToDiscard(asks: Boolean) = _state.update { it.copy(asksToDiscard = asks) }

    fun show(step: Step) = _state.update {
        it.copy(
            step = step,
            password = if (step == Step.SIGN_UP || step == Step.FORGOT) "" else it.password,
            error = null,
            notice = null,
        )
    }

    fun submit() {
        val current = _state.value
        if (!current.canSubmit) return
        _state.update { it.copy(busy = true, error = null, notice = null) }
        scope.launch {
            val email = current.trimmedEmail
            when (current.step) {
                Step.SIGN_IN -> session(sessions.signIn(email, current.password))
                Step.SIGN_UP -> moveOn(sessions.signUp(email, current.password, proof), Step.VERIFY)
                Step.VERIFY -> session(sessions.verifyEmail(email, current.code, current.password, proof))
                Step.FORGOT -> moveOn(sessions.requestPasswordReset(email, proof), Step.RESET, clearPassword = true)
                Step.RESET -> session(sessions.resetPassword(email, current.code, current.password, proof))
            }
        }
    }

    /** Mails the code again: for signing up with the password still in hand, or for a reset. */
    fun resendCode() {
        val current = _state.value
        if (!current.canResend) return
        _state.update { it.copy(busy = true, error = null, notice = null) }
        scope.launch {
            val result = if (current.step == Step.VERIFY) {
                sessions.signUp(current.trimmedEmail, current.password, proof)
            } else {
                sessions.requestPasswordReset(current.trimmedEmail, proof)
            }
            when (result) {
                is ApiResult.Success -> {
                    // The old code's digits are in the way of the new one.
                    _state.update { it.copy(busy = false, code = "", notice = R.string.email_signin_code_resent) }
                    codeSent()
                }
                is ApiResult.Failure -> refused(result)
            }
        }
    }

    /** One more code is on its way. */
    private fun codeSent() {
        val sent = now()
        _state.update { it.copy(codesAsked = it.codesAsked + 1, codeSentAt = sent, wrongCodes = 0, resendIn = resendPause) }
        countDown(sent)
        remember()
    }

    private fun secondsLeft(sent: Long): Int = (resendPause - (now() - sent) / 1_000).coerceAtLeast(0).toInt()

    /** Counted from the clock: ticks stop while the person reads the mail. */
    private fun countDown(sent: Long) {
        countdown?.cancel()
        countdown = scope.launch {
            while (_state.value.resendIn > 0) {
                delay(1_000)
                _state.update { it.copy(resendIn = secondsLeft(sent)) }
            }
        }
    }

    /** Hands [keep] the code step as it stands. */
    private fun remember() {
        val current = _state.value
        val sent = current.codeSentAt
        keep(
            if (current.awaitsCode && sent != null) {
                PendingEmailCode.Waiting(
                    step = current.step,
                    email = current.trimmedEmail,
                    verifier = proof.verifier,
                    sentAt = sent,
                    codesAsked = current.codesAsked,
                    wrongCodes = current.wrongCodes,
                )
            } else {
                null
            },
        )
    }

    private fun refused(failure: ApiResult.Failure) {
        val reason = if (_state.value.awaitsCode) (failure as? ApiResult.Failure.Unexpected)?.message else null
        val spent = reason == "too_many_attempts"
        val wrong = _state.value.wrongCodes + if (reason == "invalid_code") 1 else 0
        // Told to ask for a new code: then it must be possible.
        if (spent) countdown?.cancel()
        val time = now()
        _state.update {
            val codeWorks = it.codeSentAt?.let { sent -> time - sent < CODE_LIFETIME_MS } == true
            it.copy(
                busy = false,
                error = message(failure, it.step, it.codesAsked, codeWorks, it.asksPassword),
                // The server says so only at the try after the last one.
                codeSentAt = if (spent || wrong >= CODE_TRIES) null else it.codeSentAt,
                wrongCodes = wrong,
                resendIn = if (spent) 0 else it.resendIn,
            )
        }
        remember()
    }

    private suspend fun session(result: ApiResult<SessionRepository.SignedIn>) {
        when (result) {
            is ApiResult.Success -> {
                // Before finish closes the dialog, which reads it to let the
                // password manager save what was typed.
                _state.update { it.copy(signedIn = true) }
                finish(result.value)
                _state.update { it.copy(busy = false) }
            }
            is ApiResult.Failure -> refused(result)
        }
    }

    private fun moveOn(result: ApiResult<Unit>, next: Step, clearPassword: Boolean = false) {
        when (result) {
            is ApiResult.Success -> {
                _state.update {
                    it.copy(
                        busy = false,
                        step = next,
                        code = "",
                        password = if (clearPassword) "" else it.password,
                    )
                }
                codeSent()
            }
            is ApiResult.Failure -> refused(result)
        }
    }

    companion object {
        /** The shortest password the server takes; it checks again. */
        const val MIN_LENGTH = 8

        /** The wrong tries a code takes (docs/AUTHENTICATION.md). */
        private const val CODE_TRIES = 3

        /** How long the server takes a code (docs/AUTHENTICATION.md). */
        const val CODE_LIFETIME_MS = 15 * 60 * 1_000L

        /**
         * The server's reason in the app's words.
         *
         * @param codeWorks whether a code sent earlier can still be good
         * @param passwordTyped whether the password was typed again beside the code: the server
         *   does not say which of the two was wrong
         */
        fun message(
            failure: ApiResult.Failure,
            step: Step = Step.VERIFY,
            codesAsked: Int = 1,
            codeWorks: Boolean = step == Step.VERIFY || step == Step.RESET,
            passwordTyped: Boolean = false,
        ): Message {
            if (failure is ApiResult.Failure.Offline) return Message(R.string.error_offline)
            val refusal = failure as? ApiResult.Failure.Unexpected
            return when (refusal?.message) {
                "invalid_email" -> Message(R.string.email_signin_error_invalid_email)
                "weak_password" -> Message(R.string.email_signin_error_weak_password)
                "invalid_code" -> Message(
                    if (passwordTyped) {
                        R.string.email_signin_error_code_or_password
                    } else {
                        R.string.email_signin_error_invalid_code
                    },
                    more = if (codesAsked > 1) R.string.email_signin_newest_code else null,
                )
                "invalid_credentials" -> Message(R.string.email_signin_error_invalid_credentials)
                // Wrong passwords pause signing in; wrong codes spend the code.
                "too_many_attempts" -> if (step == Step.SIGN_IN) {
                    later(
                        refusal.retryAfter,
                        R.string.email_signin_error_too_many_sign_in,
                        R.plurals.email_signin_error_too_many_sign_in_minutes,
                        R.plurals.email_signin_error_too_many_sign_in_hours,
                    )
                } else {
                    Message(R.string.email_signin_error_too_many_attempts)
                }
                // The address has been sent its share of codes for now. A code already here may still work.
                "too_many_codes" -> later(
                    refusal.retryAfter,
                    R.string.email_signin_error_too_many_codes,
                    R.plurals.email_signin_error_too_many_codes_minutes,
                    R.plurals.email_signin_error_too_many_codes_hours,
                ).copy(more = if (codeWorks) R.string.email_signin_code_still_works else null)
                "account_conflict" -> Message(R.string.email_signin_error_account_conflict)
                else -> Message(R.string.email_signin_error_generic)
            }
        }

        /** Rounded up, so that nobody is sent back too early: to a minute, five minutes or an hour. */
        private fun later(
            seconds: Long?,
            @StringRes unknown: Int,
            @PluralsRes inMinutes: Int,
            @PluralsRes inHours: Int,
        ): Message {
            if (seconds == null) return Message(unknown)
            val minutes = (seconds + 59) / 60
            return when {
                minutes <= 5 -> Message(inMinutes, count = minutes.toInt())
                minutes <= 55 -> Message(inMinutes, count = ((minutes + 4) / 5 * 5).toInt())
                else -> Message(inHours, count = ((minutes + 59) / 60).toInt())
            }
        }
    }
}

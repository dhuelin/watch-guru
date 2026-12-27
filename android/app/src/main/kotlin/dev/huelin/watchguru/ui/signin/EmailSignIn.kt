package dev.huelin.watchguru.ui.signin

import androidx.annotation.StringRes
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.DeviceProof
import dev.huelin.watchguru.data.SessionRepository
import kotlinx.coroutines.CoroutineScope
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
 * earlier flow, or from somebody else, does not.
 */
class EmailSignIn(
    private val sessions: SessionRepository,
    private val scope: CoroutineScope,
    private val proof: DeviceProof = DeviceProof.make(),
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

    data class State(
        val step: Step = Step.SIGN_IN,
        val email: String = "",
        val password: String = "",
        val code: String = "",
        val busy: Boolean = false,
        @StringRes val error: Int? = null,
        /** A quiet confirmation, such as a code sent again. */
        @StringRes val notice: Int? = null,
        /** Set once a session arrived, just before the dialog closes. */
        val signedIn: Boolean = false,
    ) {
        val trimmedEmail: String get() = email.trim()
        private val digits: String get() = code.filter(Char::isDigit)

        /** Whether the main button can do anything yet. */
        val canSubmit: Boolean
            get() = !busy && '@' in trimmedEmail && when (step) {
                Step.SIGN_IN -> password.isNotEmpty()
                Step.SIGN_UP -> password.codePointCount(0, password.length) >= MIN_LENGTH
                Step.VERIFY -> digits.length == 6
                Step.FORGOT -> true
                Step.RESET -> digits.length == 6 && password.codePointCount(0, password.length) >= MIN_LENGTH
            }

        /** Whether asking for another code can do anything. */
        val canResend: Boolean get() = !busy
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun onEmail(value: String) = _state.update { it.copy(email = value, error = null) }

    fun onPassword(value: String) = _state.update { it.copy(password = value, error = null) }

    /** Digits only, at most six: what a pasted or autofilled code reduces to. */
    fun onCode(value: String) = _state.update { it.copy(code = value.filter(Char::isDigit).take(6), error = null) }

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
            _state.update {
                when (result) {
                    is ApiResult.Success -> it.copy(busy = false, notice = R.string.email_signin_code_resent)
                    is ApiResult.Failure -> it.copy(busy = false, error = message(result, current.step))
                }
            }
        }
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
            is ApiResult.Failure -> _state.update { it.copy(busy = false, error = message(result, it.step)) }
        }
    }

    private fun moveOn(result: ApiResult<Unit>, next: Step, clearPassword: Boolean = false) {
        _state.update {
            when (result) {
                is ApiResult.Success -> it.copy(
                    busy = false,
                    step = next,
                    code = "",
                    password = if (clearPassword) "" else it.password,
                )
                is ApiResult.Failure -> it.copy(busy = false, error = message(result, it.step))
            }
        }
    }

    companion object {
        /** The shortest password the server takes; it checks again. */
        const val MIN_LENGTH = 8

        /** The server's reason in the app's words. */
        @StringRes
        fun message(failure: ApiResult.Failure, step: Step = Step.VERIFY): Int = when (failure) {
            ApiResult.Failure.Offline -> R.string.error_offline
            is ApiResult.Failure.Unexpected -> when (failure.message) {
                "invalid_email" -> R.string.email_signin_error_invalid_email
                "weak_password" -> R.string.email_signin_error_weak_password
                "invalid_code" -> R.string.email_signin_error_invalid_code
                "invalid_credentials" -> R.string.email_signin_error_invalid_credentials
                // Wrong passwords pause signing in; wrong codes spend the code.
                "too_many_attempts" -> if (step == Step.SIGN_IN) {
                    R.string.email_signin_error_too_many_sign_in
                } else {
                    R.string.email_signin_error_too_many_attempts
                }
                // The address has been sent its share of codes for now. A code already here still works.
                "too_many_codes" -> R.string.email_signin_error_too_many_codes
                "account_conflict" -> R.string.email_signin_error_account_conflict
                else -> R.string.email_signin_error_generic
            }
            else -> R.string.email_signin_error_generic
        }
    }
}

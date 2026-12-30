package dev.huelin.watchguru.ui.signin

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.browser.customtabs.CustomTabsIntent
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.api.models.UpdateProfile
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.AppUpdate
import dev.huelin.watchguru.data.AppleCallback
import dev.huelin.watchguru.data.AppleCallbacks
import dev.huelin.watchguru.data.AppleSignIn
import dev.huelin.watchguru.data.DeviceRegistrar
import dev.huelin.watchguru.data.GoogleSignIn
import dev.huelin.watchguru.data.LocalDataCleaner
import dev.huelin.watchguru.data.PendingAppleSignIn
import dev.huelin.watchguru.data.SessionEnd
import dev.huelin.watchguru.data.SessionEvents
import dev.huelin.watchguru.data.SessionRepository
import dev.huelin.watchguru.data.SessionStart
import dev.huelin.watchguru.data.SignInNonce
import dev.huelin.watchguru.data.TokenStore
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.WatchGuruRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where the app stands with respect to having a usable token. */
sealed interface AuthState {
    /** Deciding, on launch, whether a stored token exists. */
    data object Checking : AuthState

    data object SignedOut : AuthState

    data object SigningIn : AuthState

    data object SignedIn : AuthState

    data class Failed(@StringRes val message: Int) : AuthState
}

/**
 * Holds the sign-in state for the whole app.
 *
 * Scoped to the activity rather than to a screen, because the navigation host
 * and the profile screen both need to act on the same state.
 *
 * What a provider hands over is exchanged for a session of our own
 * ([SessionRepository]), which [dev.huelin.watchguru.data.SessionAuthenticator] renews.
 */
@HiltViewModel
class SignInViewModel @Inject constructor(
    private val tokens: TokenStore,
    private val googleSignIn: GoogleSignIn,
    private val repository: WatchGuruRepository,
    private val sessions: SessionRepository,
    private val sessionEvents: SessionEvents,
    private val localData: LocalDataCleaner,
    private val devices: DeviceRegistrar,
    private val sessionEnd: SessionEnd,
    private val sessionStart: SessionStart,
    private val analytics: Analytics,
    private val appleCallbacks: AppleCallbacks,
    appUpdate: AppUpdate,
    savedState: SavedStateHandle,
) : ViewModel() {

    /** Survives the process being ended while Apple's page is open. */
    private val pendingApple = PendingAppleSignIn(savedState)

    /** Survives the process being ended while the mailed code is read (#444). */
    private val pendingEmailCode = PendingEmailCode(savedState)

    private val _state = MutableStateFlow<AuthState>(AuthState.Checking)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    /**
     * A failure that must not change the auth state.
     *
     * A delete that fails leaves the user signed in, so it cannot travel as
     * [AuthState.Failed] -- that would drop them onto the sign-in screen while
     * their account still exists.
     */
    private val _accountError = MutableStateFlow<Int?>(null)
    /** A string resource. */
    val accountError: StateFlow<Int?> = _accountError.asStateFlow()

    /**
     * While the server deletes the account, which takes seconds when Apple or
     * Trakt has to be told first (#548).
     */
    private val _deletingAccount = MutableStateFlow(false)
    val deletingAccount: StateFlow<Boolean> = _deletingAccount.asStateFlow()

    /** Whether the sign-in under way is Apple's, so its button shows the spinner. */
    private val _appleSigningIn = MutableStateFlow(false)
    val appleSigningIn: StateFlow<Boolean> = _appleSigningIn.asStateFlow()

    /** The email and password flow while its dialog is open (#213). */
    private val _emailSignIn = MutableStateFlow<EmailSignIn?>(null)
    val emailSignIn: StateFlow<EmailSignIn?> = _emailSignIn.asStateFlow()

    // Below everything it sets, and what it starts sets: properties are made
    // in the order they are written, and a callback from Apple that is
    // already waiting is handled before this block ends.
    init {
        // Before the tokens are looked at: they may be left from a sign-out.
        sessionEnd.finishIfCutOff()
        // In this order: the end may complete between the two questions.
        _state.value =
            if (sessionEnd.underWay || tokens.tokens() == null) AuthState.SignedOut else AuthState.SignedIn

        // Every launch, not only the one after signing in: push services
        // reissue tokens without telling the app, so the only reliable policy
        // is to send whatever this device has each time. The server treats a
        // token it already knows as the same device.
        if (_state.value == AuthState.SignedIn) {
            sessionStart.resume()
            registerDevice()
        }

        // Back to the code step the person left for their mail app (#444).
        if (_state.value == AuthState.SignedIn) {
            pendingEmailCode.clear()
        } else {
            pendingEmailCode.load(SystemClock.elapsedRealtime())?.let { _emailSignIn.value = newEmailSignIn(it) }
        }

        // However the last session ended, also one refused in the background
        // before the app was closed for good: nothing of it is shown now, nor
        // to whoever signs in next.
        if (_state.value == AuthState.SignedOut) devices.silence()

        // Found out while no screen was there, by the widgets' own reading
        // (#417). Said now, and acknowledged: left standing, it would be
        // reported over the next session.
        if (_state.value == AuthState.SignedOut && sessionEvents.expired.value) {
            // As below, for a session that ends with the screen open.
            analytics.signedOut()
            localData.forgetSession()
            _state.value = AuthState.Failed(R.string.signin_session_expired)
            sessionEvents.acknowledge()
        }

        // A renewal refused mid-request clears the tokens on a background
        // thread. Without this the app would stay on the signed-in screens and
        // 401 quietly on every one of them.
        // Sign in with Apple returns through the browser, to an activity that
        // has no view model of its own (#208).
        viewModelScope.launch {
            appleCallbacks.pending.filterNotNull().collect { callback ->
                appleCallbacks.consume(callback)
                completeApple(callback)
            }
        }

        viewModelScope.launch {
            sessionEvents.expired.collect { expired ->
                if (expired && _state.value == AuthState.SignedIn) {
                    // As on sign-out: the next person to sign in here is
                    // not counted as this one.
                    analytics.signedOut()
                    localData.forgetSession()
                    devices.silence()
                    _state.value = AuthState.Failed(R.string.signin_session_expired)
                }
                // Also when nobody is signed in: it is about a session that
                // is over, never about the one begun next.
                if (expired) sessionEvents.acknowledge()
            }
        }
    }

    /**
     * @param activityContext the hosting Activity: Credential Manager presents
     *   a bottom sheet and cannot do so from the application context.
     */
    fun signInWithGoogle(activityContext: Context) {
        if (_state.value == AuthState.SigningIn) return

        viewModelScope.launch {
            _state.value = AuthState.SigningIn
            // Google gets the hash, the backend the raw value: a token that
            // leaks on its own cannot start a session, nor be used twice.
            val nonce = SignInNonce.make()
            _state.value = when (val result = googleSignIn.signIn(activityContext, nonce.hashed)) {
                is GoogleSignIn.Result.Success -> exchange(result.idToken, nonce)
                // Dismissing the sheet returns to the sign-in screen rather than
                // showing an error; the user did not fail at anything.
                GoogleSignIn.Result.Cancelled -> AuthState.SignedOut
                // Not "no account": Google's own sheet deals with that. This is
                // a build Google does not recognise, which the user cannot fix.
                GoogleSignIn.Result.Unavailable ->
                    AuthState.Failed(R.string.signin_google_unavailable)
                // The reason is already in the log; Play Services text is not
                // something to show a user.
                is GoogleSignIn.Result.Failed ->
                    AuthState.Failed(R.string.signin_google_failed)
            }
        }
    }

    /**
     * Opens Apple's web sign-in in the browser (#208). The result arrives
     * later through [AppleCallbacks].
     *
     * The state stays signed out while the browser is open: the user can
     * come back without finishing, and a spinner would then wait for ever.
     */
    fun signInWithApple(activityContext: Context) {
        if (_state.value == AuthState.SigningIn) return
        val (state, nonce) = pendingApple.start(debugBuild = BuildConfig.DEBUG)
        _state.value = AuthState.SignedOut
        try {
            // A Custom Tab rather than the browser app: it closes when the
            // backend hands the result to this app, instead of leaving Apple's
            // page behind as an open tab.
            CustomTabsIntent.Builder().build()
                .launchUrl(activityContext, Uri.parse(AppleSignIn.authorizeUrl(state, nonce.hashed)))
        } catch (e: ActivityNotFoundException) {
            pendingApple.clear()
            _state.value = AuthState.Failed(R.string.signin_apple_failed)
        }
    }

    private fun completeApple(callback: AppleCallback) {
        val nonce = when (val match = pendingApple.match(callback)) {
            is PendingAppleSignIn.Match.Ok -> match.nonce
            // Not this tap's: an old link, or one somebody else started.
            PendingAppleSignIn.Match.Foreign -> return
            // Started too long ago, or forgotten: saying nothing would look
            // like the button did nothing.
            PendingAppleSignIn.Match.Expired -> {
                _state.value = AuthState.Failed(R.string.signin_apple_failed)
                return
            }
        }

        when (callback) {
            // Cancelling on Apple's page, like dismissing Google's sheet.
            is AppleCallback.Failure -> _state.value =
                if (callback.error == "user_cancelled_authorize") {
                    AuthState.SignedOut
                } else {
                    AuthState.Failed(R.string.signin_apple_failed)
                }

            is AppleCallback.Success -> viewModelScope.launch {
                _appleSigningIn.value = true
                _state.value = AuthState.SigningIn
                val result = exchange(
                    callback.idToken,
                    nonce,
                    authorizationCode = callback.code,
                    method = UsageEvent.SignInMethod.APPLE,
                    failure = R.string.signin_apple_no_session,
                )
                // Apple sends the name on the first sign-in only, and never in
                // the token: if it is not saved now it never will be. Not
                // fatal, as on iOS.
                if (result == AuthState.SignedIn && callback.name != null) {
                    repository.updateProfile(UpdateProfile(displayName = callback.name))
                }
                _state.value = result
                _appleSigningIn.value = false
            }
        }
    }

    /**
     * Trades a provider's ID token for a session of our own.
     *
     * The provider token is not stored: it lasts about an hour and cannot be
     * renewed without prompting the user again. What is stored is the pair the
     * backend returns, which refreshes silently for thirty days.
     */
    private suspend fun exchange(
        providerToken: String,
        nonce: SignInNonce,
        authorizationCode: String? = null,
        method: UsageEvent.SignInMethod = UsageEvent.SignInMethod.GOOGLE,
        @StringRes failure: Int = R.string.signin_google_no_session,
    ): AuthState =
        when (val result = sessions.exchange(providerToken, nonce.raw, authorizationCode)) {
            is ApiResult.Success -> {
                sessionStart.begin(result.value.tokens)
                closeEmailSignIn()
                registerDevice()
                analytics.signedIn(method = method, newAccount = result.value.newAccount)
                AuthState.SignedIn
            }
            // The provider accepted the user, we did not. Almost always a
            // configuration mismatch -- the client id the token was minted
            // for is not in the backend's audience list -- so the message says
            // "couldn't sign you in", not "wrong password".
            is ApiResult.Failure -> {
                analytics.logOnceConsented(UsageEvent.errorShown(UsageEvent.ErrorArea.SIGN_IN))
                AuthState.Failed(failure)
            }
        }

    /**
     * Clears the session and everything derived from it.
     *
     * The screen changes now; [SessionEnd] does the rest on its own, and a
     * new sign-in waits for it. Nothing on the sign-in screen makes a request.
     *
     * A shared device must not leak the previous user's watch history, and
     * cached poster art alone is enough to do that -- see [LocalDataCleaner].
     */
    fun signOut() {
        _state.value = AuthState.SignedOut
        analytics.signedOut()
        sessionEnd.begin()
    }

    /**
     * Registers this device, without letting a failure touch the auth state.
     *
     * Notifications are not what the user came for: somebody signing in wants
     * to be signed in, and a push token that could not be obtained or sent is
     * not a reason to tell them anything.
     */
    private fun registerDevice() {
        viewModelScope.launch { runCatching { devices.register() } }
    }

    /**
     * Deletes the account server-side, then signs out.
     *
     * Required by Play for any app offering account creation, and the backend
     * cascades the delete rather than setting a flag.
     */
    fun deleteAccount() {
        if (_deletingAccount.value) return
        _deletingAccount.value = true
        viewModelScope.launch {
            val account = tokens.tokens()?.accountId
            val result = repository.deleteAccount()
            // The session can end on its own meanwhile, and somebody else
            // sign in: theirs stays.
            val now = tokens.tokens()
            when (result) {
                is ApiResult.Success -> if (now == null || now.accountId == account) signOut()
                // Not for the next session: whoever is signed out reads that.
                is ApiResult.Failure -> if (_state.value == AuthState.SignedIn && now?.accountId == account) {
                    _accountError.value = R.string.error_account_delete
                }
            }
            _deletingAccount.value = false
        }
    }

    /** Whether the backend offers email sign-in yet (#213, from app-config). */
    val emailSignInAvailable: StateFlow<Boolean> = appUpdate.emailSignIn

    fun openEmailSignIn() {
        if (_state.value == AuthState.SigningIn) return
        _emailSignIn.value = newEmailSignIn(waiting = null)
    }

    private fun newEmailSignIn(waiting: PendingEmailCode.Waiting?): EmailSignIn =
        EmailSignIn(
            sessions,
            viewModelScope,
            waiting,
            now = SystemClock::elapsedRealtime,
            keep = { if (it == null) pendingEmailCode.clear() else pendingEmailCode.save(it) },
        ) { signedIn ->
            pendingEmailCode.clear()
            sessionStart.begin(signedIn.tokens)
            registerDevice()
            analytics.signedIn(method = UsageEvent.SignInMethod.EMAIL, newAccount = signedIn.newAccount)
            _emailSignIn.value = null
            _state.value = AuthState.SignedIn
        }

    /** Also when another way in was taken: the next person here is not shown this address. */
    fun closeEmailSignIn() {
        pendingEmailCode.clear()
        _emailSignIn.value = null
    }

    /** Dismisses a sign-in error and returns to the sign-in screen. */
    fun dismissError() {
        if (_state.value is AuthState.Failed) _state.value = AuthState.SignedOut
    }

    /** Acknowledges the snackbar shown for [accountError]. */
    fun dismissAccountError() {
        _accountError.value = null
    }
}

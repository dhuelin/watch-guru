package dev.huelin.watchguru.data

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Sign in with Apple on Android (#208), which has no native version of it.
 *
 * The app opens Apple's web sign-in in the browser with the Services ID as
 * client. Apple posts the result to the backend, the only kind of return URL
 * it allows, and the backend sends the browser on to
 * `watchguru://apple/callback` as an `intent:` link naming this app's package,
 * so only this build opens it. The token then goes through the same
 * nonce-bound exchange as Google's.
 */
object AppleSignIn {

    /**
     * The Services ID in Apple's developer portal. It is also the token's
     * audience, so it is in the backend's `WATCH_GURU_AUTH_AUDIENCES`.
     */
    const val SERVICES_ID = "dev.huelin.watchguru.signin"

    /**
     * Registered on the Services ID; Apple returns nowhere else. The live
     * backend for every build, debug included, because only it is
     * registered: it only hands the result on, and the exchange still goes to
     * whichever backend the build talks to.
     */
    const val REDIRECT_URI = "https://watch-guru-api.fly.dev/api/v1/auth/apple/callback"

    /**
     * @param state a fresh random value, checked when the callback arrives.
     * @param hashedNonce [SignInNonce.hashed]: Apple puts it in the token.
     */
    fun authorizeUrl(state: String, hashedNonce: String): String {
        val params = linkedMapOf(
            "client_id" to SERVICES_ID,
            "redirect_uri" to REDIRECT_URI,
            "response_type" to "code id_token",
            // Required by Apple whenever a scope is asked for.
            "response_mode" to "form_post",
            // The name, which Apple sends on the first sign-in only, and the
            // email, which lets the backend link an account to a Google one.
            "scope" to "name email",
            "state" to state,
            "nonce" to hashedNonce,
        )
        return "https://appleid.apple.com/auth/authorize?" + params.entries.joinToString("&") { (key, value) ->
            "$key=" + URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        }
    }
}

/** What came back to `watchguru://apple/callback`. */
sealed interface AppleCallback {
    val state: String

    /**
     * @param code Apple's authorization code, which the backend wants beside
     *   the token (#419). Null from a backend that does not hand it on.
     */
    data class Success(
        override val state: String,
        val idToken: String,
        val name: String?,
        val code: String? = null,
    ) : AppleCallback

    /** Apple's error code, such as `user_cancelled_authorize`. */
    data class Failure(override val state: String, val error: String) : AppleCallback

    companion object {
        /** The callback in [uri], or null for any other link. */
        fun parse(uri: String): AppleCallback? {
            val parsed = runCatching { URI(uri) }.getOrNull() ?: return null
            if (!parsed.scheme.equals(TraktCallback.SCHEME, ignoreCase = true)) return null
            if (!parsed.host.equals("apple", ignoreCase = true)) return null
            if (parsed.path != "/callback") return null
            val params = (parsed.rawQuery ?: return null).split("&").mapNotNull { pair ->
                val at = pair.indexOf('=')
                if (at <= 0) return@mapNotNull null
                val decode = { value: String -> URLDecoder.decode(value, "UTF-8") }
                decode(pair.substring(0, at)) to decode(pair.substring(at + 1))
            }.toMap()
            val state = params["state"]?.takeIf { it.isNotEmpty() } ?: return null
            params["error"]?.takeIf { it.isNotEmpty() }?.let { return Failure(state, it) }
            val token = params["id_token"]?.takeIf { it.isNotEmpty() } ?: return null
            return Success(state, token, params["user"]?.let(::name), params["code"]?.takeIf { it.isNotEmpty() })
        }

        /**
         * "First Last" from the `user` JSON Apple sends on the first sign-in
         * only, or null. Never fatal: a wrong display name is far smaller than
         * a refused sign-in.
         */
        internal fun name(user: String): String? = runCatching {
            val name = Json.parseToJsonElement(user).jsonObject["name"]?.jsonObject ?: return null
            listOf("firstName", "lastName")
                .mapNotNull { name[it]?.jsonPrimitive?.content?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString(" ")
                .takeIf(String::isNotEmpty)
        }.getOrNull()
    }
}

/**
 * Carries an Apple callback from the activity the browser opens to the
 * sign-in state, which collects it. One value: a newer callback supersedes an
 * older one, whose state would not match anyway.
 */
class AppleCallbacks {

    private val _pending = MutableStateFlow<AppleCallback?>(null)
    val pending: StateFlow<AppleCallback?> = _pending.asStateFlow()

    fun offer(callback: AppleCallback) {
        _pending.value = callback
    }

    /** Marks [callback] handled, unless a newer one has replaced it. */
    fun consume(callback: AppleCallback) {
        _pending.compareAndSet(callback, null)
    }
}

/**
 * The Apple sign-in waiting for the browser to come back: the state its
 * callback must carry, and the nonce to exchange its token with.
 *
 * In the view model's saved state, because the app spends the whole Apple ID
 * sign-in in the background, two-factor code included, and Android may end
 * the process meanwhile. The callback then recreates the activity, and the
 * view model gets these back.
 */
class PendingAppleSignIn(
    private val saved: SavedStateHandle,
    private val now: () -> Long = System::currentTimeMillis,
) {

    sealed interface Match {
        data class Ok(val nonce: SignInNonce) : Match

        /** Nothing is waiting, or it waited too long: say the sign-in failed. */
        data object Expired : Match

        /** Another flow's state: an old link, or one somebody else started. Ignore it. */
        data object Foreign : Match
    }

    /**
     * Starts a sign-in and returns the state and nonce for Apple's URL.
     *
     * @param debugBuild ends the state in `.debug`, which the backend reads to
     *   name the debug app's package in its `intent:` link. The state is not
     *   a secret from the backend, and Apple returns it unchanged.
     */
    fun start(debugBuild: Boolean): Pair<String, SignInNonce> {
        val nonce = SignInNonce.make()
        val state = SignInNonce.make().raw + if (debugBuild) DEBUG_SUFFIX else ""
        saved[KEY_STATE] = state
        saved[KEY_NONCE] = nonce.raw
        saved[KEY_STARTED] = now()
        return state to nonce
    }

    fun match(callback: AppleCallback): Match {
        val state = saved.get<String>(KEY_STATE)
        val nonce = saved.get<String>(KEY_NONCE)
        val started = saved.get<Long>(KEY_STARTED)
        if (state == null || nonce == null || started == null) return Match.Expired
        if (callback.state != state) return Match.Foreign
        clear()
        return if (now() - started > MAX_AGE_MILLIS) Match.Expired else Match.Ok(SignInNonce(nonce))
    }

    fun clear() {
        saved.remove<String>(KEY_STATE)
        saved.remove<String>(KEY_NONCE)
        saved.remove<Long>(KEY_STARTED)
    }

    companion object {
        const val DEBUG_SUFFIX = ".debug"

        /** Long enough for a password and a two-factor code. */
        const val MAX_AGE_MILLIS = 10 * 60 * 1000L

        private const val KEY_STATE = "apple.state"
        private const val KEY_NONCE = "apple.nonce"
        private const val KEY_STARTED = "apple.started"
    }
}

package dev.huelin.watchguru.data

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
 * `watchguru://apple/callback`. The token then goes through the same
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

    data class Success(override val state: String, val idToken: String, val name: String?) : AppleCallback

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
            return Success(state, token, params["user"]?.let(::name))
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

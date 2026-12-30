package dev.huelin.watchguru.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.Base64

/**
 * A session, as the client holds it.
 *
 * Both tokens together, because they are only meaningful as a pair: an access
 * token with no refresh token is a session that dies in fifteen minutes, and a
 * refresh token with no access token means a round trip before every first
 * request.
 *
 * @param accessTokenExpiresAt when to stop using [accessToken]. Derived from
 *   the server's `expiresIn` at the moment of receipt rather than trusted as an
 *   absolute time, because the device's clock may be wrong and the server's is
 *   the one that decides.
 */
data class Tokens(
    val accessToken: String,
    val refreshToken: String,
    val accessTokenExpiresAt: Instant,
) {
    /**
     * Whether the access token should be refreshed before use.
     *
     * The skew exists so a token that expires mid-flight is refreshed first
     * rather than producing a 401 the user waits through.
     */
    fun isExpired(now: Instant, skew: java.time.Duration = DEFAULT_SKEW): Boolean =
        !accessTokenExpiresAt.minus(skew).isAfter(now)

    /**
     * Whose session this is, as the server wrote it into the access token, or
     * null when it cannot be read. Not checked: it only decides what stays on
     * this phone, never what the server allows.
     */
    val accountId: String?
        get() = accountIdIn(accessToken)

    companion object {
        val DEFAULT_SKEW: java.time.Duration = java.time.Duration.ofSeconds(30)

        /** [accountId] of an access token on its own. */
        fun accountIdIn(accessToken: String): String? = runCatching {
            val claims = String(Base64.getUrlDecoder().decode(accessToken.split('.')[1]))
            Json.parseToJsonElement(claims).jsonObject["sub"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}

/**
 * Where the session lives.
 *
 * <p>An interface rather than a concrete class so the networking layer can be
 * exercised without Android's Keystore. The production implementation is
 * [dev.huelin.watchguru.data.EncryptedTokenStore]; tests use an in-memory one.
 *
 * Implementations must be safe to call from any thread: the OkHttp interceptor
 * reads on whichever thread the request is on, and the authenticator writes
 * from another.
 */
interface TokenStore {

    /** The current session, or null when signed out. */
    fun tokens(): Tokens?

    fun save(tokens: Tokens)

    /**
     * Clears the session.
     *
     * Signing out must also clear cached local data -- a shared device must not
     * leak the previous user's watch history. See [LocalDataCleaner].
     */
    fun clear()

    /**
     * Set from the tap on Sign out until everything of the session is gone
     * from this phone, and kept when the app is closed in between: the next
     * start finishes it ([SessionEnd]).
     */
    var signingOut: Boolean
}

/** For tests and previews. */
class InMemoryTokenStore(initial: Tokens? = null) : TokenStore {

    @Volatile
    private var tokens: Tokens? = initial

    @Volatile
    override var signingOut = false

    override fun tokens(): Tokens? = tokens

    override fun save(tokens: Tokens) {
        this.tokens = tokens
    }

    override fun clear() {
        tokens = null
    }
}

package dev.huelin.watchguru.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import java.security.GeneralSecurityException
import java.time.Instant

/**
 * The session, held in Keystore-backed encrypted preferences.
 *
 * Never plain SharedPreferences: on a rooted or backed-up device those are
 * readable, and these values are the user's whole account -- the refresh token
 * especially, which is good for thirty days rather than fifteen minutes.
 */
class EncryptedTokenStore(private val context: Context) : TokenStore {

    /** Guards the file and [held], so that a read never keeps what a save has just replaced. */
    private val lock = Any()

    private var opened: SharedPreferences? = null

    /**
     * The session as last read or written, null before the first read. Every
     * request asks for it, and each answer from the file is three values
     * decrypted.
     */
    @Volatile
    private var held: Held? = null

    private class Held(val tokens: Tokens?)

    /** Only with [lock] held. */
    private fun prefs(): SharedPreferences {
        opened?.let { return it }
        val prefs = try {
            open(context)
        } catch (e: GeneralSecurityException) {
            recover()
        } catch (e: IOException) {
            recover()
        }
        opened = prefs
        return prefs
    }

    /**
     * A file this device's Keystore cannot open -- restored from another
     * device before backups were turned off, or left behind by a reset key --
     * would otherwise crash every launch. Nothing in it is recoverable, so it
     * is deleted and the user signs in again. The same for one that opens and
     * then holds a value that cannot be decrypted.
     */
    private fun recover(): SharedPreferences {
        context.deleteSharedPreferences(FILE_NAME)
        return open(context).also { opened = it }
    }

    private fun <T> read(of: (SharedPreferences) -> T): T = try {
        of(prefs())
    } catch (e: SecurityException) {
        of(recover())
    }

    private fun open(context: Context): SharedPreferences {
        val key = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            FILE_NAME,
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    /**
     * The stored session, or null.
     *
     * An app upgraded from the version that stored a bare provider token under
     * the same key lands here with an access token and no refresh token, and
     * gets null -- so it asks the user to sign in once. That is the right
     * outcome: the old value was a provider token, which the new code would
     * otherwise try to rotate at an endpoint that has never issued it.
     */
    override fun tokens(): Tokens? {
        held?.let { return it.tokens }
        return synchronized(lock) {
            val now = held ?: Held(read(::stored))
            held = now
            now.tokens
        }
    }

    private fun stored(prefs: SharedPreferences): Tokens? {
        val access = prefs.getString(KEY_ACCESS, null) ?: return null
        val refresh = prefs.getString(KEY_REFRESH, null) ?: return null
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        // A half-written session is no session. Reading one back would produce
        // a request with a token whose expiry is the epoch, which the
        // authenticator would then try to refresh with a token that isn't there.
        if (expiresAt == 0L) return null
        return Tokens(access, refresh, Instant.ofEpochSecond(expiresAt))
    }

    override fun save(tokens: Tokens) = synchronized(lock) {
        held = null
        // commit(), not apply(): the authenticator writes this from an OkHttp
        // thread and the retried request reads it immediately afterwards.
        prefs().edit()
            .putString(KEY_ACCESS, tokens.accessToken)
            .putString(KEY_REFRESH, tokens.refreshToken)
            .putLong(KEY_EXPIRES_AT, tokens.accessTokenExpiresAt.epochSecond)
            .commit()
        held = Held(tokens)
    }

    override fun clear() = synchronized(lock) {
        held = null
        // commit(), not apply(): sign-out must have taken effect before the
        // caller clears the rest of the local data and navigates away.
        prefs().edit()
            .remove(KEY_ACCESS)
            .remove(KEY_REFRESH)
            .remove(KEY_EXPIRES_AT)
            .commit()
        held = Held(null)
    }

    override var signingOut: Boolean
        get() = synchronized(lock) { read { it.getBoolean(KEY_SIGNING_OUT, false) } }
        set(value) = synchronized(lock) {
            // commit(), not apply(): it is there for an app that is closed in
            // the next moment.
            prefs().edit().putBoolean(KEY_SIGNING_OUT, value).commit()
            Unit
        }

    private companion object {
        const val FILE_NAME = "watch-guru-auth"
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES_AT = "access_token_expires_at"
        const val KEY_SIGNING_OUT = "signing_out"
    }
}

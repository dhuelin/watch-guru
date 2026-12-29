package dev.huelin.watchguru.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * What ties a mailed sign-up or reset code to this app (docs/AUTHENTICATION.md,
 * "A code belongs to the app that asked for it").
 *
 * The server is given only [challenge] with the request for a code, and
 * [verifier] with the code itself. It compares a code only for the app whose
 * verifier fits, so a code somebody else read is of no use to them, and
 * nobody else can use up its tries. The same idea as PKCE (RFC 7636, S256).
 *
 * Not a data class: its text form must not carry the verifier into a log.
 */
class DeviceProof(val verifier: String) {

    /** SHA-256 of [verifier], base64url without padding. */
    val challenge: String
        get() = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
        )

    companion object {
        private val random = SecureRandom()

        /** 32 random bytes, base64url without padding: 43 characters. */
        fun make(): DeviceProof {
            val bytes = ByteArray(32).also(random::nextBytes)
            return DeviceProof(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        }
    }
}

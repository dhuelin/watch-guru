package dev.huelin.watchguru.data

import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException

/**
 * Obtains a Google ID token via Credential Manager.
 *
 * The backend accepts the provider's ID token directly as a bearer token, so
 * there is no exchange step and no registration call: the first valid token
 * provisions an account.
 *
 * Credential Manager rather than the deprecated `GoogleSignInClient`. The
 * token's audience is the **web** client id, not the Android one -- that is
 * what the backend's `WATCH_GURU_AUTH_AUDIENCES` must contain, and getting it
 * wrong produces a token the API correctly refuses.
 */
class GoogleSignIn(private val webClientId: String) {

    sealed interface Result {
        data class Success(val idToken: String) : Result

        /** The user dismissed the sheet. Not an error worth showing. */
        data object Cancelled : Result

        /**
         * Google returned no credential although the sheet handles "no account
         * on the device" itself (it offers to add one). In practice this means
         * the build is not registered with Google: the signing certificate's
         * SHA-1 is missing from the Android OAuth client, or the web client id
         * belongs to another Cloud project. See docs/STORE-LISTING.md, Trap 1.
         */
        data object Unavailable : Result

        /**
         * Anything else. [message] is for the log only: Play Services text such
         * as "[10] Developer console is not set up correctly" means nothing to
         * a user, so the screen shows a message of its own.
         */
        data class Failed(val message: String?) : Result
    }

    /**
     * @param activityContext must be an Activity context. Credential Manager
     *   presents a bottom sheet, so the application context will not do; this
     *   is why the context is a parameter rather than a constructor argument.
     * @param nonce goes into the ID token as given: pass [SignInNonce.hashed],
     *   never the raw value, which only the backend may see.
     */
    suspend fun signIn(activityContext: Context, nonce: String): Result {
        if (webClientId.isBlank()) {
            Log.w(TAG, "No Google web client id configured")
            return Result.Failed(
                "No Google web client id configured. Set watchguru.googleWebClientId " +
                    "in gradle.properties or pass it as a Gradle property.",
            )
        }

        // The "Sign in with Google" button flow, not the bottom-sheet
        // GetGoogleIdOption: Google recommends this one for an explicit button.
        // It lists every account on the device and offers to add one when there
        // is none, so a NoCredentialException below can no longer mean "no
        // account" -- see [Result.Unavailable].
        val option = GetSignInWithGoogleOption.Builder(webClientId)
            .setNonce(nonce)
            .build()

        return try {
            val response = CredentialManager.create(activityContext).getCredential(
                context = activityContext,
                request = GetCredentialRequest.Builder().addCredentialOption(option).build(),
            )

            val credential = response.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                Result.Success(GoogleIdTokenCredential.createFrom(credential.data).idToken)
            } else {
                // A credential of an unexpected type is a configuration problem
                // rather than something the user can act on.
                Log.w(TAG, "Unexpected credential type: ${credential.type}")
                Result.Failed("Unexpected credential type: ${credential.type}")
            }
        } catch (e: GetCredentialCancellationException) {
            // Not always the user. When the installed build's signing
            // certificate is not registered on the Android OAuth client (the
            // Play App Signing SHA-1, docs/STORE-LISTING.md Trap 1), the user
            // picks an account and Play Services answers "[16] Account reauth
            // failed" -- as a *cancellation*. Treated as one, the sheet closed
            // and the app said nothing at all.
            if (isMisconfiguration(e.message)) {
                Log.w(TAG, "Google sign-in refused this build: ${e.message}")
                Result.Unavailable
            } else {
                Result.Cancelled
            }
        } catch (e: NoCredentialException) {
            // The only trace of the real reason (e.g. "[28433] Cannot find a
            // matching credential" for an unregistered SHA-1) is this message.
            Log.w(TAG, "Google returned no credential: ${e.message}")
            Result.Unavailable
        } catch (e: GoogleIdTokenParsingException) {
            Log.w(TAG, "Google returned an unreadable ID token: ${e.message}")
            Result.Failed(e.message)
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Google sign-in failed (${e.type}): ${e.message}")
            Result.Failed(e.message)
        }
    }

    companion object {
        private const val TAG = "GoogleSignIn"

        /**
         * Whether a cancellation is really Play Services refusing the app.
         * Status 16 with "reauth" in the text is what an unregistered signing
         * certificate produces; a user closing the sheet has no such text.
         */
        internal fun isMisconfiguration(message: String?): Boolean {
            val text = message.orEmpty()
            return text.contains("[16]") || text.contains("reauth", ignoreCase = true)
        }
    }
}

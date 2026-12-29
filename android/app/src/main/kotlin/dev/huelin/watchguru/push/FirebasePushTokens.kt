package dev.huelin.watchguru.push

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.data.PushTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Firebase Cloud Messaging's address for this install: its Firebase
 * installation id, which Google has put in place of registration tokens.
 *
 * Nothing is asked of Google before [current] is called: automatic sign-up is
 * off in the manifest, so a person who never allows notifications has no
 * address for them. Debug builds have no Firebase app (see `Analytics`), and
 * get null.
 */
@Singleton
class FirebasePushTokens @Inject constructor(
    @ApplicationContext private val context: Context,
) : PushTokens {

    private val prefs by lazy { context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE) }

    override fun allowed(): Boolean = EpisodeNotifications.allowed(context)

    override suspend fun current(): String? = withFirebase {
        FirebaseMessaging.getInstance().register().result()
        FirebaseInstallations.getInstance().id.result()
    }

    override var known: String?
        get() = prefs.getString(KEY_KNOWN, null)
        set(value) = prefs.edit().putString(KEY_KNOWN, value).apply()

    override var listening: Boolean
        get() = prefs.getBoolean(KEY_LISTENING, false)
        set(value) = prefs.edit().putBoolean(KEY_LISTENING, value).apply()

    override fun clearShown() = NotificationManagerCompat.from(context).cancelAll()

    override suspend fun retire() {
        withFirebase { FirebaseMessaging.getInstance().unregister().result() }
    }

    /** Null without a Firebase app, without Play Services, or with no answer in time. */
    private suspend fun <T> withFirebase(block: suspend () -> T): T? {
        if (FirebaseApp.getApps(context).isEmpty()) return null
        return try {
            withTimeoutOrNull(TIMEOUT_MS) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            val failure = task.exception
            when {
                failure != null -> continuation.resumeWithException(failure)
                task.isCanceled -> continuation.cancel()
                else -> continuation.resume(task.result)
            }
        }
    }

    private companion object {
        const val FILE_NAME = "push"
        const val KEY_KNOWN = "known"
        const val KEY_LISTENING = "listening"
        const val TIMEOUT_MS = 20_000L
    }
}

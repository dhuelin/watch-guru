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

    override fun allowed(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    override suspend fun current(): String? = withFirebase {
        FirebaseMessaging.getInstance().register().result()
        FirebaseInstallations.getInstance().id.result()
    }

    override fun registered(): String? = prefs.getString(KEY_REGISTERED, null)

    override fun setRegistered(token: String?) {
        prefs.edit().putString(KEY_REGISTERED, token).apply()
    }

    override suspend fun retire() {
        NotificationManagerCompat.from(context).cancelAll()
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
        const val KEY_REGISTERED = "registered"
        const val TIMEOUT_MS = 20_000L
    }
}

package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import dev.huelin.watchguru.api.models.RegisterDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/** Whether the backend can reach Android phones at all; an older one does not say. */
val NotificationSettingsResponse.reachesAndroid: Boolean
    get() = reachable.orEmpty().contains(NotificationSettingsResponse.Reachable.ANDROID)

/**
 * Tells the backend where to send this user's pushes, and when to stop.
 *
 * Registration is idempotent by design on the server, which is what lets this
 * run on every launch: the address can change without the app having done
 * anything, so the only reliable policy is to send whatever the device has,
 * every time.
 *
 * The device's time zone rides along because this is the only call that knows
 * it. Without it the backend's quiet hours would be Greenwich's for everybody,
 * and a user in Auckland would be woken at four in the afternoon.
 */
class DeviceRegistrar(
    private val tokens: PushTokens,
    private val repository: WatchGuruRepository,
    /**
     * As long as the app: a screen that closes a moment after its switch was
     * moved must not leave the backend half told.
     */
    private val scope: CoroutineScope,
) {

    /** One at a time: an answer read before a switch moved must not undo what followed it. */
    private val lock = Mutex()

    /** The registrations under way, which a sign-out does not wait for. */
    private val registering = ConcurrentHashMap.newKeySet<Job>()

    /** Whether this phone is registered and what arrives is shown. */
    val registered: Boolean get() = tokens.known != null && tokens.listening

    /**
     * Brings the backend in line with this phone: registered while
     * notifications are allowed here and on for the account, forgotten
     * otherwise (docs/PRIVACY.md promises as much).
     *
     * Best-effort on purpose: a failure here must not interrupt a launch or a
     * sign-in. The next launch tries again.
     *
     * @return whether this phone is registered now
     */
    suspend fun register(): Boolean = whileSignedIn {
        if (!tokens.allowed()) {
            forget()
            return@whileSignedIn false
        }
        val settings = repository.notificationSettings().valueOrNull() ?: return@whileSignedIn false
        if (!settings.enabled) {
            forget()
            return@whileSignedIn false
        }
        // Nothing would ever be sent, so there is no address to ask for.
        if (!settings.reachesAndroid) return@whileSignedIn false
        val token = tokens.current() ?: return@whileSignedIn false
        send(token)
    } ?: false

    /**
     * The push service has given this install another address. Until the
     * backend knows it, everything it sends goes nowhere.
     */
    suspend fun moved(token: String) {
        whileSignedIn {
            // Not registered: signed out, or a registration that is under way
            // and sends the address itself.
            if (registered && tokens.known != token && tokens.allowed()) send(token)
        }
    }

    /**
     * From now on nothing that arrives is shown, and what was shown is gone.
     * At once and without a network: the end of a session on a phone that
     * somebody else may pick up next.
     */
    fun silence() {
        synchronized(registering) {
            registering.forEach { it.cancel() }
            tokens.listening = false
        }
        tokens.clearShown()
    }

    /**
     * Forgets this install, so the next user of this phone is not notified
     * about the last one's series.
     *
     * This has to happen while the session still exists -- it is an
     * authenticated call about the caller's own device -- which is why
     * sign-out runs it before clearing the token rather than after. It goes
     * on when the caller stops waiting, and the caller does not wait for
     * Google, which needs no session.
     */
    suspend fun unregister() {
        silence()
        val told = CompletableDeferred<Unit>()
        scope.launch { lock.withLock { forget { told.complete(Unit) } } }
            .invokeOnCompletion { told.complete(Unit) }
        told.await()
    }

    /** Null when a sign-out came in between. */
    private suspend fun <T> whileSignedIn(block: suspend () -> T): T? {
        val work = scope.async(start = CoroutineStart.LAZY) { lock.withLock { block() } }
        registering += work
        work.invokeOnCompletion { registering -= work }
        return try {
            work.await()
        } catch (e: CancellationException) {
            // This work's own end, or the caller's?
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private suspend fun send(token: String): Boolean {
        val before = tokens.known
        tokens.known = token
        val sent = repository.registerDevice(
            RegisterDevice(
                platform = RegisterDevice.Platform.ANDROID,
                token = token,
                // The IANA name, not a raw offset: an offset is wrong twice a
                // year, and quiet hours that drift an hour each spring are
                // worse than none.
                timeZone = ZoneId.systemDefault().id,
            )
        ) is ApiResult.Success
        val work = currentCoroutineContext()
        work.ensureActive()
        if (!sent) return false
        // In one step with what silence() does: a session that ends right
        // here must not be listened for again.
        synchronized(registering) {
            work.ensureActive()
            tokens.listening = true
        }
        // The old address is this same phone.
        if (before != null && before != token) repository.unregisterDevice(before)
        return true
    }

    private suspend fun forget(told: () -> Unit = {}) {
        val token = tokens.known ?: return
        tokens.listening = false
        // The backend first: at sign-out the time for this is short, and the
        // session it needs is about to end. One it did not hear is said again
        // the next time; by then for whoever is signed in, and the backend
        // forgets only their own phone. Giving up the address below is what
        // ends it for the last person: the backend drops an address that
        // Google no longer knows.
        if (repository.unregisterDevice(token) is ApiResult.Success) tokens.known = null
        told()
        tokens.retire()
    }
}

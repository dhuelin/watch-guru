package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import dev.huelin.watchguru.api.models.RegisterDevice
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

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
@Singleton
class DeviceRegistrar @Inject constructor(
    private val tokens: PushTokens,
    private val repository: WatchGuruRepository,
) {

    /** One at a time: an answer read before a switch moved must not undo what followed it. */
    private val lock = Mutex()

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
    suspend fun register(): Boolean = lock.withLock {
        if (!tokens.allowed()) {
            forget()
            return@withLock false
        }
        val settings = repository.notificationSettings().valueOrNull() ?: return@withLock false
        if (!settings.enabled) {
            forget()
            return@withLock false
        }
        // Nothing would ever be sent, so there is no address to ask for.
        if (!settings.reachesAndroid) return@withLock false
        val token = tokens.current() ?: return@withLock false
        send(token)
    }

    /**
     * The push service has given this install another address. Until the
     * backend knows it, everything it sends goes nowhere.
     */
    suspend fun moved(token: String) {
        lock.withLock {
            val before = tokens.registered()
            // Not registered: signed out, or a registration that is under way
            // and sends the address itself.
            if (before == null || before == token || !tokens.allowed()) return
            send(token)
        }
    }

    /**
     * Forgets this install, so the next user of this phone is not notified
     * about the last one's series.
     *
     * This has to happen while the session still exists -- it is an
     * authenticated call about the caller's own device -- which is why
     * sign-out runs it before clearing the token rather than after.
     */
    suspend fun unregister() = lock.withLock { forget() }

    private suspend fun send(token: String): Boolean {
        val before = tokens.registered()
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
        if (!sent) return false
        tokens.setRegistered(token)
        // The old address is this same phone.
        if (before != null && before != token) repository.unregisterDevice(before)
        return true
    }

    private suspend fun forget() {
        val token = tokens.registered() ?: return
        // The backend first: at sign-out the time for this is short, and the
        // session it needs is about to end. One it did not hear is said again
        // at the next launch.
        if (repository.unregisterDevice(token) is ApiResult.Success) tokens.setRegistered(null)
        tokens.retire()
    }
}

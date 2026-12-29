package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.NotificationControllerApi
import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import dev.huelin.watchguru.api.models.RegisterDevice
import dev.huelin.watchguru.api.models.UpdateNotificationSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy

/** Google, the backend and this phone, as far as notifications go (#422). */
class FakePush(scope: CoroutineScope) {

    /** What was asked of Google and the backend, in order. */
    val calls = mutableListOf<String>()

    // The account and the server.
    var enabled = true
    var reachable = listOf(NotificationSettingsResponse.Reachable.ANDROID)
    var offline = false

    /** The server takes a registration, and the answer never arrives. */
    var answerLost = false

    /** While set, a registration has reached the server and waits for its answer. */
    var registerHeld: CompletableDeferred<Unit>? = null

    /** While set, Google waits for it before giving an address up. */
    var retireHeld: CompletableDeferred<Unit>? = null

    /** While set, forgetting a phone waits for it. */
    var forgetHeld: CompletableDeferred<Unit>? = null

    // This phone.
    var allowed = true
    var address: String? = "one"
    var cleared = 0

    /** While set, Google waits for it before giving an address. */
    var addressHeld: CompletableDeferred<Unit>? = null

    val tokens = object : PushTokens {
        override var known: String? = null
        override var listening = false
        override fun allowed() = this@FakePush.allowed
        override suspend fun current(): String? {
            calls += "sign up"
            addressHeld?.await()
            return address
        }

        override fun clearShown() {
            cleared++
        }

        override suspend fun retire() {
            retireHeld?.await()
            calls += "sign off"
        }
    }

    private val api = object : NotificationControllerApi by unused<NotificationControllerApi>() {
        override suspend fun getNotificationSettings() = settings()

        override suspend fun updateNotificationSettings(
            updateNotificationSettings: UpdateNotificationSettings,
        ): Response<NotificationSettingsResponse> {
            enabled = updateNotificationSettings.enabled
            return settings()
        }

        override suspend fun registerDevice(registerDevice: RegisterDevice): Response<Unit> {
            if (offline) throw IOException("no network")
            calls += "register ${registerDevice.token}"
            registerHeld?.await()
            if (answerLost) throw IOException("cut off")
            return Response.success(Unit)
        }

        override suspend fun unregisterDevice(token: String): Response<Unit> {
            forgetHeld?.await()
            if (offline) throw IOException("no network")
            calls += "forget $token"
            return Response.success(Unit)
        }
    }

    private fun settings(): Response<NotificationSettingsResponse> {
        if (offline) throw IOException("no network")
        return Response.success(
            NotificationSettingsResponse(
                enabled = enabled,
                registeredDevices = 0,
                series = emptyList(),
                reachable = reachable,
            ),
        )
    }

    val repository = WatchGuruRepository(
        titles = unused(),
        watchlist = unused(),
        history = unused(),
        me = unused(),
        servers = unused(),
        streaming = unused(),
        trakt = unused(),
        plex = unused(),
        imports = unused(),
        notifications = api,
        io = Dispatchers.Unconfined,
    )

    val devices = DeviceRegistrar(tokens, repository, scope)
}

/** An API nothing in a test is meant to call. */
private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { _, method, _ -> throw IOException("${method.name} is not asked here") } as T

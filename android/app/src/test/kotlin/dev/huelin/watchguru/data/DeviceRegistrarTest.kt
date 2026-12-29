package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.NotificationControllerApi
import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import dev.huelin.watchguru.api.models.RegisterDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy

/** When this phone is registered for notifications, and when it is forgotten (#422). */
class DeviceRegistrarTest {

    private val calls = mutableListOf<String>()
    private var enabled = true
    private var reachable = listOf(NotificationSettingsResponse.Reachable.ANDROID)
    private var offline = false

    private val tokens = object : PushTokens {
        var allowed = true
        var address: String? = "one"
        var kept: String? = null

        override fun allowed() = allowed
        override suspend fun current(): String? = address.also { calls += "sign up" }
        override fun registered() = kept
        override fun setRegistered(token: String?) {
            kept = token
        }

        override suspend fun retire() {
            calls += "sign off"
        }
    }

    private val api = object : NotificationControllerApi by unused<NotificationControllerApi>() {
        override suspend fun getNotificationSettings(): Response<NotificationSettingsResponse> {
            if (offline) throw IOException("no network")
            return Response.success(NotificationSettingsResponse(enabled, 0, emptyList(), reachable))
        }

        override suspend fun registerDevice(registerDevice: RegisterDevice): Response<Unit> {
            if (offline) throw IOException("no network")
            calls += "register ${registerDevice.token}"
            return Response.success(Unit)
        }

        override suspend fun unregisterDevice(token: String): Response<Unit> {
            if (offline) throw IOException("no network")
            calls += "forget $token"
            return Response.success(Unit)
        }
    }

    private val devices = DeviceRegistrar(
        tokens,
        WatchGuruRepository(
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
        ),
    )

    @Test
    fun `a phone that may notify is registered, at every launch`() = runTest {
        assertTrue(devices.register())
        assertTrue(devices.register())
        assertEquals(listOf("sign up", "register one", "sign up", "register one"), calls)
        assertEquals("one", tokens.kept)
    }

    @Test
    fun `without permission nothing is asked of Google or the server`() = runTest {
        tokens.allowed = false
        assertFalse(devices.register())
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `a permission taken back forgets the phone`() = runTest {
        devices.register()
        calls.clear()
        tokens.allowed = false
        assertFalse(devices.register())
        assertEquals(listOf("forget one", "sign off"), calls)
        assertNull(tokens.kept)
    }

    @Test
    fun `turned off for the account, the phone is forgotten`() = runTest {
        devices.register()
        calls.clear()
        enabled = false
        assertFalse(devices.register())
        assertEquals(listOf("forget one", "sign off"), calls)
    }

    @Test
    fun `no address is asked for while the server cannot send to Android`() = runTest {
        reachable = listOf(NotificationSettingsResponse.Reachable.IOS)
        assertFalse(devices.register())
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `a new address takes the place of the old one`() = runTest {
        devices.register()
        calls.clear()
        devices.moved("two")
        assertEquals(listOf("register two", "forget one"), calls)
        assertEquals("two", tokens.kept)

        calls.clear()
        devices.moved("two")
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `an address that arrives while signed off is not sent`() = runTest {
        devices.moved("two")
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `a sign-out the server did not hear is said again`() = runTest {
        devices.register()
        calls.clear()
        offline = true
        devices.unregister()
        assertEquals(listOf("sign off"), calls)
        assertEquals("one", tokens.kept)

        offline = false
        devices.unregister()
        assertEquals(listOf("sign off", "forget one", "sign off"), calls)
        assertNull(tokens.kept)
    }
}

/** An API nothing in a test is meant to call. */
private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { _, method, _ -> throw IOException("${method.name} is not asked here") } as T

package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When this phone is registered for notifications, and when it is forgotten (#422). */
class DeviceRegistrarTest {

    private fun test(body: suspend TestScope.(FakePush) -> Unit) = runTest { body(FakePush(backgroundScope)) }

    @Test
    fun `a phone that may notify is registered, at every launch`() = test { push ->
        assertTrue(push.devices.register())
        assertTrue(push.devices.register())
        assertEquals(listOf("sign up", "register one", "sign up", "register one"), push.calls)
        assertTrue(push.devices.registered)
    }

    @Test
    fun `without permission nothing is asked of Google or the server`() = test { push ->
        push.allowed = false
        assertFalse(push.devices.register())
        assertEquals(emptyList<String>(), push.calls)
    }

    @Test
    fun `a permission taken back forgets the phone`() = test { push ->
        push.devices.register()
        push.calls.clear()
        push.allowed = false
        assertFalse(push.devices.register())
        assertEquals(listOf("forget one", "sign off"), push.calls)
        assertFalse(push.devices.registered)
        assertNull(push.tokens.known)
    }

    @Test
    fun `turned off for the account, the phone is forgotten`() = test { push ->
        push.devices.register()
        push.calls.clear()
        push.enabled = false
        assertFalse(push.devices.register())
        assertEquals(listOf("forget one", "sign off"), push.calls)
    }

    @Test
    fun `no address is asked for while the server cannot send to Android`() = test { push ->
        push.reachable = listOf(NotificationSettingsResponse.Reachable.IOS)
        assertFalse(push.devices.register())
        assertEquals(emptyList<String>(), push.calls)
    }

    @Test
    fun `a new address takes the place of the old one`() = test { push ->
        push.devices.register()
        push.calls.clear()
        push.devices.moved("two")
        assertEquals(listOf("register two", "forget one"), push.calls)
        assertEquals("two", push.tokens.known)

        push.calls.clear()
        push.devices.moved("two")
        assertEquals(emptyList<String>(), push.calls)
    }

    @Test
    fun `an address that arrives while signed off is not sent`() = test { push ->
        push.devices.moved("two")
        assertEquals(emptyList<String>(), push.calls)

        push.devices.register()
        push.devices.silence()
        push.calls.clear()
        push.devices.moved("two")
        assertEquals(emptyList<String>(), push.calls)
    }

    @Test
    fun `a registration whose answer was lost is still taken back`() = test { push ->
        push.answerLost = true
        assertFalse(push.devices.register())
        assertFalse(push.devices.registered)
        push.calls.clear()

        push.devices.unregister()
        assertEquals(listOf("forget one", "sign off"), push.calls)
        assertNull(push.tokens.known)
    }

    @Test
    fun `a sign-out the server did not hear counts here, and is said again`() = test { push ->
        push.devices.register()
        push.calls.clear()
        push.offline = true
        push.devices.unregister()
        assertEquals(listOf("sign off"), push.calls)
        assertFalse(push.devices.registered)
        assertEquals("one", push.tokens.known)

        push.offline = false
        push.devices.unregister()
        assertEquals(listOf("sign off", "forget one", "sign off"), push.calls)
        assertNull(push.tokens.known)
    }

    @Test
    fun `a sign-out clears and silences at once, however slow the server is`() = test { push ->
        push.devices.register()
        push.calls.clear()
        val held = CompletableDeferred<Unit>()
        push.forgetHeld = held

        assertNull(withTimeoutOrNull(5_000) { push.devices.unregister() })
        assertEquals(1, push.cleared)
        assertFalse(push.devices.registered)

        // Nobody waits for it any more, and it is finished all the same.
        held.complete(Unit)
        runCurrent()
        assertEquals(listOf("forget one", "sign off"), push.calls)
    }

    @Test
    fun `a sign-out does not wait for a registration, which then does not count`() = test { push ->
        push.addressHeld = CompletableDeferred()
        var registered: Boolean? = null
        launch { registered = push.devices.register() }
        runCurrent()

        push.devices.unregister()
        push.addressHeld?.complete(Unit)
        runCurrent()

        assertEquals(false, registered)
        assertFalse(push.devices.registered)
        assertEquals(listOf("sign up"), push.calls)
    }

    @Test
    fun `a screen that closes does not cut a registration off`() = test { push ->
        push.addressHeld = CompletableDeferred()
        val screen = launch { push.devices.register() }
        runCurrent()
        screen.cancel()
        push.addressHeld?.complete(Unit)
        runCurrent()
        assertTrue(push.devices.registered)
    }

    @Test
    fun `a sign-out while the server answers a registration wins`() = test { push ->
        push.registerHeld = CompletableDeferred()
        launch { push.devices.register() }
        runCurrent()

        push.devices.silence()
        push.registerHeld?.complete(Unit)
        runCurrent()

        assertFalse(push.devices.registered)
        // Known all the same, so that it can be taken back.
        assertEquals("one", push.tokens.known)
    }

    @Test
    fun `a sign-out does not wait for Google`() = test { push ->
        push.devices.register()
        push.retireHeld = CompletableDeferred()
        push.devices.unregister()
        assertNull(push.tokens.known)
        assertFalse("sign off" in push.calls)

        push.retireHeld?.complete(Unit)
        runCurrent()
        assertEquals("sign off", push.calls.last())
    }
}

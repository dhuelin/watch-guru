package dev.huelin.watchguru.ui.notifications

import dev.huelin.watchguru.data.FakePush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The card that offers notifications, and the switch in Settings (#422). */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationViewModelsTest {

    private val main = StandardTestDispatcher()
    private val push = FakePush(CoroutineScope(main))
    private val store = object : NotificationAskStore {
        override var closed = false
    }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun card() = NotificationAskViewModel(store, push.repository, push.devices)

    @Test
    fun `the card is offered until it is closed, on every screen`() = runTest(main) {
        val card = card()
        card.look()
        advanceUntilIdle()
        assertTrue(card.offer.value)

        card.close()
        assertFalse(card.offer.value)

        val another = card()
        another.look()
        advanceUntilIdle()
        assertFalse(another.offer.value)
    }

    @Test
    fun `no card for what cannot arrive or was turned off`() = runTest(main) {
        push.enabled = false
        val off = card()
        off.look()
        advanceUntilIdle()
        assertFalse(off.offer.value)

        push.enabled = true
        push.reachable = emptyList()
        val unreachable = card()
        unreachable.look()
        advanceUntilIdle()
        assertFalse(unreachable.offer.value)
    }

    @Test
    fun `without a network the card asks again the next time`() = runTest(main) {
        push.offline = true
        val card = card()
        card.look()
        advanceUntilIdle()
        assertFalse(card.offer.value)

        push.offline = false
        card.look()
        advanceUntilIdle()
        assertTrue(card.offer.value)
    }

    @Test
    fun `the phone follows the switch in Settings`() = runTest(main) {
        val settings = NotificationSettingsViewModel(push.repository, push.devices)
        advanceUntilIdle()

        settings.setEnabled(true)
        advanceUntilIdle()
        assertTrue(push.devices.registered)

        push.calls.clear()
        settings.setEnabled(false)
        advanceUntilIdle()
        assertFalse(push.devices.registered)
        assertEquals(listOf("forget one", "sign off"), push.calls)
    }
}

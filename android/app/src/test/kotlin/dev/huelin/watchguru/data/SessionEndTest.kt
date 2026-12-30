package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.AuthenticationApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Instant

/** Signing out, and somebody else signing in right after it (#422). */
class SessionEndTest {

    private val first = Tokens("a", "refresh a", Instant.MAX)
    private val second = Tokens("b", "refresh b", Instant.MAX)
    private val store = InMemoryTokenStore(first)
    private var cleared = 0

    /** Ending a session at the server is best-effort: here it never gets through. */
    private val auth = Proxy.newProxyInstance(
        AuthenticationApi::class.java.classLoader,
        arrayOf(AuthenticationApi::class.java),
    ) { _, _, _ -> throw IOException("no network") } as AuthenticationApi

    private fun TestScope.end(push: FakePush) = SessionEnd(
        store,
        push.devices,
        SessionRepository(auth, Dispatchers.Unconfined),
        { cleared++ },
        backgroundScope,
    )

    @Test
    fun `whoever signs in while the last session is being ended keeps theirs`() = runTest {
        val push = FakePush(backgroundScope)
        val end = end(push)
        push.devices.register()
        push.forgetHeld = CompletableDeferred()

        end.begin()
        assertTrue(end.underWay)
        assertFalse(push.devices.registered)
        launch {
            end.finished()
            store.save(second)
        }
        runCurrent()
        // The last session is still needed, to have this phone forgotten.
        assertEquals(first, store.tokens())

        push.forgetHeld?.complete(Unit)
        runCurrent()
        assertEquals(second, store.tokens())
        assertEquals(1, cleared)
        assertFalse(end.underWay)
    }

    @Test
    fun `a server that does not answer holds the session for five seconds at most`() = runTest {
        val push = FakePush(backgroundScope)
        val end = end(push)
        push.devices.register()
        push.forgetHeld = CompletableDeferred()

        end.begin()
        advanceTimeBy(5_001)
        assertNull(store.tokens())
        assertFalse(end.underWay)
    }

    @Test
    fun `a sign-out the app was closed in the middle of is finished at the next start`() = runTest {
        val closed = FakePush(backgroundScope)
        closed.devices.register()
        closed.forgetHeld = CompletableDeferred()
        // Its own scope ends with the process.
        val process = TestScope(testScheduler)
        process.end(closed).begin()
        runCurrent()
        process.backgroundScope.cancel()
        assertEquals(first, store.tokens())
        assertTrue(store.signingOut)

        val end = end(FakePush(backgroundScope))
        assertTrue(end.finishIfCutOff())
        assertTrue(end.underWay)
        // The screen and the application both ask.
        assertFalse(end.finishIfCutOff())
        runCurrent()
        assertNull(store.tokens())
        assertEquals(1, cleared)
        assertFalse(store.signingOut)
        assertFalse(end.finishIfCutOff())
    }

    @Test
    fun `a session nobody signed out of stays`() = runTest {
        assertFalse(end(FakePush(backgroundScope)).finishIfCutOff())
        assertEquals(first, store.tokens())
        assertEquals(0, cleared)
    }

    @Test
    fun `clearing that fails does not come back at every start`() = runTest {
        val scope = CoroutineScope(coroutineContext + SupervisorJob() + CoroutineExceptionHandler { _, _ -> })
        val end = SessionEnd(
            store, FakePush(backgroundScope).devices, SessionRepository(auth, Dispatchers.Unconfined),
            { throw IOException("disk") }, scope,
        )
        end.begin()
        runCurrent()
        assertNull(store.tokens())
        assertFalse(store.signingOut)
        scope.cancel()
    }

    @Test
    fun `with nothing to end a sign-in waits for nothing`() = runTest {
        end(FakePush(backgroundScope)).finished()
        assertEquals(first, store.tokens())
    }
}

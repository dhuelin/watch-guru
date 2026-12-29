package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleSignInTest {

    @Test
    fun `the authorize URL asks for a form post with the hashed nonce`() {
        val url = AppleSignIn.authorizeUrl(state = "st", hashedNonce = "abc")
        assertTrue(url.startsWith("https://appleid.apple.com/auth/authorize?"))
        listOf(
            "client_id=dev.huelin.watchguru.signin",
            "redirect_uri=https%3A%2F%2Fwatch-guru-api.fly.dev%2Fapi%2Fv1%2Fauth%2Fapple%2Fcallback",
            "response_type=code%20id_token",
            "response_mode=form_post",
            "scope=name%20email",
            "state=st",
            "nonce=abc",
        ).forEach { assertTrue(it, url.contains(it)) }
    }

    @Test
    fun `reads the token, state and name`() {
        val user = "%7B%22name%22%3A%7B%22firstName%22%3A%22Ada%22%2C%22lastName%22%3A%22Lovelace%22%7D%7D"
        assertEquals(
            AppleCallback.Success("s", "a.b.c", "Ada Lovelace"),
            AppleCallback.parse("watchguru://apple/callback?state=s&id_token=a.b.c&user=$user"),
        )
        assertEquals(
            AppleCallback.Success("s", "a.b.c", null),
            AppleCallback.parse("watchguru://apple/callback?state=s&id_token=a.b.c"),
        )
    }

    @Test
    fun `reads the authorization code when the backend hands it on`() {
        assertEquals(
            AppleCallback.Success("s", "a.b.c", null, code = "c0de.0.x"),
            AppleCallback.parse("watchguru://apple/callback?state=s&id_token=a.b.c&code=c0de.0.x"),
        )
        assertEquals(
            AppleCallback.Success("s", "a.b.c", null, code = null),
            AppleCallback.parse("watchguru://apple/callback?state=s&id_token=a.b.c&code="),
        )
    }

    @Test
    fun `reads an error`() {
        assertEquals(
            AppleCallback.Failure("s", "user_cancelled_authorize"),
            AppleCallback.parse("watchguru://apple/callback?state=s&error=user_cancelled_authorize"),
        )
    }

    @Test
    fun `anything but the app's own complete callback is ignored`() {
        listOf(
            "watchguru://trakt/callback?state=s&id_token=a.b.c",
            "https://apple/callback?state=s&id_token=a.b.c",
            "watchguru://apple/callback?id_token=a.b.c",
            "watchguru://apple/callback?state=s",
            "watchguru://apple/other?state=s&id_token=a.b.c",
        ).forEach { assertNull(it, AppleCallback.parse(it)) }
    }

    @Test
    fun `a name that is missing or malformed is no name`() {
        assertNull(AppleCallback.name("{}"))
        assertNull(AppleCallback.name("not json"))
        assertNull(AppleCallback.name("""{"name":{"firstName":" "}}"""))
        assertEquals("Ada", AppleCallback.name("""{"name":{"firstName":"Ada"}}"""))
    }

    @Test
    fun `a callback is consumed once, and a newer one survives an older consume`() {
        val callbacks = AppleCallbacks()
        val first = AppleCallback.Failure("1", "x")
        val second = AppleCallback.Failure("2", "x")
        callbacks.offer(first)
        callbacks.offer(second)
        callbacks.consume(first)
        assertEquals(second, callbacks.pending.value)
        callbacks.consume(second)
        assertNull(callbacks.pending.value)
    }
}

class PendingAppleSignInTest {

    private var clock = 1_000L

    @Test
    fun `survives the process, as a new holder over the saved state still matches`() {
        val saved = androidx.lifecycle.SavedStateHandle()
        val (state, nonce) = PendingAppleSignIn(saved) { clock }.start(debugBuild = false)
        // What Android hands a recreated view model after process death.
        val restored = androidx.lifecycle.SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val match = PendingAppleSignIn(restored) { clock }.match(AppleCallback.Failure(state, "x"))
        assertEquals(PendingAppleSignIn.Match.Ok(nonce), match)
    }

    @Test
    fun `a debug build's state ends in debug`() {
        val (state, _) = PendingAppleSignIn(androidx.lifecycle.SavedStateHandle()) { clock }.start(debugBuild = true)
        assertTrue(state.endsWith(".debug"))
    }

    @Test
    fun `another flow's state is ignored and leaves this one waiting`() {
        val pending = PendingAppleSignIn(androidx.lifecycle.SavedStateHandle()) { clock }
        val (state, nonce) = pending.start(debugBuild = false)
        assertEquals(PendingAppleSignIn.Match.Foreign, pending.match(AppleCallback.Failure("other", "x")))
        assertEquals(PendingAppleSignIn.Match.Ok(nonce), pending.match(AppleCallback.Failure(state, "x")))
    }

    @Test
    fun `nothing waiting, used once, or too old is expired`() {
        val pending = PendingAppleSignIn(androidx.lifecycle.SavedStateHandle()) { clock }
        assertEquals(PendingAppleSignIn.Match.Expired, pending.match(AppleCallback.Failure("s", "x")))
        val (state, _) = pending.start(debugBuild = false)
        pending.match(AppleCallback.Failure(state, "x"))
        assertEquals(PendingAppleSignIn.Match.Expired, pending.match(AppleCallback.Failure(state, "x")))
        val (late, _) = pending.start(debugBuild = false)
        clock += PendingAppleSignIn.MAX_AGE_MILLIS + 1
        assertEquals(PendingAppleSignIn.Match.Expired, pending.match(AppleCallback.Failure(late, "x")))
    }
}

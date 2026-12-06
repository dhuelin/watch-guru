package dev.huelin.watchguru.ui.plex

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app opens the browser only on Plex's own sign-in page. */
class PlexSignInUrlTest {

    @Test
    fun `Plex's sign-in page, as the server builds it, is accepted`() {
        assertTrue(
            isPlexSignInUrl(
                "https://app.plex.tv/auth#?clientID=watch-guru&code=abc" +
                    "&context%5Bdevice%5D%5Bproduct%5D=Watch%20Guru" +
                    "&forwardUrl=https%3A%2F%2Fwatch-guru-api.fly.dev%2Fapi%2Fv1%2Fstreaming%2Fplex%2Fcallback",
            ),
        )
        assertTrue(isPlexSignInUrl("https://plex.tv/link"))
    }

    @Test
    fun `anything else is refused`() {
        assertFalse(isPlexSignInUrl("http://app.plex.tv/auth"))
        assertFalse(isPlexSignInUrl("https://app.plex.tv.example.com/auth"))
        assertFalse(isPlexSignInUrl("https://evilplex.tv/auth"))
        assertFalse(isPlexSignInUrl("watchguru://plex/callback"))
        assertFalse(isPlexSignInUrl("not a url"))
    }
}

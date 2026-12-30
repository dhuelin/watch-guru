package dev.huelin.watchguru.ui.social

import dev.huelin.watchguru.api.models.OwnSocialProfileResponse
import dev.huelin.watchguru.api.models.Visibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where an invitation leads (#467); the page of a profile on the web needs Android's own Uri, so iOS tests that one. */
class InviteLinkTest {

    private val app = "https://watchguru.moonwiselabs.com/get?src=invite"

    private fun own(
        webProfile: Boolean?,
        hidden: Boolean = false,
        visibility: Visibility = Visibility.APPROVED,
    ) = OwnSocialProfileResponse(
        followers = 0, following = 0, guidelinesAccepted = true, handle = "ana", hidden = hidden,
        name = "Ana", pendingRequests = 0, shareWatching = false, unseenRecommendations = 0,
        visibility = visibility, webProfile = webProfile,
    )

    @Test
    fun `leads to the app without a page of one's own`() {
        assertEquals(app, inviteLink(null))
        assertEquals(app, inviteLink(own(webProfile = null)))
        assertEquals(app, inviteLink(own(webProfile = false)))
    }

    @Test
    fun `names the handle of somebody who can be followed`() {
        assertEquals("ana", inviteHandle(own(webProfile = false)))
        assertEquals("ana", inviteHandle(own(webProfile = false, visibility = Visibility.EVERYONE)))
        assertNull(inviteHandle(null))
    }

    @Test
    fun `a profile nobody can follow is not handed out`() {
        listOf(
            own(webProfile = true, hidden = true),
            own(webProfile = true, visibility = Visibility.ONLY_ME),
        ).forEach {
            assertNull(inviteHandle(it))
            assertEquals(app, inviteLink(it))
        }
    }
}

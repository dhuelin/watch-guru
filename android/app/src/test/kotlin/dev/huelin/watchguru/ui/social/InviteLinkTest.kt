package dev.huelin.watchguru.ui.social

import dev.huelin.watchguru.api.models.OwnSocialProfileResponse
import dev.huelin.watchguru.api.models.Visibility
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where an invitation leads (#467); the page of a profile on the web needs Android's own Uri, so iOS tests that one. */
class InviteLinkTest {

    private val app = "https://watchguru.moonwiselabs.com/get?src=invite"

    private fun own(webProfile: Boolean?, hidden: Boolean = false) = OwnSocialProfileResponse(
        followers = 0, following = 0, guidelinesAccepted = true, handle = "ana", hidden = hidden,
        name = "Ana", pendingRequests = 0, shareWatching = false, unseenRecommendations = 0,
        visibility = Visibility.APPROVED, webProfile = webProfile,
    )

    @Test
    fun `leads to the app without a page of one's own`() {
        assertEquals(app, inviteLink(null))
        assertEquals(app, inviteLink(own(webProfile = null)))
        assertEquals(app, inviteLink(own(webProfile = false)))
    }

    @Test
    fun `a page a moderator has hidden is not handed out`() {
        assertEquals(app, inviteLink(own(webProfile = true, hidden = true)))
    }
}

package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** How a refused social request's reason is read and carried. */
class SocialRepositoryTest {

    @Test
    fun `reads the code from a problem body`() {
        val body = """{"type":"about:blank","status":409,"detail":"That handle is taken.","code":"handle_taken"}"""
        assertEquals("handle_taken", SocialRepository.problemCode(body))
    }

    @Test
    fun `a body without a code, or no body, has none`() {
        assertNull(SocialRepository.problemCode("""{"status":500}"""))
        assertNull(SocialRepository.problemCode("<html>Bad gateway</html>"))
        assertNull(SocialRepository.problemCode(null))
    }

    @Test
    fun `a refusal carries its code, and other failures carry none`() {
        assertEquals("user_not_found", SocialRefusal(404, "user_not_found").socialCode)
        assertNull(ApiResult.Failure.Offline.socialCode)
        assertNull(ApiResult.Failure.Unexpected(400, "Bad Request").socialCode)
        assertNull(ApiResult.Failure.Unexpected(null, "socket closed").socialCode)
    }

    private fun own(pending: Int = 2, unseen: Int = 3, accepted: Boolean = true, hidden: Boolean = false) =
        dev.huelin.watchguru.api.models.OwnSocialProfileResponse(
            followers = 0, following = 0, guidelinesAccepted = accepted, handle = "ana", hidden = hidden,
            name = "Ana", pendingRequests = pending, shareWatching = false, unseenRecommendations = unseen,
            visibility = dev.huelin.watchguru.api.models.Visibility.APPROVED,
        )

    private fun status(own: dev.huelin.watchguru.api.models.OwnSocialProfileResponse?, enabled: Boolean = true) =
        dev.huelin.watchguru.api.models.SocialStatusResponse(
            enabled = enabled, guidelinesUrl = "https://example.com", guidelinesVersion = 2, profile = own,
        )

    @Test
    fun `the Friends badge counts requests and unseen recommendations`() {
        assertEquals(5, badgeCount(status(own())))
    }

    @Test
    fun `no badge without a usable profile`() {
        assertEquals(0, badgeCount(status(null)))
        assertEquals(0, badgeCount(status(own(), enabled = false)))
        assertEquals(0, badgeCount(status(own(accepted = false))))
        assertEquals(0, badgeCount(status(own(hidden = true))))
    }
}

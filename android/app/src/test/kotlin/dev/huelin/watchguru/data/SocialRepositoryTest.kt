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
}

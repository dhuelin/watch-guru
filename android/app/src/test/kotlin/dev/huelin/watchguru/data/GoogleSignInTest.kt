package dev.huelin.watchguru.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telling a user closing the sheet apart from Google refusing the build. */
class GoogleSignInTest {

    @Test
    fun `account reauth failure is a misconfiguration, not a cancel`() {
        assertTrue(GoogleSignIn.isMisconfiguration("[16] Account reauth failed."))
        assertTrue(GoogleSignIn.isMisconfiguration("activity is cancelled by the user. [16] Account reauth failed."))
    }

    @Test
    fun `a plain cancellation stays a cancellation`() {
        assertFalse(GoogleSignIn.isMisconfiguration("activity is cancelled by the user."))
        assertFalse(GoogleSignIn.isMisconfiguration("[16] Cancelled by user."))
        assertFalse(GoogleSignIn.isMisconfiguration(null))
    }
}

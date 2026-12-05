package dev.huelin.watchguru.analytics

import dev.huelin.watchguru.analytics.AnalyticsConsent.Status
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who is counted, from Google's consent answer. */
class AnalyticsConsentTest {

    @Test
    fun `outside the consent regions analytics runs`() {
        assertTrue(AnalyticsConsent.allows(Status.NOT_REQUIRED, gdprApplies = null, purposeConsents = null))
    }

    @Test
    fun `under GDPR it runs only with Purpose 1`() {
        assertTrue(AnalyticsConsent.allows(Status.OBTAINED, gdprApplies = 1, purposeConsents = "1111111111"))
        assertTrue(AnalyticsConsent.allows(Status.OBTAINED, gdprApplies = 1, purposeConsents = "1000000000"))
        assertFalse(AnalyticsConsent.allows(Status.OBTAINED, gdprApplies = 1, purposeConsents = "0111111111"))
        assertFalse(AnalyticsConsent.allows(Status.OBTAINED, gdprApplies = 1, purposeConsents = ""))
        assertFalse(AnalyticsConsent.allows(Status.OBTAINED, gdprApplies = 1, purposeConsents = null))
    }

    @Test
    fun `an answer under another law does not need TCF purposes`() {
        assertTrue(AnalyticsConsent.allows(Status.OBTAINED, gdprApplies = 0, purposeConsents = null))
        assertTrue(AnalyticsConsent.allows(Status.OBTAINED, gdprApplies = null, purposeConsents = null))
    }

    @Test
    fun `no answer yet, or an unknown one, is not consent`() {
        assertFalse(AnalyticsConsent.allows(Status.REQUIRED, gdprApplies = 1, purposeConsents = "1111"))
        assertFalse(AnalyticsConsent.allows(Status.UNKNOWN, gdprApplies = null, purposeConsents = null))
    }
}

package dev.huelin.watchguru.ads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ads start only when switched on, allowed by consent, and after the form (#214). */
class AdsSwitchDecisionTest {

    @Test
    fun startsOnlyWhenAllThreeHold() {
        assertTrue(AdsConsent.shouldStartAds(enabled = true, canRequestAds = true, consentSettled = true))
        assertFalse(AdsConsent.shouldStartAds(enabled = false, canRequestAds = true, consentSettled = true))
        assertFalse(AdsConsent.shouldStartAds(enabled = true, canRequestAds = false, consentSettled = true))
        // Switched on mid-launch while the consent form is still up: wait for it.
        assertFalse(AdsConsent.shouldStartAds(enabled = true, canRequestAds = true, consentSettled = false))
    }
}

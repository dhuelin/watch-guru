package dev.huelin.watchguru.analytics

/**
 * Whether this person's answer to Google's consent form allows analytics.
 *
 * The form is the one the ads already show (UMP, docs/ADS.md), so nobody is
 * asked twice. Outside the regions where it is required, UMP says so and
 * analytics runs. Inside the EEA, UK and Switzerland it runs only if the
 * person agreed to TCF Purpose 1, "Store and/or access information on a
 * device": that is what Analytics' app-instance id is, and the purpose every
 * consent tool shows first. Anyone who declined, or whose answer is unknown,
 * is not counted.
 *
 * Kept apart from Android so the rule is tested on a plain JVM.
 */
object AnalyticsConsent {

    enum class Status { UNKNOWN, REQUIRED, NOT_REQUIRED, OBTAINED }

    /**
     * @param gdprApplies `IABTCF_gdprApplies` as UMP stored it: 1, 0, or null
     *   when it has never been written
     * @param purposeConsents `IABTCF_PurposeConsents`, one '0' or '1' per TCF
     *   purpose starting at Purpose 1
     */
    fun allows(status: Status, gdprApplies: Int?, purposeConsents: String?): Boolean = when (status) {
        Status.NOT_REQUIRED -> true
        // Obtained under a US state law, say, rather than GDPR: those are
        // about selling and sharing data, which Analytics with ads switched
        // off does neither of.
        Status.OBTAINED -> gdprApplies != 1 || purposeConsents?.firstOrNull() == '1'
        Status.UNKNOWN, Status.REQUIRED -> false
    }
}

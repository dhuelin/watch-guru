package com.dhuelin.dev.watchguru.streaming.watchlist;

/**
 * Something about the last watchlist sync the connection screen should say
 * (#305). A code rather than a sentence, so each app says it in the user's
 * language.
 */
public enum WatchlistSyncNotice {
    /** The provider's list came back empty or mostly gone, so nothing was removed here. */
    REMOVALS_HELD_BACK,
    /** The provider's watchlist is at its limit; titles from here could not be added there. */
    PROVIDER_LIST_FULL,
    /** Some titles on the provider's list could not be found in the catalogue. */
    SOME_UNMATCHED,
    /** The provider could not be reached; the next sync tries again. */
    FAILED
}

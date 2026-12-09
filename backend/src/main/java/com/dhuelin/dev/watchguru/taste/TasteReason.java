package com.dhuelin.dev.watchguru.taste;

/** Why a card is in the deck, shown on the card in the apps' own words. */
public enum TasteReason {
    /** A provider recommendation for a title the person liked; comes with that title's name. */
    BECAUSE_YOU_LIKED,
    /** In the genres the person likes most so far. */
    YOUR_GENRES,
    /** Widely known; what the deck starts with, so most early cards are recognised. */
    POPULAR,
    /** Outside the person's usual genres, so the taste does not collapse into one. */
    SOMETHING_NEW
}

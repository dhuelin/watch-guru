package com.dhuelin.dev.watchguru.taste;

/** What somebody said about one card of the taste deck. */
public enum TasteVerdict {
    /** Swipe right: watched it. Goes into the library as completed (or watching). */
    SEEN(1.0),
    /** Swipe up: wants to watch it. The strongest "I like this", into the watchlist. */
    WANT(1.5),
    /** Swipe left. Steers the deck away; leaves it only for a cool-down. */
    NOT_INTERESTED(-1.0),
    /** "Don't know it". No taste signal; the card can come back after a month. */
    SKIP(0.0);

    private final double weight;

    TasteVerdict(double weight) {
        this.weight = weight;
    }

    public double weight() {
        return weight;
    }

    public boolean liked() {
        return weight > 0;
    }
}

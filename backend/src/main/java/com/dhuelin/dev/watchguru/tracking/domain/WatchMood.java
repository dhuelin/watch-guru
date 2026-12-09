package com.dhuelin.dev.watchguru.tracking.domain;

/**
 * How a viewing felt, one per viewing. A short fixed list rather than free
 * text: chips are one tap, and a fixed list can be counted later ("your
 * most tense series this year").
 */
public enum WatchMood {
    HOOKED,
    MIND_BLOWN,
    LAUGHED,
    MOVED,
    TENSE,
    MEH
}

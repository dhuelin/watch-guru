package com.dhuelin.dev.watchguru.social;

/**
 * Why a profile was reported. Few and broad on purpose: the person reporting
 * should not have to work out which of fifteen categories fits, and the
 * moderator reads the note anyway.
 */
public enum ReportReason {
    /** Hateful, harassing or threatening. */
    ABUSE,
    /** Sexual or otherwise inappropriate name. */
    INAPPROPRIATE,
    /** Pretends to be somebody else, including the app or its staff. */
    IMPERSONATION,
    /** Advertising, scams, bots. */
    SPAM,
    OTHER
}

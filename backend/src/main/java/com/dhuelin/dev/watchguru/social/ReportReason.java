package com.dhuelin.dev.watchguru.social;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Why a profile was reported. Few and broad on purpose: the person reporting
 * should not have to work out which of fifteen categories fits, and the
 * moderator reads the note anyway.
 */
@Schema(enumAsRef = true)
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

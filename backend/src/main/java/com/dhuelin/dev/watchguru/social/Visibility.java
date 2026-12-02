package com.dhuelin.dev.watchguru.social;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Who can find a social profile and follow it.
 *
 * <p>There is no setting per list or per item yet: one choice covers the
 * profile, its follower lists and, later, the activity feed, so a user can
 * predict what others see from a single switch.
 */
@Schema(enumAsRef = true)
public enum Visibility {
    /** Nobody else can find, see or follow the profile. Followers it already has see nothing. */
    ONLY_ME,
    /** Findable; a follow is a request the user accepts or declines. */
    APPROVED,
    /** Findable; anybody may follow without asking. */
    EVERYONE
}

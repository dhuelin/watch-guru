package com.dhuelin.dev.watchguru.social;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Who can find a social profile and follow it.
 *
 * <p>One choice covers the profile and its follower lists. What the user
 * watches is shared by a second, separate switch, and then with whoever this
 * one lets follow them: with EVERYONE that is anybody who chooses to.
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

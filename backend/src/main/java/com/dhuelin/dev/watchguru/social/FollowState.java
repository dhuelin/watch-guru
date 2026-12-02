package com.dhuelin.dev.watchguru.social;

import io.swagger.v3.oas.annotations.media.Schema;

/** Where the caller stands with somebody they might follow. */
@Schema(enumAsRef = true)
public enum FollowState {
    NONE,
    /** Asked, and the other person has not answered yet. */
    REQUESTED,
    FOLLOWING
}

package com.dhuelin.dev.watchguru.social;

/** Where the caller stands with somebody they might follow. */
public enum FollowState {
    NONE,
    /** Asked, and the other person has not answered yet. */
    REQUESTED,
    FOLLOWING
}

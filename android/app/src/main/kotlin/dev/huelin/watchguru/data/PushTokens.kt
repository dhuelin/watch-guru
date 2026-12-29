package dev.huelin.watchguru.data

/**
 * This install's address at the push service, and whether it may have one.
 *
 * An interface so that everything around it (registering, forgetting the
 * device on sign-out) can be tested without Firebase, which only a release
 * build has.
 */
interface PushTokens {

    /** Whether Android would show a notification from this app now. */
    fun allowed(): Boolean

    /**
     * Signs this install up with the push service and returns its address,
     * or null when there is none to be had.
     *
     * Null is an ordinary answer rather than an error: a phone without Play
     * Services, one without a network and a debug build are all the same to
     * every caller. There is nothing to register.
     */
    suspend fun current(): String?

    /** The address the backend was last given, or null. Asks nobody. */
    fun registered(): String?

    /** Keeps what the backend was last given; null once it has forgotten it. */
    fun setRegistered(token: String?)

    /** Signs this install off at the push service, and clears what it has shown. */
    suspend fun retire()
}

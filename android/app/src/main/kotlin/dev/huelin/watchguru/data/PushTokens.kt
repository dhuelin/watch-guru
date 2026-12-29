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

    /**
     * The address the backend may know, or null. Kept from just before it is
     * sent until the backend has said it is gone, so that an answer lost on
     * the way never leaves one behind there that this phone has forgotten.
     */
    var known: String?

    /**
     * Whether what arrives is for the person signed in now. Kept on the phone,
     * so that a sign-out counts at once and without a network.
     */
    var listening: Boolean

    /** Takes back what has been shown. */
    fun clearShown()

    /** Signs this install off at the push service. */
    suspend fun retire()
}

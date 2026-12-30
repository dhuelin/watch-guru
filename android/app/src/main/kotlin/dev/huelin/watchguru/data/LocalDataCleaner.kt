package dev.huelin.watchguru.data

/**
 * Everything that has to be wiped on sign-out besides the token.
 *
 * Clearing only the token is not enough on a shared device: cached artwork
 * alone reveals what the previous user was watching. The same goes when a
 * session ended by itself and somebody else signs in ([SessionStart]).
 *
 * Suspending because clearing a disk cache is disk I/O, which has no business
 * on the main thread.
 */
interface LocalDataCleaner {
    suspend fun clear()

    /**
     * What must go when a session ends without a sign-out (it expired), while
     * the local library stays for the same user signing in again: only what
     * could show one account's state to another (#184).
     */
    fun forgetSession() {}
}

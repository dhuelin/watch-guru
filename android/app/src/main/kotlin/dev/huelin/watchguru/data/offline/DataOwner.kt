package dev.huelin.watchguru.data.offline

/**
 * Whose the library, the lists and the waiting changes on this phone are.
 *
 * A session can end without a sign-out, and then all of them stay: the marks
 * that wait are sent once the same person is back. Sent for anybody else they
 * would file one person's viewing under another's account, so the account
 * they were made for is written down beside them.
 */
class DataOwner(private val files: FileStore) {

    /**
     * For a session that is already there. An install from before this was
     * written down says nothing about its data, and the session does.
     */
    fun claim(accountId: String?) {
        if (accountId != null && files.read(FILE_NAME) == null) files.write(FILE_NAME, accountId)
    }

    /**
     * Before a new session is saved, so that nothing can be sent or shown
     * with it that is not its own.
     *
     * Data that nobody is known to own goes too. The name goes first and
     * comes back last: cut off in between, the next sign-in clears again.
     */
    suspend fun handOver(accountId: String?, clear: suspend () -> Unit) {
        if (accountId != null && files.read(FILE_NAME) == accountId) return
        forget()
        clear()
        // Not claim(): a name that could not be deleted must not stay on
        // what is now somebody else's.
        if (accountId != null) files.write(FILE_NAME, accountId)
    }

    /** Signed out: nothing is left that could be anybody's. */
    fun forget() = files.delete(FILE_NAME)

    private companion object {
        const val FILE_NAME = "owner.txt"
    }
}

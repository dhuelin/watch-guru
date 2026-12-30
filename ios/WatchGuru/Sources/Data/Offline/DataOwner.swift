import Foundation

/// Whose the library, the lists and the waiting changes on this phone are.
///
/// A session can end without a sign-out, and then all of them stay: the marks
/// that wait are sent once the same person is back. Sent for anybody else they
/// would file one person's viewing under another's account, so the account
/// they were made for is written down beside them (#437, #497).
struct DataOwner: Sendable {

    private static let fileName = "owner.txt"

    let store: OfflineStore

    /// For a session that is already there. An install from before this was
    /// written down says nothing about its data, and the session does.
    func claim(_ accountId: String?) {
        guard let accountId, store.read(Self.fileName) == nil else { return }
        store.write(Self.fileName, Data(accountId.utf8))
    }

    /// Before a new session is saved, so that nothing can be sent or shown
    /// with it that is not its own.
    ///
    /// Data that nobody is known to own goes too. The name goes first and
    /// comes back last: cut off in between, the next sign-in clears again.
    @MainActor
    func handOver(to accountId: String?, clear: @MainActor () async -> Void) async {
        if let accountId, store.read(Self.fileName) == Data(accountId.utf8) { return }
        forget()
        await clear()
        // Not claim(): a name that could not be deleted must not stay on what
        // is now somebody else's.
        if let accountId { store.write(Self.fileName, Data(accountId.utf8)) }
    }

    /// Signed out: nothing is left that could be anybody's.
    func forget() {
        store.delete(Self.fileName)
    }
}

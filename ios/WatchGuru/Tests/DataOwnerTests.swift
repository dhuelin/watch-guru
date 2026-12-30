import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Whose the waiting changes and the kept lists are, when a session ended
/// without a sign-out and somebody signs in (#437, #497).
@Suite(.timeLimit(.minutes(1)))
@MainActor
struct DataOwnerTests {

    private let server = StubServer()
    private let store = InMemoryOfflineStore()
    private let tokens = InMemoryTokenStore()
    private let queue: MutationQueue
    private let cache: SnapshotCache
    private let owner: DataOwner
    private let offline: OfflineClient
    private let signIn: SignInModel

    init() {
        let folder = FileManager.default.temporaryDirectory.appending(path: "data-owner-\(UUID().uuidString)")
        queue = MutationQueue(store: store)
        cache = SnapshotCache(store: store)
        owner = DataOwner(store: store)
        let sessions = SessionClient(baseURL: server.baseURL, requests: StubRequests())
        let client = WatchGuruClient(
            baseURL: server.baseURL, tokens: tokens, sessions: sessions, requests: StubRequests())
        offline = OfflineClient(
            client: client, cache: cache, queue: queue,
            feed: WidgetFeedStore(directory: folder),
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art"))
        )
        signIn = SignInModel(tokens: tokens, client: client, sessions: sessions)
        signIn.onStarting = { [owner, offline, tokens] session in
            await owner.handOver(to: session.accountId) {
                // Before there is a session to send anything with.
                #expect(tokens.tokens() == nil)
                await offline.clearLocalData()
            }
        }
    }

    /// A token as the server issues it: its `sub` is the account.
    private static func token(_ account: String) -> String {
        let claims = Data(#"{"iss":"watch-guru","sub":"\#(account)"}"#.utf8).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        return "e30.\(claims).c2ln"
    }

    /// Signs in through the email sheet, the one way a test can go.
    private func signIn(as account: String) async {
        let token = Self.token(account)
        server.answers { request in
            guard request.path.hasPrefix("/api/v1/auth/") else { return StubServer.usual(request) }
            return .json(SessionResponse(
                accessToken: token, expiresIn: 900, newAccount: false, refreshToken: "refresh",
                refreshTokenExpiresAt: Date(timeIntervalSince1970: 1_800_000_000), tokenType: "Bearer"))
        }
        let sheet = signIn.emailSignIn()
        sheet.email = "\(account)@example.com"
        sheet.password = "a password"
        await sheet.submit()
        #expect(tokens.tokens()?.accountId == account)
    }

    /// A mark waits and a library is kept, then the session ends by itself.
    private func expireWithAMarkWaiting() {
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }
        cache.put(SnapshotCache.Key.library, ["a series"])
        tokens.clear()
        signIn.sessionExpired()
    }

    private var keptLibrary: [String]? {
        cache.get(SnapshotCache.Key.library, as: [String].self)?.value
    }

    /// The changes that arrived, without the requests of signing in.
    private var sent: [String] {
        server.changes.filter { !$0.contains("/auth/") }
    }

    @Test("the same person back after a lost session has their changes sent")
    func samePerson() async {
        await signIn(as: "anna")
        expireWithAMarkWaiting()

        await signIn(as: "anna")
        #expect(keptLibrary == ["a series"])
        await offline.sync()

        #expect(sent == [StubServer.Path.unmark(1)])
    }

    @Test("somebody else signing in after a lost session sends nothing and starts empty")
    func somebodyElse() async {
        await signIn(as: "anna")
        expireWithAMarkWaiting()

        await signIn(as: "ben")
        #expect(keptLibrary == nil)
        await offline.sync()
        #expect(sent.isEmpty)

        // From here on it is theirs.
        expireWithAMarkWaiting()
        await signIn(as: "ben")
        #expect(queue.pending().count == 1)
    }

    @Test("a session from before the account was written down keeps its changes")
    func claimed() async {
        owner.claim("anna")
        expireWithAMarkWaiting()

        await signIn(as: "anna")

        #expect(queue.pending().count == 1)
    }

    @Test("changes of nobody known go to nobody")
    func unknown() async {
        expireWithAMarkWaiting()

        await signIn(as: "anna")

        #expect(queue.pending().isEmpty)
        #expect(keptLibrary == nil)
    }

    @Test("a deletion that fails is over, and leaves the account signed in")
    func deletionRefused() async {
        await signIn(as: "anna")
        server.answers { _ in .status(500) }

        await signIn.deleteAccount()

        #expect(!signIn.isDeletingAccount)
        #expect(signIn.accountError != nil)
        #expect(signIn.state == .signedIn)
        #expect(tokens.tokens()?.accountId == "anna")
    }

    @Test("a deletion that ends late does not sign out who came next")
    func deletionEndsLate() async {
        await signIn(as: "anna")
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .done
        }
        let deletion = Task { await signIn.deleteAccount() }
        await gate.reached()
        #expect(signIn.isDeletingAccount)
        tokens.clear()
        signIn.sessionExpired()

        await signIn(as: "ben")
        gate.open()
        await deletion.value

        #expect(!signIn.isDeletingAccount)
        #expect(signIn.state == .signedIn)
        #expect(tokens.tokens()?.accountId == "ben")
    }

    @Test("the account is read from the token, and only from one that has it")
    func accountOfAToken() {
        func account(_ token: String) -> String? {
            Tokens(accessToken: token, refreshToken: "refresh", expiresIn: 900).accountId
        }
        // Lengths that need every kind of padding.
        for name in ["a", "ab", "abc", "0b9e6c0e-7f0e-4a52-9a43-5d6f6f1f3a11"] {
            #expect(account(Self.token(name)) == name)
        }
        #expect(account("access") == nil)
        #expect(account("e30.e30.c2ln") == nil)
        #expect(account("a.%%%.c") == nil)
    }
}

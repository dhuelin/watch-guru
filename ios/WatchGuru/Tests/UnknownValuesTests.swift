import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The server learns a value after this build was made (#438): one row may
/// say less, but no list and no screen fails over it.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct UnknownValuesTests {

    private let server = StubServer()

    private var client: WatchGuruClient {
        WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests())
    }

    private func decoded<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
        try WatchGuruAPIAPIConfiguration.shared.codableHelper.jsonDecoder.decode(type, from: Data(json.utf8))
    }

    @Test func aRowWithANewStatusKeepsTheList() throws {
        let entries = try decoded(
            [LibraryEntry].self, #"[{"itemId":3,"status":"REWATCHING"},{"itemId":4,"status":"WATCHING"}]"#)

        #expect(entries.map(\.status) == [.unknownDefaultOpenApi, .watching])
    }

    /// The row in the history leaves a mood it has no word for out.
    @Test func aViewingWithANewMoodKeepsItsRating() throws {
        let row = #"{"id":1,"primaryTitle":"Severance","rewatch":false,"titleId":7,"watchedAt":"2026-12-30T20:00:00Z","rating":8,"mood":"#
        let new = try decoded(WatchEventResponse.self, row + #""BORED"}"#)
        #expect(new.moodText == nil)
        #expect(new.reviewHeard.count == 1)

        let known = try decoded(WatchEventResponse.self, row + #""MIND_BLOWN"}"#)
        #expect(known.moodText?.emoji == "🤯")
        #expect(known.reviewHeard.count == 2)
    }

    @Test func anEnumOnItsOwnOrInAListReadsToo() throws {
        #expect(try decoded([Visibility].self, #"["FRIENDS_OF_FRIENDS","EVERYONE"]"#)
            == [.unknownDefaultOpenApi, .everyone])
        let settings = try decoded(NotificationSettingsResponse.self, #"{"enabled":true,"registeredDevices":1,"series":[],"reachable":["VISION","IOS"]}"#)
        #expect(settings.reachesIPhone)
    }

    @Test func aHitOfANewKindIsLeftOut() async throws {
        let page = SearchResponse(
            page: 1,
            results: [
                SearchHit(providerId: 1, title: "A podcast", titleType: .unknownDefaultOpenApi),
                SearchHit(providerId: 2, title: "A film", titleType: .movie),
            ],
            totalPages: 1, totalResults: 2)
        server.answers { _ in .json(page) }

        #expect(try await client.search("a").results.map(\.providerId) == [2])
        #expect(try await client.trending().results.map(\.providerId) == [2])
        #expect(try await client.popularAnime().results.map(\.providerId) == [2])
    }

    /// The server would refuse it, now or from the queue.
    @Test func aTitleOfANewKindIsNeitherSentNorQueued() async {
        server.answers { _ in .unreachable }
        let folder = FileManager.default.temporaryDirectory.appending(path: "unknown-tests-\(UUID().uuidString)")
        let queue = MutationQueue(store: InMemoryOfflineStore())
        let offline = OfflineClient(
            client: client,
            cache: SnapshotCache(store: InMemoryOfflineStore()),
            queue: queue,
            feed: WidgetFeedStore(directory: folder),
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art")))

        let written = await offline.addToLibrary(
            AddToWatchlist(providerId: 7, titleType: .unknownDefaultOpenApi), source: .friend)

        #expect(written == .failed(.unexpected(status: nil, message: "unknown title type")))
        #expect(queue.pending().isEmpty)
    }

    /// The server would refuse every save, whatever else was changed.
    @Test func aProfileIsNotSavedWithANewVisibility() {
        func complete(_ visibility: WatchGuruAPI.Visibility) -> Bool {
            EditSocialProfileView.complete(handle: "walt", check: nil, name: "Walt", visibility: visibility)
        }
        #expect(complete(.approved))
        #expect(!complete(.unknownDefaultOpenApi))
    }

    /// Saving the picks would send a new genre back under a name the server
    /// does not take, and lose all of them.
    @Test func aNewGenreIsNotSentBack() async throws {
        server.answers { request in
            guard request.method == "GET" else { return .done }
            return request.path.hasSuffix("/deck")
                ? .json(TasteDeckResponse(cards: []))
                : StubServer.Answer(status: 200, body: Data(#"""
                    {"genres":["WESTERN","DRAMA"],"kinds":"PODCASTS","notInterested":0,"seen":0,"skipped":0,"want":0,
                     "topGenres":[{"genre":"WESTERN","share":0.6},{"genre":"DRAMA","share":0.4}]}
                    """#.utf8))
        }
        let model = TasteSetupModel(client: client)

        await model.start()

        #expect(model.genres == [.drama])
        #expect(model.kinds == .both)
        #expect(model.profile?.topGenres.map(\.genre) == [.drama])
    }
}

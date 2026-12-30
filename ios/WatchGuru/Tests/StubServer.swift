import Foundation
import WatchGuruAPI
@testable import WatchGuru

/// A server for tests (#412).
///
/// Answers the generated client's requests inside the test process, so a
/// test can say what the server answers, see what reached it and in which
/// order, and hold an answer back. Until this existed every test of the
/// offline client talked to an address nothing answers on, and so could
/// only ever show what happens without a connection.
///
/// Each test has a server of its own, told apart by the host name in the
/// client's base URL: the tests run side by side, and `URLProtocol` offers a
/// class to hang one on, not an instance.
final class StubServer: @unchecked Sendable {

    /// What reached the server.
    struct Request: Equatable, Sendable {
        let method: String
        let path: String
        let body: Data
        /// The question after the path, as it was sent.
        var query: String?

        /// Method and path, as a request line reads.
        var line: String { "\(method) \(path)" }

        /// The `clientRef` of a mark, if the body has one.
        var clientRef: String? {
            let fields = try? JSONSerialization.jsonObject(with: body) as? [String: Any]
            return fields?["clientRef"] as? String
        }
    }

    /// What the server says.
    struct Answer: Sendable {
        var status = 204
        var body = Data()
        /// Set for an answer that never comes: the connection fails this way.
        var failure: URLError.Code?
        var headers: [String: String] = [:]

        /// Done, with nothing to say about it.
        static let done = Answer()
        /// What a phone without a connection gets.
        static let unreachable = Answer(failure: .notConnectedToInternet)

        static func status(_ status: Int) -> Answer {
            Answer(status: status)
        }

        /// Too busy just now; to be asked again after so many seconds.
        static func busy(for seconds: Int) -> Answer {
            Answer(status: 429, headers: ["Retry-After": "\(seconds)"])
        }

        /// A body as the server would write it, so the client can read it.
        static func json(_ value: some Encodable) -> Answer {
            let encoder = WatchGuruAPIAPIConfiguration.shared.codableHelper.jsonEncoder
            return Answer(status: 200, body: (try? encoder.encode(value)) ?? Data())
        }

        /// Success, in words this version of the app cannot read.
        static let unreadable = Answer(status: 200, body: Data("{}".utf8))
    }

    /// Paths the offline client's changes go to.
    enum Path {
        static let mark = "POST /api/v1/me/watch-events/episode"
        static let upTo = "POST /api/v1/me/watch-events/episodes/up-to"
        static let season = "POST /api/v1/me/watch-events/episodes/season"
        static let upNext = "GET /api/v1/me/up-next"
        static let comingUp = "GET /api/v1/me/coming-up"

        static func unmark(_ episodeId: Int64) -> String {
            "DELETE /api/v1/me/watch-events/episodes/\(episodeId)"
        }
    }

    let host = "stub-\(UUID().uuidString.lowercased()).invalid"
    var baseURL: URL { URL(string: "https://\(host)")! }

    private let lock = NSLock()
    private var seen: [Request] = []
    private var inFlight = 0
    private var most = 0
    private var rule: @Sendable (Request) async -> Answer = { StubServer.usual($0) }

    init() {
        StubServer.servers.add(self)
    }

    /// What a working server answers to the requests these tests make.
    static func usual(_ request: Request) -> Answer {
        switch request.line {
        case Path.mark,
             _ where request.line.hasSuffix("/review"):
            .json(WatchEventResponse(
                id: 1, primaryTitle: "Series", rewatch: false, titleId: 9,
                watchedAt: Date(timeIntervalSince1970: 1_800_000_000)))
        case Path.upTo, Path.season:
            .json(BulkMarkResponse(
                airedEpisodes: 10, alreadyWatched: 0, newlyMarked: 3, titleId: 1, watchedEpisodes: 3))
        case Path.upNext, Path.comingUp:
            Answer(status: 200, body: Data("[]".utf8))
        default:
            .done
        }
    }

    /// Says what the server answers from now on.
    func answers(_ rule: @escaping @Sendable (Request) async -> Answer) {
        lock.withLock { self.rule = rule }
    }

    /// Everything that reached the server, in the order it arrived.
    var requests: [Request] { lock.withLock { seen } }

    /// The request lines of the changes that arrived, in order. Reads are
    /// left out: the app makes them when it pleases.
    var changes: [String] {
        requests.filter { $0.method != "GET" }.map(\.line)
    }

    /// The most requests for a change the server had in hand at one time.
    var mostAtOnce: Int { lock.withLock { most } }

    fileprivate func answer(_ request: Request) async -> Answer {
        let change = request.method != "GET"
        let rule: @Sendable (Request) async -> Answer = lock.withLock {
            seen.append(request)
            if change {
                inFlight += 1
                most = max(most, inFlight)
            }
            return self.rule
        }
        let answer = await rule(request)
        if change { lock.withLock { inFlight -= 1 } }
        return answer
    }

    /// The URL session that reaches the stub servers, for what does not go
    /// through the generated client.
    static var session: URLSession { StubProtocol.session }

    // MARK: - Finding the server a request is for

    /// The servers of the tests under way. Never emptied: a few dozen small
    /// objects for the length of a test run.
    private final class Servers: @unchecked Sendable {
        private let lock = NSLock()
        private var byHost: [String: StubServer] = [:]

        func add(_ server: StubServer) {
            lock.withLock { byHost[server.host] = server }
        }

        func named(_ host: String?) -> StubServer? {
            guard let host else { return nil }
            return lock.withLock { byHost[host] }
        }
    }

    private static let servers = Servers()

    fileprivate static func named(_ host: String?) -> StubServer? {
        servers.named(host)
    }
}

/// Something a test holds shut and opens later.
///
/// A server that waits here before answering is a request in flight for as
/// long as the test likes, which is the only way to see what the app does
/// meanwhile.
final class Gate: @unchecked Sendable {

    private let lock = NSLock()
    private var isOpen = false
    private var arrived = 0
    private var held: [CheckedContinuation<Void, Never>] = []

    /// Returns once the gate is open.
    func pass() async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            let through: Bool = lock.withLock {
                arrived += 1
                if !isOpen { held.append(continuation) }
                return isOpen
            }
            if through { continuation.resume() }
        }
    }

    /// Returns once `count` have come to the gate, open or shut.
    ///
    /// Looks again and again rather than wait to be called: a request that
    /// never comes must end the test at its time limit, and a test that waits
    /// for a call cannot be ended. One of those held a whole run until the
    /// machine was taken away, with nothing in the log to say which it was.
    func reached(_ count: Int = 1) async {
        while lock.withLock({ arrived < count }) {
            do { try await Task.sleep(for: .milliseconds(2)) } catch { return }
        }
    }

    /// Lets through whoever waits, and everyone after them.
    func open() {
        let waiting: [CheckedContinuation<Void, Never>] = lock.withLock {
            isOpen = true
            let waiting = held
            held = []
            return waiting
        }
        waiting.forEach { $0.resume() }
    }
}

/// True the first time it is asked, false ever after.
final class Once: @unchecked Sendable {

    private let lock = NSLock()
    private var asked = false

    func first() -> Bool {
        lock.withLock {
            let first = !asked
            asked = true
            return first
        }
    }
}

/// Sends the generated client's requests to the stub servers instead of the
/// network.
struct StubRequests: RequestBuilderFactory {

    func getNonDecodableBuilder<T>() -> RequestBuilder<T>.Type {
        StubRequestBuilder<T>.self
    }

    func getBuilder<T: Decodable>() -> RequestBuilder<T>.Type {
        StubDecodableRequestBuilder<T>.self
    }
}

private final class StubRequestBuilder<T: Sendable>: URLSessionRequestBuilder<T>, @unchecked Sendable {
    override func createURLSession() -> any URLSessionProtocol { StubProtocol.session }
}

private final class StubDecodableRequestBuilder<T: Decodable & Sendable>:
    URLSessionDecodableRequestBuilder<T>, @unchecked Sendable {
    override func createURLSession() -> any URLSessionProtocol { StubProtocol.session }
}

/// Carries a value the compiler cannot see is safe across to a task.
private struct Sent<Value>: @unchecked Sendable {
    let value: Value
    init(_ value: Value) { self.value = value }
}

/// Where a request for a stub server ends up instead of on the network.
private final class StubProtocol: URLProtocol, @unchecked Sendable {

    /// The one URL session whose requests come here.
    static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubProtocol.self]
        return URLSession(configuration: configuration)
    }()

    private let lock = NSLock()
    private var work: Task<Void, Never>?

    override class func canInit(with request: URLRequest) -> Bool {
        StubServer.named(request.url?.host) != nil
    }

    override class func canonicalRequest(for request: URLRequest) -> URLRequest {
        request
    }

    override func startLoading() {
        guard let url = request.url, let server = StubServer.named(url.host) else {
            client?.urlProtocol(self, didFailWithError: URLError(.cannotFindHost))
            return
        }
        let asked = StubServer.Request(
            method: request.httpMethod ?? "GET", path: url.path, body: Self.body(of: request), query: url.query)
        // Not `[self]`, nor a plain copy of it: URLProtocol is not Sendable,
        // and the compiler will not send this one to the task whatever the
        // class says. In a Sendable box it goes. URLSession lets a protocol
        // call its client from any thread.
        let box = Sent(self)
        let task = Task {
            let me = box.value
            let answer = await server.answer(asked)
            // Given up meanwhile: URLSession has told the caller so itself.
            guard !Task.isCancelled else { return }
            if let failure = answer.failure {
                me.client?.urlProtocol(me, didFailWithError: URLError(failure))
                return
            }
            guard let response = HTTPURLResponse(
                url: url, statusCode: answer.status, httpVersion: "HTTP/1.1",
                headerFields: answer.headers.merging(["Content-Type": "application/json"]) { $1 }
            ) else { return }
            me.client?.urlProtocol(me, didReceive: response, cacheStoragePolicy: .notAllowed)
            if !answer.body.isEmpty { me.client?.urlProtocol(me, didLoad: answer.body) }
            me.client?.urlProtocolDidFinishLoading(me)
        }
        lock.withLock { work = task }
    }

    override func stopLoading() {
        lock.withLock { work }?.cancel()
    }

    /// The body, which URLSession hands a protocol as a stream.
    private static func body(of request: URLRequest) -> Data {
        if let body = request.httpBody { return body }
        guard let stream = request.httpBodyStream else { return Data() }
        stream.open()
        defer { stream.close() }
        var body = Data()
        var buffer = [UInt8](repeating: 0, count: 4096)
        while stream.hasBytesAvailable {
            let read = stream.read(&buffer, maxLength: buffer.count)
            guard read > 0 else { break }
            body.append(buffer, count: read)
        }
        return body
    }
}

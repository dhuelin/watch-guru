import Foundation
import WatchGuruAPI

/// The last API calls this device made, for the Diagnostics screen (#323).
///
/// Method, path, status and duration only: never a header, a query string or a
/// body, and any path segment that could be a token (a shared list's link, a
/// webhook secret) is masked before it is stored. Kept in memory, so it is
/// gone when the app quits.
final class APILog: @unchecked Sendable {

    static let shared = APILog()
    static let capacity = 50

    struct Entry: Equatable, Sendable {
        let date: Date
        let method: String
        let path: String
        /// Nil when no answer came back (offline, timed out).
        let status: Int?
        let milliseconds: Int
    }

    private let lock = NSLock()
    private var entries: [Entry] = []
    private var started: [ObjectIdentifier: Date] = [:]

    /// Newest first.
    func recent() -> [Entry] {
        lock.withLock { entries.reversed() }
    }

    func clear() {
        lock.withLock { entries.removeAll() }
    }

    func began(_ id: ObjectIdentifier, at date: Date = .now) {
        lock.withLock { started[id] = date }
    }

    func finished(_ id: ObjectIdentifier, request: URLRequest, status: Int?, at date: Date = .now) {
        lock.withLock {
            let start = started.removeValue(forKey: id) ?? date
            entries.append(Entry(
                date: start,
                method: request.httpMethod ?? "GET", // not copy
                path: Self.safePath(request.url),
                status: status,
                milliseconds: max(0, Int(date.timeIntervalSince(start) * 1000))
            ))
            if entries.count > Self.capacity {
                entries.removeFirst(entries.count - Self.capacity)
            }
        }
    }

    /// The path without its query, with every segment that looks like a
    /// secret replaced by `•••`: anything of 16 or more characters that is
    /// not a plain word, and everything after `hooks` or `shared`.
    static func safePath(_ url: URL?) -> String {
        guard let url else { return "?" }
        var masking = false
        let segments = url.path.split(separator: "/", omittingEmptySubsequences: false).map { segment -> String in
            let part = String(segment)
            defer {
                if ["hooks", "webhooks", "webhook", "shared"].contains(part.lowercased()) { masking = true } // not copy
            }
            if part.isEmpty { return part }
            if masking { return "•••" } // not copy
            let plainWord = part.allSatisfy { $0.isLetter || $0 == "-" || $0 == "_" }
            return part.count >= 16 && !plainWord ? "•••" : part // not copy
        }
        return segments.joined(separator: "/")
    }
}

/// Feeds ``APILog`` from the generated client's hooks. Changes no request.
struct APILogInterceptor: OpenAPIInterceptor {

    let log: APILog

    func intercept<T>(
        urlRequest: URLRequest,
        urlSession: URLSessionProtocol,
        requestBuilder: RequestBuilder<T>,
        completion: @Sendable @escaping (Result<URLRequest, Error>) -> Void
    ) {
        completion(.success(urlRequest))
    }

    func retry<T>(
        urlRequest: URLRequest,
        urlSession: URLSessionProtocol,
        requestBuilder: RequestBuilder<T>,
        data: Data?,
        response: URLResponse?,
        error: Error,
        completion: @Sendable @escaping (OpenAPIInterceptorRetry) -> Void
    ) {
        completion(.dontRetry)
    }

    func willSendRequest<T>(urlRequest: URLRequest, urlSession: URLSessionProtocol, requestBuilder: RequestBuilder<T>) {
        log.began(ObjectIdentifier(requestBuilder))
    }

    func didReceiveResponse<T>(
        urlRequest: URLRequest,
        urlSession: URLSessionProtocol,
        requestBuilder: RequestBuilder<T>,
        data: Data?,
        response: URLResponse?,
        error: Error?
    ) {
        log.finished(
            ObjectIdentifier(requestBuilder),
            request: urlRequest,
            status: (response as? HTTPURLResponse)?.statusCode
        )
    }
}

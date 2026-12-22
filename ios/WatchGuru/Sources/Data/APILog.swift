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

    /// Segments after which everything is a secret: a webhook's, a shared
    /// list's token.
    static let secretAfter: Set<String> = ["hooks", "webhooks", "webhook", "shared"] // not copy
    /// Segments followed by one that names someone else (a handle) or holds a
    /// push token: that one is masked, the rest stays readable.
    static let personAfter: Set<String> = ["users", "handles", "blocks", "followers", "following", "requests", "profiles", "devices"] // not copy
    static let mask = "•••" // not copy

    /// The path without its query, with every segment that could be a secret
    /// or another person's handle replaced by `•••`: everything after `hooks`
    /// or `shared`, the one segment after `users`, `blocks` and the like, and
    /// anything of 16 or more characters that is not a plain word.
    static func safePath(_ url: URL?) -> String {
        guard let url else { return "?" }
        var maskRest = false
        var maskNext = false
        let segments = url.path.split(separator: "/", omittingEmptySubsequences: false).map { segment -> String in
            let part = String(segment)
            if part.isEmpty { return part }
            let masked: String
            if maskRest || maskNext {
                masked = mask
            } else {
                let plainWord = part.allSatisfy { $0.isLetter || $0 == "-" || $0 == "_" }
                masked = part.count >= 16 && !plainWord ? mask : part
            }
            let lower = part.lowercased()
            if maskNext { maskNext = false } else { maskNext = personAfter.contains(lower) }
            if secretAfter.contains(lower) { maskRest = true }
            return masked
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

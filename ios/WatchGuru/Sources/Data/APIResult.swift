import Foundation

/// What went wrong talking to the backend.
///
/// Deliberately not a bare `Error`: these cases are shown differently, and
/// collapsing them pushes the "what do we tell the user" decision into every
/// screen. The distinction that matters most is ``offline`` versus
/// ``upstream`` — the backend keeps serving a user's own library when TMDB is
/// down, so "the catalogue is unavailable" and "you have no connection" are
/// genuinely different, and only one of them means their data is unreachable.
enum APIFailure: Error, Equatable, Sendable {
    /// No usable network. Reads may still be served from cache.
    case offline
    /// Token missing, expired or rejected. Re-authenticate.
    case unauthorised
    /// Absent, or belongs to someone else.
    case notFound
    /// The backend reached us but could not reach TMDB.
    case upstream
    case unexpected(status: Int?, message: String?)
    /// Refused for now, with the server's reason and the seconds it asks to
    /// wait. Only from the email sign-in calls, which say how long.
    case paused(code: String, seconds: Int)
}

extension APIFailure {

    /// Whether the server said nothing at all: no connection, or a request
    /// that failed on the way for another reason of the connection's own
    /// (those carry URLSession's or the generated client's code, which is
    /// below zero). The change it carried may or may not have arrived, so
    /// it is kept and sent again, never treated as refused (#412).
    var unanswered: Bool {
        switch self {
        case .offline: true
        case .unexpected(let status?, _): status < 0
        default: false
        }
    }

    /// The heading over ``message`` on a full-screen failure.
    ///
    /// Never the message again. The generic case used to say "Something went
    /// wrong" as the heading and "Something went wrong." beneath it, which
    /// spends two lines on one thought and leaves the reader with neither what
    /// failed nor what to do.
    var title: String {
        switch self {
        case .offline: String(localized: "Offline")
        case .upstream: String(localized: "Catalogue unavailable")
        case .notFound: String(localized: "Not available")
        case .unauthorised, .unexpected, .paused: String(localized: "Couldn't load this")
        }
    }

    /// The one line the user reads. The offline and provider-down sentences are
    /// in the copy table in `docs/DESIGN.md` and shared with Android verbatim.
    var message: String {
        switch self {
        case .offline:
            String(localized: "Offline — changes will sync when you reconnect.")
        case .upstream:
            String(localized: "Couldn't reach the catalogue. Your library is still up to date.")
        case .notFound:
            String(localized: "This may have been removed, or it isn't in the catalogue yet.")
        case .unauthorised, .unexpected, .paused:
            String(localized: "Something went wrong.")
        }
    }

    var symbol: String {
        switch self {
        case .offline, .upstream: "icloud.slash"
        // A warning, not a magnifying glass: the glass is this app's symbol
        // for search, and on a failure it read as "no results".
        case .notFound, .unauthorised, .unexpected, .paused: "exclamationmark.triangle"
        }
    }
}

/// What a screen is showing right now.
///
/// Four states, all designed. `refreshing` is separate from `loading` because
/// a cached screen must keep its content while updating underneath — replacing
/// a populated library with a spinner every time the user returns to it is
/// worse than briefly stale rows.
enum ViewState<Value> {
    case loading
    case refreshing(Value)
    case content(Value)
    case empty
    case failed(APIFailure)

    var value: Value? {
        switch self {
        case .content(let value), .refreshing(let value): value
        case .loading, .empty, .failed: nil
        }
    }
}

/// A screen's first load, tried again quietly before it gives up (#298).
///
/// Only a first load, when there is nothing on screen to keep: a refresh
/// that fails keeps the screen's content instead. At launch one failure is
/// often passing (the session being renewed alongside other calls, the
/// server just started), and an error page with Retry as the very first
/// thing a user sees is worse than a skeleton for a few seconds more.
/// Only failures that may pass are tried again: an unexpected answer and an
/// unreachable catalogue. Offline is not (the cache already answered what it
/// could), nor a refused session (the client has already renewed it once) or
/// a missing title, which would only arrive four seconds later.
///
/// Main-actor bound, as every screen model calling it is, so the closure it
/// is handed never crosses an isolation boundary.
@MainActor
enum FirstLoad {
    /// How long a first load may take before the list shows as it was last
    /// seen (#439). A connection that is slow rather than gone answers late
    /// or not at all, and the copy on the phone is worth more meanwhile than
    /// a skeleton for half a minute. The answer replaces it when it comes.
    static let keptCopyAfter: Duration = .seconds(5)

    static let retryDelays: [Duration] = [.seconds(1), .seconds(3)]

    static func retrying<T>(
        delays: [Duration] = retryDelays,
        _ operation: () async throws(APIFailure) -> T
    ) async throws(APIFailure) -> T {
        var attempt = 0
        while true {
            do {
                return try await operation()
            } catch {
                guard attempt < delays.count, Self.mayPass(error), !Task.isCancelled else { throw error }
                try? await Task.sleep(for: delays[attempt])
                guard !Task.isCancelled else { throw error }
                attempt += 1
            }
        }
    }

    nonisolated static func mayPass(_ failure: APIFailure) -> Bool {
        switch failure {
        case .unexpected, .upstream: true
        case .offline, .unauthorised, .notFound, .paused: false
        }
    }
}

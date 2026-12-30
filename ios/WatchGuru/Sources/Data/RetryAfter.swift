import Foundation
import WatchGuruAPI

/// Waiting for a server that is only busy: a 429 that says how long (#520).
enum RetryAfter {

    /// The seconds a refusal asks to wait, or nil if it names none.
    static func seconds(of error: ErrorResponse) -> Int? {
        guard case .error(429, _, let response, _) = error,
              let header = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Retry-After"),
              let seconds = Int(header.trimmingCharacters(in: .whitespaces)), seconds > 0
        else { return nil }
        return seconds
    }

    /// Makes a request again by itself while the server is busy.
    ///
    /// For work the user has already waited for and would have to start over,
    /// with its progress on the screen meanwhile. Any other failure is thrown
    /// as it is, and so is a 429 after `tries`, or one that asks for more than
    /// `longest` seconds: nobody watches a bar that long.
    ///
    /// Runs where the caller does, so the request needs not be `Sendable`.
    ///
    /// - Parameter pause: how it waits, so a test need not. It throws when the
    ///   task is cancelled meanwhile, which ends the tries.
    static func whenNotBusy<T: Sendable>(
        tries: Int = 8,
        longest: Int = 60,
        isolation: isolated (any Actor)? = #isolation,
        pause: @Sendable (Int) async throws -> Void = { try await Task.sleep(for: .seconds($0)) },
        _ request: () async throws -> T
    ) async throws -> T {
        for _ in 1..<tries {
            do {
                return try await request()
            } catch let error as ErrorResponse {
                guard let seconds = seconds(of: error), seconds <= longest else { throw error }
                try await pause(seconds)
            }
        }
        return try await request()
    }
}

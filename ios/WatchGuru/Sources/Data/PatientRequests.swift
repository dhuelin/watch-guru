import Foundation
import WatchGuruAPI

/// The generated client's requests, given up on after half a minute without
/// a sign of the server (#439). The system waits a full one, which on a
/// connection that has stalled is a minute in front of a skeleton.
///
/// The same as on Android (`NetworkModule`). It counts silence, not the
/// whole request, so a long list on a slow line still arrives.
struct PatientRequests: RequestBuilderFactory {

    static let timeout: TimeInterval = 30

    func getNonDecodableBuilder<T>() -> RequestBuilder<T>.Type {
        PatientRequestBuilder<T>.self
    }

    func getBuilder<T: Decodable>() -> RequestBuilder<T>.Type {
        PatientDecodableRequestBuilder<T>.self
    }
}

private final class PatientRequestBuilder<T: Sendable>: URLSessionRequestBuilder<T>, @unchecked Sendable {
    override func createURLRequest(
        urlSession: URLSessionProtocol, method: HTTPMethod, encoding: ParameterEncoding, headers: [String: String]
    ) throws -> URLRequest {
        var request = try super.createURLRequest(
            urlSession: urlSession, method: method, encoding: encoding, headers: headers)
        request.timeoutInterval = PatientRequests.timeout
        return request
    }
}

private final class PatientDecodableRequestBuilder<T: Decodable & Sendable>:
    URLSessionDecodableRequestBuilder<T>, @unchecked Sendable {
    override func createURLRequest(
        urlSession: URLSessionProtocol, method: HTTPMethod, encoding: ParameterEncoding, headers: [String: String]
    ) throws -> URLRequest {
        var request = try super.createURLRequest(
            urlSession: urlSession, method: method, encoding: encoding, headers: headers)
        request.timeoutInterval = PatientRequests.timeout
        return request
    }
}

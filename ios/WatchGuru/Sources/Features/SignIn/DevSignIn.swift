#if DEBUG && targetEnvironment(simulator)
import Foundation

/// A test sign-in for Debug simulator builds only, because Sign in with Apple
/// cannot work in the simulator: Apple's server answers it with 401 and the
/// app gets `ASAuthorizationError` 1000 (#206).
///
/// It asks the mock issuer that `tools/dev-backend.sh` starts on
/// localhost:8081 for a token naming a test user and carrying this sign-in's
/// nonce, then exchanges it exactly as an Apple token would be. That backend
/// trusts the mock issuer and nothing else, and the live backend never trusts
/// it, so this cannot reach a real account. Neither Release nor a device build
/// contains any of it.
enum DevSignIn {

    static let issuer = URL(string: "http://localhost:8081/dev/token")!

    /// The app's bundle id: the audience the dev backend expects.
    static let clientID = "dev.huelin.watchguru"

    static func token(for user: String, nonce: SignInNonce) async throws -> String {
        let (data, response) = try await URLSession.shared.data(for: request(for: user, nonce: nonce))
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw DevSignInError.issuerRefused
        }
        struct TokenResponse: Decodable { let access_token: String }
        return try JSONDecoder().decode(TokenResponse.self, from: data).access_token
    }

    /// A client-credentials request; the mock's request mapping copies `sub`
    /// and `nonce` into the token (tools/dev-signin/mock-oidc.json).
    private static func request(for user: String, nonce: SignInNonce) -> URLRequest {
        var request = URLRequest(url: issuer)
        request.httpMethod = "POST" // not copy
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type") // not copy
        let form = [
            "grant_type": "client_credentials",
            "client_id": clientID,
            "client_secret": "dev",
            "scope": "openid",
            "sub": user,
            "nonce": nonce.hashed,
        ]
        request.httpBody = form
            .map { "\($0.key)=\($0.value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "")" }
            .joined(separator: "&")
            .data(using: .utf8)
        return request
    }
}

enum DevSignInError: LocalizedError {
    case issuerRefused

    var errorDescription: String? {
        "The mock sign-in server did not answer. Start it with tools/dev-backend.sh." // not copy
    }
}

extension SignInModel {

    /// Signs in as `user` through the mock issuer. Debug simulator builds only.
    func signInAsTestUser(_ user: String = "test-user") async {
        let nonce = beginSignIn()
        do {
            let token = try await DevSignIn.token(for: user, nonce: nonce)
            await completeDevSignIn(providerToken: token, nonce: nonce)
        } catch {
            failDevSignIn(error.localizedDescription)
        }
    }
}
#endif

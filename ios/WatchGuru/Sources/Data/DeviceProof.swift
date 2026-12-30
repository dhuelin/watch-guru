import CryptoKit
import Foundation
import Security

/// What ties a mailed sign-up or reset code to this app
/// (docs/AUTHENTICATION.md, "A code belongs to the app that asked for it").
///
/// The server is given only ``challenge`` with the request for a code, and
/// ``verifier`` with the code itself. It compares a code only for the app
/// whose verifier fits, so a code somebody else read is of no use to them,
/// and nobody else can use up its tries. The same idea as PKCE (RFC 7636,
/// S256).
struct DeviceProof: Sendable, Equatable {

    /// Goes to the server only together with a code.
    let verifier: String

    /// What the server is shown when a code is asked for: SHA-256 of
    /// ``verifier``, base64url without padding.
    var challenge: String {
        Self.base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
    }

    /// 32 random bytes, base64url without padding: 43 characters.
    static func make() -> DeviceProof {
        var bytes = [UInt8](repeating: 0, count: 32)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        precondition(status == errSecSuccess, "No system randomness for a device proof")
        return DeviceProof(verifier: base64URL(Data(bytes)))
    }

    private static func base64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// Its text form must not carry the verifier into a log or a crash report.
extension DeviceProof: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    var description: String { String(describing: DeviceProof.self) }
    var debugDescription: String { description }
    var customMirror: Mirror { Mirror(self, children: [:]) }
}

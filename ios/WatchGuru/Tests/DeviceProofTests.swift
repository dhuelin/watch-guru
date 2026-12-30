import Foundation
import Testing
@testable import WatchGuru

/// The proof that ties a mailed code to this app: what the server is shown,
/// and what it checks it against.
struct DeviceProofTests {

    @Test func theChallengeIsTheS256OfTheVerifierAsInRFC7636() {
        // Appendix B of the RFC; the backend's test checks the same pair.
        #expect(DeviceProof(verifier: "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk").challenge
            == "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
    }

    @Test func aNewProofHasTheShapeTheServerAsksFor() {
        let proof = DeviceProof.make()

        // The patterns of the backend's DeviceProof.
        #expect(proof.verifier.range(of: "^[A-Za-z0-9._~-]{43,128}$", options: .regularExpression) != nil)
        #expect(proof.challenge.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil)
    }

    @Test func itsTextFormKeepsTheVerifierToItself() {
        let proof = DeviceProof.make()
        var dumped = ""
        dump(proof, to: &dumped)
        for text in ["\(proof)", String(reflecting: proof), dumped] {
            #expect(!text.contains(proof.verifier))
        }
    }

    @Test func everyProofIsItsOwn() {
        let verifiers = Set((0..<50).map { _ in DeviceProof.make().verifier })

        #expect(verifiers.count == 50)
    }
}

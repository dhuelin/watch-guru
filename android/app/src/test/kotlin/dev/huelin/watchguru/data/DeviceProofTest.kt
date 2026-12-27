package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The proof that ties a mailed code to this app: what the server is shown, and what it checks it against. */
class DeviceProofTest {

    @Test
    fun `the challenge is the S256 of the verifier, as in RFC 7636`() {
        // Appendix B of the RFC; the backend's test checks the same pair.
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            DeviceProof("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk").challenge,
        )
    }

    @Test
    fun `a new proof has the shape the server asks for`() {
        val proof = DeviceProof.make()

        assertTrue(Regex("^[A-Za-z0-9._~-]{43,128}$").matches(proof.verifier))
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(proof.challenge))
    }

    @Test
    fun `every proof is its own`() {
        val proofs = List(50) { DeviceProof.make() }

        assertEquals(50, proofs.map { it.verifier }.toSet().size)
        assertNotEquals(proofs[0].challenge, proofs[1].challenge)
    }
}

package com.dhuelin.dev.watchguru.security.password;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The proof that ties a mailed code to the app that asked for it. */
class DeviceProofTest {

    @Test
    @DisplayName("the challenge is the S256 of the verifier, as in RFC 7636")
    void challenge() {
        // Appendix B of the RFC; both apps' tests check the same pair.
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        String challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

        assertThat(DeviceProof.challengeOf(verifier)).isEqualTo(challenge);
        assertThat(verifier).matches(DeviceProof.VERIFIER_PATTERN);
        assertThat(challenge).matches(DeviceProof.CHALLENGE_PATTERN);
    }
}

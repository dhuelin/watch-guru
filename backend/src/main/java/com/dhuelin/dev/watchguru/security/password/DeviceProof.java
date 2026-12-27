package com.dhuelin.dev.watchguru.security.password;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * How a mailed code is tied to the app that asked for it (#404), in the way
 * PKCE ties an authorization code to its client (RFC 7636, method S256).
 *
 * <p>The app makes up a random value, the verifier, and keeps it. With the
 * request for a code it sends the challenge: the SHA-256 of the verifier,
 * base64url without padding. With the code it sends the verifier itself. A
 * code is only compared for the app whose verifier fits its challenge, so
 * nobody else can try a code, or use up its tries.
 */
public final class DeviceProof {

    /** A SHA-256 in base64url without padding. */
    public static final String CHALLENGE_PATTERN = "^[A-Za-z0-9_-]{43}$";
    /** RFC 7636, 4.1: 43 to 128 unreserved characters. */
    public static final String VERIFIER_PATTERN = "^[A-Za-z0-9._~-]{43,128}$";

    private DeviceProof() {
    }

    /** The challenge that fits a verifier. */
    public static String challengeOf(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

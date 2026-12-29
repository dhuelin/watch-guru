package com.dhuelin.dev.watchguru.security.apple;

import com.dhuelin.dev.watchguru.config.AppleProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

/**
 * The client secret Apple asks for: not a stored value but a short JWT, signed
 * with the developer's key for one client id at a time.
 *
 * <p>Apple accepts one for up to six months. These last five minutes and are
 * made per call, so there is no secret to keep, to renew or to find expired.
 *
 * <p>Settings that do not add up leave this switched off with an ERROR in the
 * log, and do not stop the start-up: with one machine, a mistyped secret would
 * otherwise take the whole service down over something that nobody's sign-in
 * depends on.
 */
@Component
public class AppleClientSecret {

    private static final Logger log = LoggerFactory.getLogger(AppleClientSecret.class);

    /** The {@code aud} Apple documents, whatever address it is reached at. */
    private static final String AUDIENCE = "https://appleid.apple.com";
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    /** The length of a P-256 field element: Apple's keys are on that curve. */
    private static final int P256_BITS = 256;

    private final String teamId;
    private final String keyId;
    private final ECPrivateKey key;

    public AppleClientSecret(AppleProperties properties) {
        this.teamId = properties.teamId();
        this.keyId = properties.keyId();
        this.key = keyFrom(properties);
    }

    /** Whether this deployment can speak to Apple as the developer. */
    public boolean isConfigured() {
        return key != null;
    }

    /** A secret for {@code clientId}, which has to be the one the token belongs to. */
    public String forClient(String clientId) {
        if (key == null) {
            throw new IllegalStateException("No Sign in with Apple key is configured");
        }
        Instant now = Instant.now();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(keyId).build(),
                new JWTClaimsSet.Builder()
                        .issuer(teamId)
                        .subject(clientId)
                        .audience(AUDIENCE)
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plus(LIFETIME)))
                        .build());
        try {
            jwt.sign(new ECDSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign Apple's client secret", e);
        }
        return jwt.serialize();
    }

    private static ECPrivateKey keyFrom(AppleProperties properties) {
        boolean none = properties.teamId().isEmpty() && properties.keyId().isEmpty()
                && properties.privateKey().isEmpty();
        if (none) {
            log.info("No Sign in with Apple key: deleting an account does not end its authorisation at Apple");
            return null;
        }
        if (properties.teamId().isEmpty() || properties.keyId().isEmpty() || properties.privateKey().isEmpty()) {
            log.error("Sign in with Apple: watch-guru.apple needs team-id, key-id and private-key together. "
                    + "Until then deleting an account does not end its authorisation at Apple.");
            return null;
        }
        try {
            String base64 = properties.privateKey()
                    .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "")
                    .replace("\\n", "")
                    .replaceAll("\\s", "");
            ECPrivateKey key = (ECPrivateKey) KeyFactory.getInstance("EC")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
            if (key.getParams().getCurve().getField().getFieldSize() != P256_BITS) {
                throw new GeneralSecurityException("not a P-256 key");
            }
            return key;
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // The type only. Neither message is known never to quote its input.
            log.error("Sign in with Apple: watch-guru.apple.private-key is not the contents of a .p8 file ({}). "
                    + "Until then deleting an account does not end its authorisation at Apple.",
                    e.getClass().getSimpleName());
            return null;
        }
    }
}

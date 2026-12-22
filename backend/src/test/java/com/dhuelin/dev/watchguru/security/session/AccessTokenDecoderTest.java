package com.dhuelin.dev.watchguru.security.session;

import com.dhuelin.dev.watchguru.support.TestAuth;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the decoder for this service's own session tokens accepts. */
class AccessTokenDecoderTest {

    private final AccessTokenIssuer issuer = new AccessTokenIssuer(TestAuth.properties());
    private final JwtDecoder decoder = issuer.decoder();

    @Test
    void acceptsAnAccessTokenItIssued() {
        AppUser user = new AppUser("a@example.com", "A");
        ReflectionTestUtils.setField(user, "id", 42L);
        String token = issuer.issue(user, Instant.now()).token();

        assertThat(decoder.decode(token).getSubject()).isEqualTo("42");
    }

    @Test
    void rejectsASignedTokenThatIsNotAnAccessToken() throws Exception {
        assertThatThrownBy(() -> decoder.decode(sign("42", "refresh")))
                .isInstanceOf(JwtValidationException.class);
        assertThatThrownBy(() -> decoder.decode(sign("42", null)))
                .isInstanceOf(JwtValidationException.class);
    }

    @Test
    void rejectsASubjectThatIsNotAUserId() throws Exception {
        assertThatThrownBy(() -> decoder.decode(sign("abc", "access")))
                .isInstanceOf(JwtValidationException.class);
        assertThatThrownBy(() -> decoder.decode(sign("-1", "access")))
                .isInstanceOf(JwtValidationException.class);
    }

    private static String sign(String subject, String type) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(TestAuth.session().issuer())
                .audience(TestAuth.session().audience())
                .subject(subject)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)));
        if (type != null) {
            claims.claim(AccessTokenIssuer.CLAIM_TOKEN_TYPE, type);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
        jwt.sign(new MACSigner(TestAuth.SESSION_SECRET.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }
}

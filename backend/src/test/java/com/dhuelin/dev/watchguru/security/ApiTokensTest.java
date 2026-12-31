package com.dhuelin.dev.watchguru.security;

import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestAuth;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Which tokens open the API: this service's own, and no provider's. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({PostgresTestConfig.class, ApiTokensTest.ProviderWithAKnownKey.class})
class ApiTokensTest {

    private static final com.nimbusds.jose.jwk.RSAKey KEY = key();

    /** The provider's tokens verify for the exchange, with a key this test holds. */
    @TestConfiguration(proxyBeanMethods = false)
    static class ProviderWithAKnownKey {
        @Bean
        @Primary
        TrustedIssuers trustedIssuers(com.dhuelin.dev.watchguru.config.AuthProperties properties) throws Exception {
            RSAPublicKey publicKey = KEY.toRSAPublicKey();
            return new TrustedIssuers(properties) {
                private final JwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();

                @Override
                public Jwt verify(String token) {
                    return decoder.decode(token);
                }
            };
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private AccessTokenIssuer accessTokens;
    @Autowired private AppUserRepository users;
    @Autowired private TrustedIssuers trustedIssuers;

    @Test
    @DisplayName("a session token opens the API")
    void sessionToken() throws Exception {
        AppUser user = users.save(new AppUser("tokens-" + TestIds.next() + "@example.com", "Tokens"));

        mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + accessTokens.issue(user, Instant.now()).token()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("a provider's token does not, though it is genuine: it is for the exchange")
    void providerToken() throws Exception {
        SignedJWT token = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(TestAuth.ISSUER).audience(TestAuth.AUDIENCE).subject("sub-" + TestIds.next())
                        .claim("email", "genuine@example.com").claim("email_verified", true)
                        .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(600)))
                        .build());
        token.sign(new RSASSASigner(KEY));
        assertThat(trustedIssuers.verify(token.serialize()).getIssuer()).hasToString(TestAuth.ISSUER);

        mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token.serialize()))
                .andExpect(status().isUnauthorized());
    }

    private static com.nimbusds.jose.jwk.RSAKey key() {
        try {
            return new RSAKeyGenerator(2048).keyID("provider").generate();
        } catch (com.nimbusds.jose.JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}

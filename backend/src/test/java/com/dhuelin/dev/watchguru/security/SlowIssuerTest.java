package com.dhuelin.dev.watchguru.security;

import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.support.TestAuth;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Somebody waits at sign-in while a provider's keys are fetched. */
class SlowIssuerTest {

    @ParameterizedTest
    @ValueSource(strings = {"/.well-known/openid-configuration", "/keys"})
    @DisplayName("a provider that takes the request and never answers fails the sign-in within seconds")
    void silentProvider(String silent) throws Exception {
        HttpServer provider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        String issuer = "http://localhost:" + provider.getAddress().getPort();
        byte[] discovery = """
                {"issuer": "%s", "jwks_uri": "%s/keys", "subject_types_supported": ["public"]}"""
                .formatted(issuer, issuer).getBytes(StandardCharsets.UTF_8);
        provider.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals(silent)) {
                return;
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, discovery.length);
            exchange.getResponseBody().write(discovery);
            exchange.close();
        });
        try (var threads = Executors.newCachedThreadPool()) {
            provider.setExecutor(threads);
            provider.start();
            TrustedIssuers issuers = new TrustedIssuers(new AuthProperties(
                    List.of(new AuthProperties.Issuer("slow", issuer, false)), List.of("app"), false,
                    TestAuth.session()));
            String token = tokenFrom(issuer);

            Throwable refused = assertTimeoutPreemptively(Duration.ofSeconds(12),
                    () -> catchThrowable(() -> issuers.verify(token)));

            assertThat(refused).isNotNull();
        } finally {
            provider.stop(0);
        }
    }

    private static String tokenFrom(String issuer) throws Exception {
        SignedJWT token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder().issuer(issuer).subject("somebody").audience("app").build());
        token.sign(new MACSigner(new byte[32]));
        return token.serialize();
    }
}

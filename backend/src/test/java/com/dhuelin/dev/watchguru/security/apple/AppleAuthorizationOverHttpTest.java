package com.dhuelin.dev.watchguru.security.apple;

import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.config.AppleProperties;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Signing in with Apple and leaving again (#419), through the HTTP API: what
 * is kept in between, and that neither end waits for Apple to agree.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "watch-guru.rate-limit.enabled=false",
        "watch-guru.credentials.secret=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE="})
@Testcontainers
@Import({PostgresTestConfig.class, AppleAuthorizationOverHttpTest.Config.class})
class AppleAuthorizationOverHttpTest {

    private static final String IOS = "dev.huelin.watchguru";
    private static final String WEB = "dev.huelin.watchguru.signin";
    private static final String GOOGLE = "https://accounts.google.com";

    /** Stands in for a provider's signature: a token here is a key into this map. */
    private static final Map<String, Jwt> TOKENS = new ConcurrentHashMap<>();

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {

        @Bean
        @Primary
        TrustedIssuers trustedIssuers(AuthProperties properties) {
            return new TrustedIssuers(properties) {
                @Override
                public Jwt verify(String token) {
                    Jwt jwt = TOKENS.get(token);
                    if (jwt == null) {
                        throw new UntrustedIssuerException("Rejected");
                    }
                    return jwt;
                }
            };
        }

        @Bean
        @Primary
        FakeApple fakeApple(RestClient appleRestClient, AppleProperties properties, AppleClientSecret secret) {
            return new FakeApple(appleRestClient, properties, secret);
        }
    }

    static class FakeApple extends AppleTokenClient {
        final List<String> exchanged = new CopyOnWriteArrayList<>();
        final List<String> revoked = new CopyOnWriteArrayList<>();
        /** Whose code it is, by code; Apple knows this and the caller cannot choose it. */
        final Map<String, String> subjects = new ConcurrentHashMap<>();
        /** Database connections in use while Apple is answering. */
        final List<Integer> connections = new CopyOnWriteArrayList<>();
        volatile IntSupplier busy;
        /** A client Apple refuses to end the sign-in of. */
        volatile String refusing;
        volatile boolean configured;
        volatile boolean down;
        /** What happens elsewhere while Apple is answering. */
        volatile Runnable meanwhile;

        FakeApple(RestClient client, AppleProperties properties, AppleClientSecret secret) {
            super(client, properties, secret);
        }

        @Override
        public boolean isConfigured() {
            return configured;
        }

        @Override
        public Tokens exchange(String code, String clientId) {
            if (down) {
                throw new ResourceAccessException("I/O error", new IOException("timed out"));
            }
            exchanged.add(clientId + " " + code);
            connections.add(busy.getAsInt());
            meanwhile.run();
            return new Tokens("refresh-of-" + code,
                    token(AppleAuthorizationService.ISSUER, subjects.get(code), clientId, null));
        }

        @Override
        public void revoke(String refreshToken, String clientId) {
            if (down) {
                throw new ResourceAccessException("I/O error", new IOException("timed out"));
            }
            connections.add(busy.getAsInt());
            if (clientId.equals(refusing)) {
                throw new ResourceAccessException("I/O error", new IOException("timed out"));
            }
            revoked.add(clientId + " " + refreshToken);
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private FakeApple apple;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private HikariDataSource pool;
    @Autowired private AppleAuthorizationStore store;

    private String subject;

    @BeforeEach
    void setUp() {
        apple.exchanged.clear();
        apple.revoked.clear();
        apple.subjects.clear();
        apple.connections.clear();
        apple.busy = () -> pool.getHikariPoolMXBean().getActiveConnections();
        apple.refusing = null;
        apple.configured = true;
        apple.down = false;
        apple.meanwhile = () -> { };
        subject = "apple-" + UUID.randomUUID();
    }

    private static String token(String issuer, String subject, String clientId, String nonce) {
        String token = UUID.randomUUID().toString();
        Jwt.Builder jwt = Jwt.withTokenValue(token).header("alg", "none")
                .issuer(issuer).subject(subject).audience(List.of(clientId))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600));
        if (nonce != null) {
            jwt.claim("nonce", sha256(nonce));
        }
        TOKENS.put(token, jwt.build());
        return token;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Signs in and returns the access token. */
    private String signIn(String issuer, String clientId, String code) throws Exception {
        String nonce = UUID.randomUUID().toString();
        String body = "{\"providerToken\":\"" + token(issuer, subject, clientId, nonce) + "\",\"nonce\":\"" + nonce + "\""
                + (code == null ? "" : ",\"authorizationCode\":\"" + code + "\"") + "}";
        String answer = mvc.perform(post("/api/v1/auth/session")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(answer, "$.accessToken");
    }

    private String signInWithApple(String clientId, String code) throws Exception {
        apple.subjects.putIfAbsent(code, subject);
        return signIn(AppleAuthorizationService.ISSUER, clientId, code);
    }

    private void deleteAccount(String accessToken) throws Exception {
        mvc.perform(delete("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isUnauthorized());
    }

    private List<String> keptRefs() {
        return jdbc.queryForList("SELECT a.credential_ref FROM apple_authorization a "
                + "JOIN app_user u ON u.id = a.user_id WHERE u.auth_subject LIKE ?", String.class, "%|" + subject);
    }

    private int sealed(List<String> refs) {
        return refs.stream().mapToInt(ref -> jdbc.queryForObject(
                "SELECT count(*) FROM streaming_credential WHERE credential_ref = ?", Integer.class, ref)).sum();
    }

    @Test
    @DisplayName("deleting the account ends the sign-in at Apple and leaves no token behind")
    void endsTheSignInOnDeletion() throws Exception {
        String session = signInWithApple(IOS, "code1");
        List<String> refs = keptRefs();
        assertThat(refs).hasSize(1);
        assertThat(sealed(refs)).isEqualTo(1);

        deleteAccount(session);

        assertThat(apple.revoked).containsExactly(IOS + " refresh-of-code1");
        assertThat(sealed(refs)).isZero();
    }

    @Test
    @DisplayName("an iPhone and an Android phone are two sign-ins at Apple, and both end")
    void endsBothClients() throws Exception {
        signInWithApple(IOS, "code1");
        String session = signInWithApple(WEB, "code2");

        deleteAccount(session);

        assertThat(apple.revoked).containsExactlyInAnyOrder(
                IOS + " refresh-of-code1", WEB + " refresh-of-code2");
        // Four calls, and none of them kept a connection from anybody else.
        assertThat(apple.connections).containsExactly(0, 0, 0, 0);
    }

    @Test
    @DisplayName("Apple refusing one client does not keep the other's sign-in alive")
    void goesOnAfterARefusal() throws Exception {
        for (String refused : List.of(IOS, WEB)) {
            apple.revoked.clear();
            apple.refusing = refused;
            subject = "apple-" + UUID.randomUUID();
            apple.subjects.clear();
            signInWithApple(IOS, "code1");
            deleteAccount(signInWithApple(WEB, "code2"));

            assertThat(apple.revoked).hasSize(1).noneMatch(call -> call.startsWith(refused + " "));
        }
    }

    @Test
    @DisplayName("a sign-in that arrives during the deletion waits for it, keeps nothing and hears that the account is gone")
    void aSignInDuringTheDeletion() throws Exception {
        signInWithApple(IOS, "code1");
        long userId = jdbc.queryForObject(
                "SELECT id FROM app_user WHERE auth_subject LIKE ?", Long.class, "%|" + subject);
        int before = jdbc.queryForObject("SELECT count(*) FROM streaming_credential", Integer.class);
        List<CompletableFuture<Boolean>> late = new CopyOnWriteArrayList<>();

        List<AppleAuthorizationStore.Authorization> held = store.takeAndDelete(userId, () -> {
            late.add(CompletableFuture.supplyAsync(() -> store.save(userId, WEB, "a-late-token")));
            assertThatThrownBy(() -> late.getFirst().get(300, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            jdbc.update("DELETE FROM app_user WHERE id = ?", userId);
        });

        assertThat(held).extracting(AppleAuthorizationStore.Authorization::refreshToken)
                .containsExactly("refresh-of-code1");
        assertThat(late.getFirst().get(5, TimeUnit.SECONDS)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM streaming_credential", Integer.class))
                .isEqualTo(before - 1);
    }

    @Test
    @DisplayName("a deletion that fails keeps the token, so that the next one can still end the sign-in")
    void aFailedDeletionKeepsTheToken() throws Exception {
        String session = signInWithApple(IOS, "code1");
        List<String> refs = keptRefs();
        long userId = jdbc.queryForObject(
                "SELECT id FROM app_user WHERE auth_subject LIKE ?", Long.class, "%|" + subject);

        assertThatThrownBy(() -> store.takeAndDelete(userId, () -> {
            throw new IllegalStateException("the database said no");
        })).hasMessage("the database said no");

        assertThat(keptRefs()).isEqualTo(refs);
        assertThat(sealed(refs)).isEqualTo(1);
        deleteAccount(session);
        assertThat(apple.revoked).containsExactly(IOS + " refresh-of-code1");
    }

    @Test
    @DisplayName("a code of absurd length is left out, and the sign-in goes on without it")
    void dropsAnOverlongCode() throws Exception {
        signInWithApple(IOS, "c".repeat(4097));

        assertThat(apple.exchanged).isEmpty();
    }

    @Test
    @DisplayName("signing in again keeps the newest token in the same place and revokes nothing")
    void keepsTheNewestToken() throws Exception {
        signInWithApple(IOS, "code1");
        List<String> first = keptRefs();
        String session = signInWithApple(IOS, "code2");

        assertThat(keptRefs()).isEqualTo(first);
        assertThat(apple.revoked).isEmpty();
        deleteAccount(session);
        assertThat(apple.revoked).containsExactly(IOS + " refresh-of-code2");
    }

    @Test
    @DisplayName("Apple being unreachable costs neither the sign-in nor the deletion")
    void worksWithoutApple() throws Exception {
        apple.down = true;
        signInWithApple(IOS, "code1");
        assertThat(keptRefs()).isEmpty();

        apple.down = false;
        String session = signInWithApple(IOS, "code2");
        List<String> refs = keptRefs();
        assertThat(refs).hasSize(1);

        apple.down = true;
        deleteAccount(session);
        assertThat(sealed(refs)).isZero();
    }

    @Test
    @DisplayName("a code of somebody else's Apple account is not kept with this one")
    void refusesAForeignCode() throws Exception {
        apple.subjects.put("code1", "somebody-else");

        String session = signInWithApple(IOS, "code1");

        assertThat(apple.exchanged).hasSize(1);
        assertThat(keptRefs()).isEmpty();
        deleteAccount(session);
        assertThat(apple.revoked).isEmpty();
    }

    @Test
    @DisplayName("an account deleted while Apple is still answering has its sign-in ended at once")
    void endsATokenThatCameTooLate() throws Exception {
        String elsewhere = signIn(AppleAuthorizationService.ISSUER, IOS, null);
        // On a thread of its own, as a second request is.
        apple.meanwhile = () -> CompletableFuture.runAsync(() -> {
            try {
                deleteAccount(elsewhere);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).join();

        signInWithApple(IOS, "code1");

        assertThat(apple.revoked).containsExactly(IOS + " refresh-of-code1");
        assertThat(keptRefs()).isEmpty();
    }

    @Test
    @DisplayName("nothing is asked of Apple for Google, without a code, or without a key")
    void asksOnlyWhenItCan() throws Exception {
        signIn(GOOGLE, "some-google-client", "code1");
        signIn(AppleAuthorizationService.ISSUER, IOS, null);
        apple.configured = false;
        deleteAccount(signInWithApple(IOS, "code2"));

        assertThat(apple.exchanged).isEmpty();
        assertThat(apple.revoked).isEmpty();
    }
}

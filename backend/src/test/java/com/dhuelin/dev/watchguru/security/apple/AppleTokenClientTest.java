package com.dhuelin.dev.watchguru.security.apple;

import com.dhuelin.dev.watchguru.config.AppleProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * What goes to Apple, field by field: its documentation is the only description
 * of these calls, and a wrong field shows up as one word in a production log.
 */
class AppleTokenClientTest {

    private static final String APPLE = "https://appleid.apple.test";
    private static final String IOS = "dev.huelin.watchguru";
    private static final String WEB = "dev.huelin.watchguru.signin";
    private static final String RETURN_URL = "https://api.watch-guru.test/apple/callback";
    private static final String TOKENS = """
            {"access_token":"a","token_type":"Bearer","expires_in":3600,"refresh_token":"r","id_token":"i"}""";

    private static KeyPair keys;

    private MockRestServiceServer server;
    private final Map<String, String> sent = new HashMap<>();

    @BeforeAll
    static void makeKey() throws Exception {
        keys = keyOn("secp256r1");
    }

    private static KeyPair keyOn(String curve) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec(curve));
        return generator.generateKeyPair();
    }

    /** As Apple hands it out: PEM, 64 characters to a line. */
    private static String p8(KeyPair pair) {
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    private static AppleProperties properties(String team, String keyId, String key) {
        return new AppleProperties(team, keyId, key, WEB, RETURN_URL, APPLE,
                Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    private AppleTokenClient client() {
        AppleProperties properties = properties("TEAM123456", "KEY1234567", p8(keys));
        RestClient.Builder builder = RestClient.builder().baseUrl(APPLE);
        server = MockRestServiceServer.bindTo(builder).build();
        return new AppleTokenClient(builder.build(), properties, new AppleClientSecret(properties));
    }

    private void readForm(MockClientHttpRequest request) {
        assertThat(request.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .isTrue();
        UriComponentsBuilder.newInstance().query(request.getBodyAsString()).build().getQueryParams()
                .forEach((name, values) -> sent.put(name,
                        URLDecoder.decode(values.getFirst(), StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("an iOS code is exchanged for its bundle id and without a return URL")
    void exchangesAnIosCode() throws Exception {
        AppleTokenClient client = client();
        server.expect(requestTo(APPLE + "/auth/token")).andExpect(method(HttpMethod.POST))
                .andExpect(request -> readForm((MockClientHttpRequest) request))
                .andRespond(withSuccess(TOKENS, MediaType.APPLICATION_JSON));

        AppleTokenClient.Tokens tokens = client.exchange("the.code", IOS);

        assertThat(tokens.refreshToken()).isEqualTo("r");
        assertThat(tokens.idToken()).isEqualTo("i");
        assertThat(tokens.toString()).doesNotContain("r,").doesNotContain("idToken");
        assertThat(sent).containsEntry("client_id", IOS)
                .containsEntry("grant_type", "authorization_code")
                .containsEntry("code", "the.code")
                .doesNotContainKey("redirect_uri");

        SignedJWT secret = SignedJWT.parse(sent.get("client_secret"));
        assertThat(secret.verify(new ECDSAVerifier((ECPublicKey) keys.getPublic()))).isTrue();
        assertThat(secret.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.ES256);
        assertThat(secret.getHeader().getKeyID()).isEqualTo("KEY1234567");
        assertThat(secret.getJWTClaimsSet().getIssuer()).isEqualTo("TEAM123456");
        assertThat(secret.getJWTClaimsSet().getSubject()).isEqualTo(IOS);
        assertThat(secret.getJWTClaimsSet().getAudience()).containsExactly("https://appleid.apple.com");
        assertThat(secret.getJWTClaimsSet().getExpirationTime().toInstant())
                .isBetween(Instant.now(), Instant.now().plus(Duration.ofMinutes(6)));
    }

    @Test
    @DisplayName("a code from the Android app names the return URL its request had")
    void exchangesAWebCode() throws Exception {
        AppleTokenClient client = client();
        server.expect(requestTo(APPLE + "/auth/token"))
                .andExpect(request -> readForm((MockClientHttpRequest) request))
                .andRespond(withSuccess(TOKENS, MediaType.APPLICATION_JSON));

        client.exchange("the.code", WEB);

        assertThat(sent).containsEntry("client_id", WEB).containsEntry("redirect_uri", RETURN_URL);
        assertThat(SignedJWT.parse(sent.get("client_secret")).getJWTClaimsSet().getSubject()).isEqualTo(WEB);
    }

    @Test
    @DisplayName("a refresh token is revoked as one, by the client it belongs to")
    void revokes() {
        AppleTokenClient client = client();
        server.expect(requestTo(APPLE + "/auth/revoke")).andExpect(method(HttpMethod.POST))
                .andExpect(request -> readForm((MockClientHttpRequest) request))
                .andRespond(withStatus(HttpStatus.OK));

        client.revoke("the-refresh-token", IOS);

        assertThat(sent).containsEntry("client_id", IOS)
                .containsEntry("token", "the-refresh-token")
                .containsEntry("token_type_hint", "refresh_token")
                .containsKey("client_secret");
        server.verify();
    }

    @Test
    @DisplayName("a redirect is not taken for a revocation")
    void aRedirectIsNoSuccess() {
        AppleTokenClient client = client();
        server.expect(requestTo(APPLE + "/auth/revoke"))
                .andRespond(withStatus(HttpStatus.FOUND).location(java.net.URI.create(APPLE + "/elsewhere")));

        assertThatThrownBy(() -> client.revoke("the-refresh-token", IOS))
                .isInstanceOf(RestClientException.class)
                .hasMessageContaining("302")
                .hasMessageNotContaining("the-refresh-token");
    }

    @Test
    @DisplayName("a refusal carries Apple's reason and nothing that was sent")
    void aRefusalSaysWhy() {
        AppleTokenClient client = client();
        server.expect(requestTo(APPLE + "/auth/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid_grant\"}"));

        assertThatThrownBy(() -> client.exchange("the.code", IOS))
                .isInstanceOf(RestClientException.class)
                .hasMessageContaining("invalid_grant")
                .hasMessageNotContaining("the.code");
    }

    @Test
    @DisplayName("the key is read with its line breaks, with \\n written out, and without its frame")
    void readsTheKeyAsPeopleStoreIt() {
        String pem = p8(keys);
        String bare = Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded());

        for (String stored : new String[] {pem, pem.replace("\n", "\\n"), pem.replace("\n", "\r\n"), bare}) {
            assertThat(new AppleClientSecret(properties("T", "K", stored)).isConfigured()).isTrue();
        }
    }

    @Test
    @DisplayName("missing or unusable settings switch it off instead of stopping the server")
    void badSettingsSwitchItOff() throws Exception {
        assertThat(new AppleClientSecret(properties("", "", "")).isConfigured()).isFalse();
        assertThat(new AppleClientSecret(properties("T", "", p8(keys))).isConfigured()).isFalse();
        assertThat(new AppleClientSecret(properties("T", "K", "")).isConfigured()).isFalse();
        assertThat(new AppleClientSecret(properties("T", "K", "not a key")).isConfigured()).isFalse();
        assertThat(new AppleClientSecret(properties("T", "K", p8(keyOn("secp384r1")))).isConfigured()).isFalse();
        assertThat(properties("T", "K", "the-key").toString()).doesNotContain("the-key");
    }
}

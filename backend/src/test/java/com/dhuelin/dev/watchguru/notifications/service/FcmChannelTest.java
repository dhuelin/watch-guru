package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.config.NotificationProperties;
import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** What goes to Google, and what is made of each answer. */
class FcmChannelTest {

    private static final String FCM = "https://fcm.test";
    private static final String TOKENS = "https://oauth.test";
    private static final String SEND = FCM + "/v1/projects/watch-guru-test/messages:send";
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final PushMessage MESSAGE = new PushMessage("Severance", "S2 F5 · Das Pferd",
            "watchguru://titles/7/episodes/100", null, "title-7", "episode-100");

    private static KeyPair keys;

    private final PushTestSupport.MovableClock clock = new PushTestSupport.MovableClock(NOW);
    private final DeviceToken device =
            new DeviceToken(new AppUser("a@example.com", "A"), "installation-1", DevicePlatform.ANDROID);
    private MockRestServiceServer server;

    @BeforeAll
    static void makeKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
    }

    private FcmChannel channel(String account) {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        return new FcmChannel(PushTestSupport.properties(null, new NotificationProperties.Fcm(account, FCM, TOKENS)),
                builder.build(), JsonMapper.builder().build(), clock);
    }

    private FcmChannel channel() {
        return channel(JsonMapper.builder().build().writeValueAsString(Map.of(
                "type", "service_account",
                "project_id", "watch-guru-test",
                "private_key_id", "key-1",
                "private_key", PushTestSupport.pem(keys.getPrivate()),
                "client_email", "push@watch-guru-test.example")));
    }

    private void grants(String token) {
        server.expect(requestTo(TOKENS + "/token")).andRespond(withSuccess(
                "{\"access_token\":\"" + token + "\",\"expires_in\":3600,\"token_type\":\"Bearer\"}",
                MediaType.APPLICATION_JSON));
    }

    private PushSender.Result answered(HttpStatus status, String body) {
        FcmChannel channel = channel();
        grants("one");
        server.expect(requestTo(SEND))
                .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
        PushSender.Result result = channel.send(device, MESSAGE);
        server.verify();
        return result;
    }

    @Test
    @DisplayName("a message goes to the installation, as data the app makes a notification of")
    void sendsData() throws Exception {
        FcmChannel channel = channel();
        List<String> forms = new ArrayList<>();
        server.expect(requestTo(TOKENS + "/token"))
                .andExpect(request -> forms.add(((MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withSuccess("{\"access_token\":\"one\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(SEND))
                .andExpect(header("Authorization", "Bearer one"))
                .andExpect(content().json("""
                        {"message":{"fid":"installation-1",
                          "data":{"title":"Severance","body":"S2 F5 · Das Pferd",
                                  "deepLink":"watchguru://titles/7/episodes/100",
                                  "series":"title-7","about":"episode-100"},
                          "android":{"priority":"HIGH","ttl":"86400s"}}}"""))
                .andRespond(withSuccess("{\"name\":\"projects/watch-guru-test/messages/1\"}", MediaType.APPLICATION_JSON));

        assertThat(channel.isConfigured()).isTrue();
        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.DELIVERED);
        server.verify();

        Map<String, String> form = UriComponentsBuilder.newInstance().query(forms.getFirst()).build()
                .getQueryParams().toSingleValueMap();
        assertThat(URLDecoder.decode(form.get("grant_type"), StandardCharsets.UTF_8))
                .isEqualTo("urn:ietf:params:oauth:grant-type:jwt-bearer");
        SignedJWT assertion = SignedJWT.parse(form.get("assertion"));
        assertThat(assertion.verify(new RSASSAVerifier((RSAPublicKey) keys.getPublic()))).isTrue();
        assertThat(assertion.getJWTClaimsSet().getIssuer()).isEqualTo("push@watch-guru-test.example");
        assertThat(assertion.getJWTClaimsSet().getStringClaim("scope"))
                .isEqualTo("https://www.googleapis.com/auth/firebase.messaging");
        assertThat(assertion.getJWTClaimsSet().getAudience()).containsExactly("https://oauth2.googleapis.com/token");
    }

    @Test
    @DisplayName("an access token serves until shortly before it runs out")
    void reusesItsToken() {
        FcmChannel channel = channel();
        grants("one");
        server.expect(requestTo(SEND)).andExpect(header("Authorization", "Bearer one")).andRespond(withSuccess());
        server.expect(requestTo(SEND)).andExpect(header("Authorization", "Bearer one")).andRespond(withSuccess());
        grants("two");
        server.expect(requestTo(SEND)).andExpect(header("Authorization", "Bearer two")).andRespond(withSuccess());

        channel.send(device, MESSAGE);
        clock.move(Duration.ofMinutes(54));
        channel.send(device, MESSAGE);
        clock.move(Duration.ofMinutes(2));
        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.DELIVERED);
        server.verify();
    }

    @Test
    @DisplayName("an access token taken back early is replaced, and the message sent once more")
    void renewsARefusedToken() {
        FcmChannel channel = channel();
        grants("one");
        server.expect(requestTo(SEND)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        grants("two");
        server.expect(requestTo(SEND)).andExpect(header("Authorization", "Bearer two")).andRespond(withSuccess());

        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.DELIVERED);
        server.verify();
    }

    @Test
    @DisplayName("a device is forgotten when it is gone, not when something else is wrong")
    void knowsWhatIsTheDevice() {
        assertThat(answered(HttpStatus.NOT_FOUND, """
                {"error":{"code":404,"status":"NOT_FOUND","details":[
                  {"@type":"type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode":"UNREGISTERED"}]}}"""))
                .isEqualTo(PushSender.Result.TOKEN_INVALID);
        // The project in our settings is not there: true of every device.
        assertThat(answered(HttpStatus.NOT_FOUND, "{\"error\":{\"code\":404,\"status\":\"NOT_FOUND\"}}"))
                .isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
        assertThat(answered(HttpStatus.BAD_REQUEST, "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\"}}"))
                .isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
        assertThat(answered(HttpStatus.SERVICE_UNAVAILABLE, "not json"))
                .isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
    }

    @Test
    @DisplayName("Google refusing the account is a failure that passes")
    void noAccessToken() {
        FcmChannel channel = channel();
        server.expect(requestTo(TOKENS + "/token")).andRespond(withStatus(HttpStatus.BAD_REQUEST));
        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
    }

    @Test
    @DisplayName("settings that do not add up switch it off, without stopping the start-up")
    void misconfigured() {
        assertThat(channel("").isConfigured()).isFalse();
        assertThat(channel("{\"project_id\":\"x\"}").isConfigured()).isFalse();
        assertThat(channel("not json").isConfigured()).isFalse();
    }
}

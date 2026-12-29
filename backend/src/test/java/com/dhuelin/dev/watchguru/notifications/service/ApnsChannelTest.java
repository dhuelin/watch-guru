package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.config.NotificationProperties;
import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** What goes to Apple, and what is made of each answer. */
class ApnsChannelTest {

    private static final String APPLE = "https://push.apple.test";
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final PushMessage MESSAGE = new PushMessage("Severance", "S2 E5 · Trojan's Horse",
            "watchguru://titles/7/episodes/100", "https://image.test/still.jpg", "title-7", "episode-100");

    private final PushTestSupport.MovableClock clock = new PushTestSupport.MovableClock(NOW);
    private final DeviceToken device =
            new DeviceToken(new AppUser("a@example.com", "A"), "abc123", DevicePlatform.IOS);
    private KeyPair keys;
    private MockRestServiceServer server;

    @BeforeEach
    void makeKey() throws Exception {
        keys = PushTestSupport.ecKeys();
        device.setLastSeenAt(NOW.minus(Duration.ofDays(2)));
    }

    private ApnsChannel channel(String team, String keyId, String key) {
        RestClient.Builder builder = RestClient.builder().baseUrl(APPLE);
        server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(false).build();
        return new ApnsChannel(PushTestSupport.properties(
                new NotificationProperties.Apns(team, keyId, key, "dev.huelin.watchguru", APPLE), null),
                builder.build(), clock);
    }

    private ApnsChannel channel() {
        return channel("TEAM123456", "KEY1234567", PushTestSupport.pem(keys.getPrivate()));
    }

    private PushSender.Result answered(HttpStatus status, String body) {
        ApnsChannel channel = channel();
        server.expect(requestTo(APPLE + "/3/device/abc123"))
                .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
        PushSender.Result result = channel.send(device, MESSAGE);
        server.verify();
        return result;
    }

    @Test
    @DisplayName("a message goes out as Apple documents it")
    void sendsAnAlert() throws Exception {
        ApnsChannel channel = channel();
        List<String> tokens = new ArrayList<>();
        server.expect(requestTo(APPLE + "/3/device/abc123")).andExpect(method(HttpMethod.POST))
                .andExpect(header("apns-topic", "dev.huelin.watchguru"))
                .andExpect(header("apns-push-type", "alert"))
                .andExpect(header("apns-priority", "10"))
                .andExpect(header("apns-expiration", String.valueOf(NOW.plus(Duration.ofDays(1)).getEpochSecond())))
                .andExpect(header("apns-collapse-id", "episode-100"))
                .andExpect(request -> tokens.add(request.getHeaders().getFirst("Authorization")))
                .andExpect(content().json("""
                        {"aps":{"alert":{"title":"Severance","body":"S2 E5 · Trojan's Horse"},
                                "sound":"default","thread-id":"title-7"},
                         "deepLink":"watchguru://titles/7/episodes/100",
                         "imageUrl":"https://image.test/still.jpg"}"""))
                .andRespond(withSuccess());

        assertThat(channel.isConfigured()).isTrue();
        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.DELIVERED);
        server.verify();

        assertThat(tokens.getFirst()).startsWith("Bearer ");
        SignedJWT jwt = SignedJWT.parse(tokens.getFirst().substring("Bearer ".length()));
        assertThat(jwt.verify(new ECDSAVerifier((ECPublicKey) keys.getPublic()))).isTrue();
        assertThat(jwt.getHeader().getKeyID()).isEqualTo("KEY1234567");
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("TEAM123456");
        assertThat(jwt.getJWTClaimsSet().getIssueTime().toInstant()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("one signed token serves for forty minutes, and not for an hour")
    void reusesItsToken() {
        ApnsChannel channel = channel();
        List<String> tokens = new ArrayList<>();
        server.expect(times(3), requestTo(APPLE + "/3/device/abc123"))
                .andExpect(request -> tokens.add(request.getHeaders().getFirst("Authorization")))
                .andRespond(withSuccess());

        channel.send(device, MESSAGE);
        clock.move(Duration.ofMinutes(39));
        channel.send(device, MESSAGE);
        clock.move(Duration.ofMinutes(2));
        channel.send(device, MESSAGE);

        assertThat(tokens.get(1)).isEqualTo(tokens.get(0));
        assertThat(tokens.get(2)).isNotEqualTo(tokens.get(0));
    }

    @Test
    @DisplayName("a token Apple calls too old is renewed, and the message sent once more")
    void renewsAnExpiredToken() {
        ApnsChannel channel = channel();
        String expired = "{\"reason\":\"ExpiredProviderToken\"}";
        server.expect(requestTo(APPLE + "/3/device/abc123"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(expired));
        server.expect(requestTo(APPLE + "/3/device/abc123"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(expired));
        server.expect(requestTo(APPLE + "/3/device/abc123")).andRespond(withSuccess());

        // Signed a moment ago: Apple allows no new one yet.
        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
        clock.move(Duration.ofMinutes(21));
        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.DELIVERED);
        server.verify();
    }

    @Test
    @DisplayName("a device is forgotten when it is gone, not when something else is wrong")
    void knowsWhatIsTheDevice() {
        long before = NOW.minus(Duration.ofDays(3)).toEpochMilli();
        long after = NOW.minus(Duration.ofDays(1)).toEpochMilli();
        assertThat(answered(HttpStatus.GONE, "{\"reason\":\"Unregistered\",\"timestamp\":" + after + "}"))
                .isEqualTo(PushSender.Result.TOKEN_INVALID);
        // The app has registered again since.
        assertThat(answered(HttpStatus.GONE, "{\"reason\":\"Unregistered\",\"timestamp\":" + before + "}"))
                .isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
        assertThat(answered(HttpStatus.BAD_REQUEST, "{\"reason\":\"BadDeviceToken\"}"))
                .isEqualTo(PushSender.Result.TOKEN_INVALID);
        // A wrong bundle id in our settings says this about every device.
        assertThat(answered(HttpStatus.BAD_REQUEST, "{\"reason\":\"DeviceTokenNotForTopic\"}"))
                .isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
        assertThat(answered(HttpStatus.FORBIDDEN, "{\"reason\":\"InvalidProviderToken\"}"))
                .isEqualTo(PushSender.Result.TEMPORARY_FAILURE);
        assertThat(answered(HttpStatus.SERVICE_UNAVAILABLE, "not json"))
                .isEqualTo(PushSender.Result.UNAVAILABLE);
    }

    @Test
    @DisplayName("no connection is a failure that passes")
    void unreachable() {
        ApnsChannel channel = channel();
        server.expect(requestTo(APPLE + "/3/device/abc123")).andRespond(request -> {
            throw new IOException("connection reset");
        });
        assertThat(channel.send(device, MESSAGE)).isEqualTo(PushSender.Result.UNAVAILABLE);
    }

    @Test
    @DisplayName("settings that do not add up switch it off, without stopping the start-up")
    void misconfigured() {
        assertThat(channel("", "", "").isConfigured()).isFalse();
        assertThat(channel("TEAM123456", "", PushTestSupport.pem(keys.getPrivate())).isConfigured()).isFalse();
        assertThat(channel("TEAM123456", "KEY1234567", "not a key").isConfigured()).isFalse();
    }
}

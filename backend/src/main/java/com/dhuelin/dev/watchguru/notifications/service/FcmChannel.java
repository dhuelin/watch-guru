package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.config.NotificationProperties;
import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Firebase Cloud Messaging, its HTTP v1 API.
 *
 * <p>What a device registers is its Firebase installation id, not the
 * registration token that Google has retired in its favour. The message
 * carries data alone: the app writes the notification itself, on a channel of
 * its own, with the episode behind the tap.
 *
 * <p>Neither the id nor any token is ever logged.
 */
@Component
class FcmChannel implements PushChannel {

    private static final Logger log = LoggerFactory.getLogger(FcmChannel.class);

    private static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
    /** The {@code aud} Google documents, whatever address it is reached at. */
    private static final String AUDIENCE = "https://oauth2.googleapis.com/token";
    private static final Duration ASSERTION_LIFETIME = Duration.ofMinutes(10);
    /** An access token is replaced this long before it runs out. */
    private static final Duration MARGIN = Duration.ofMinutes(5);

    private final NotificationProperties properties;
    private final RestClient client;
    private final Clock clock;
    private final Account account;

    private String accessToken;
    private Instant expiresAt = Instant.EPOCH;

    FcmChannel(NotificationProperties properties, RestClient fcmRestClient, JsonMapper json, Clock clock) {
        this.properties = properties;
        this.client = fcmRestClient;
        this.clock = clock;
        this.account = accountFrom(properties.fcm().serviceAccount(), json);
    }

    @Override
    public DevicePlatform platform() {
        return DevicePlatform.ANDROID;
    }

    @Override
    public boolean isConfigured() {
        return account != null;
    }

    @Override
    public PushSender.Result send(DeviceToken device, PushMessage message) {
        try {
            Answer answer = post(device, message);
            if (answer.status() == 401) {
                // Taken back before its time: once more with a new one.
                forgetAccessToken();
                answer = post(device, message);
            }
            return resultOf(answer);
        } catch (RestClientException e) {
            log.warn("Google's push service was not reached: {}", e.getClass().getSimpleName());
            return PushSender.Result.UNAVAILABLE;
        }
    }

    private Answer post(DeviceToken device, PushMessage message) {
        String token = accessToken();
        return client.post()
                .uri(properties.fcm().baseUrl() + "/v1/projects/{project}/messages:send", account.projectId())
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("message", payload(device, message)))
                .exchange((request, response) -> {
                    int status = response.getStatusCode().value();
                    return new Answer(status, status == 200 ? null : codeOf(response));
                });
    }

    private Map<String, Object> payload(DeviceToken device, PushMessage message) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("title", message.title());
        data.put("body", message.body());
        data.put("deepLink", message.deepLink());
        data.put("series", message.series());
        data.put("about", message.about());
        if (message.imageUrl() != null) {
            data.put("imageUrl", message.imageUrl());
        }
        return Map.of(
                "fid", device.getToken(),
                "data", data,
                // Something the person sees, so it may wake a phone that dozes.
                "android", Map.of(
                        "priority", "HIGH",
                        "ttl", properties.expiry().toSeconds() + "s"));
    }

    private static String codeOf(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
        try {
            Refusal refusal = response.bodyTo(Refusal.class);
            if (refusal == null || refusal.error() == null) {
                return null;
            }
            List<Detail> details = refusal.error().details();
            return details == null ? refusal.error().status() : details.stream()
                    .map(Detail::errorCode)
                    .filter(code -> code != null)
                    .findFirst()
                    .orElse(refusal.error().status());
        } catch (RestClientException e) {
            return null;
        }
    }

    private static PushSender.Result resultOf(Answer answer) {
        if (answer.status() == 200) {
            return PushSender.Result.DELIVERED;
        }
        if ("UNREGISTERED".equals(answer.code())) {
            return PushSender.Result.TOKEN_INVALID;
        }
        if (answer.status() >= 400 && answer.status() < 500 && answer.status() != 429) {
            // Something about the account, the project or the message. A 404
            // without that code is a project that is not there, and no reason
            // to forget a device.
            log.error("Google's push service refused a message: {} {}", answer.status(), answer.code());
        } else {
            log.warn("Google's push service could not take a message: {} {}", answer.status(), answer.code());
        }
        // A 429 is the project's quota: the same for every device.
        return answer.status() == 429 || answer.status() >= 500
                ? PushSender.Result.UNAVAILABLE : PushSender.Result.TEMPORARY_FAILURE;
    }

    private synchronized String accessToken() {
        Instant now = clock.instant();
        if (accessToken == null || !now.isBefore(expiresAt)) {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer");
            form.add("assertion", assertion(now));
            Access access = client.post()
                    .uri(properties.fcm().tokenUrl() + "/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(Access.class);
            if (access == null || access.accessToken() == null) {
                throw new RestClientException("Google answered without an access token");
            }
            accessToken = access.accessToken();
            expiresAt = now.plusSeconds(access.expiresIn()).minus(MARGIN);
        }
        return accessToken;
    }

    private synchronized void forgetAccessToken() {
        accessToken = null;
    }

    private String assertion(Instant now) {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(account.privateKeyId()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(account.clientEmail())
                        .claim("scope", SCOPE)
                        .audience(AUDIENCE)
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plus(ASSERTION_LIFETIME)))
                        .build());
        try {
            jwt.sign(new RSASSASigner(account.key()));
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign the request for a Google access token", e);
        }
        return jwt.serialize();
    }

    private static Account accountFrom(String text, JsonMapper json) {
        if (text.isBlank()) {
            log.info("No Firebase service account: Android phones get no notifications");
            return null;
        }
        try {
            KeyFile file = json.readValue(text, KeyFile.class);
            if (file.projectId() == null || file.clientEmail() == null || file.privateKey() == null) {
                throw new IllegalArgumentException("incomplete");
            }
            String base64 = file.privateKey()
                    .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            PrivateKey key = KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
            return new Account(file.projectId(), file.clientEmail(), file.privateKeyId(), (RSAPrivateKey) key);
        } catch (JacksonException | GeneralSecurityException | IllegalArgumentException e) {
            // The type only: a parser quotes what it could not read.
            log.error("watch-guru.notifications.fcm.service-account is not a service account's JSON key ({}). "
                    + "Until then Android phones get no notifications.", e.getClass().getSimpleName());
            return null;
        }
    }

    private record Answer(int status, String code) {
    }

    private record Account(String projectId, String clientEmail, String privateKeyId, RSAPrivateKey key) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KeyFile(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("client_email") String clientEmail,
            @JsonProperty("private_key_id") String privateKeyId,
            @JsonProperty("private_key") String privateKey) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Access(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("expires_in") long expiresIn) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Refusal(Error error) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Error(String status, List<Detail> details) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Detail(String errorCode) {
    }
}

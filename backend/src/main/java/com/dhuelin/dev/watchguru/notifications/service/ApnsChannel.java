package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.config.NotificationProperties;
import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import com.dhuelin.dev.watchguru.security.apple.ApplePrivateKey;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.security.GeneralSecurityException;
import java.security.interfaces.ECPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Apple's push service, over HTTP/2 with a token signed by the developer's key.
 *
 * <p>Settings that do not add up leave it switched off with an ERROR in the
 * log and do not stop the start-up, as with the Sign in with Apple key.
 *
 * <p>Neither the device token nor the address it is part of is ever logged.
 */
@Component
class ApnsChannel implements PushChannel {

    private static final Logger log = LoggerFactory.getLogger(ApnsChannel.class);

    /**
     * How long one provider token is used. Apple refuses one older than an
     * hour, and more than one new one within twenty minutes.
     */
    private static final Duration TOKEN_LIFETIME = Duration.ofMinutes(40);
    /** And not renewed before this. */
    private static final Duration TOKEN_MIN_AGE = Duration.ofMinutes(20);

    private final NotificationProperties.Apns properties;
    private final Duration expiry;
    private final RestClient client;
    private final Clock clock;
    private final ECPrivateKey key;

    private String providerToken;
    private Instant signedAt;

    ApnsChannel(NotificationProperties properties, RestClient apnsRestClient, Clock clock) {
        this.properties = properties.apns();
        this.expiry = properties.expiry();
        this.client = apnsRestClient;
        this.clock = clock;
        this.key = keyFrom(properties.apns());
    }

    @Override
    public DevicePlatform platform() {
        return DevicePlatform.IOS;
    }

    @Override
    public boolean isConfigured() {
        return key != null;
    }

    @Override
    public PushSender.Result send(DeviceToken device, PushMessage message) {
        Answer answer = post(device, message);
        if ("ExpiredProviderToken".equals(answer.reason()) && renewIfOldEnough()) {
            // The machine slept, or its clock moved: once more with a new one.
            answer = post(device, message);
        }
        return resultOf(answer, device);
    }

    private Answer post(DeviceToken device, PushMessage message) {
        try {
            return client.post()
                    .uri("/3/device/{token}", device.getToken())
                    .headers(headers -> {
                        headers.setBearerAuth(providerToken());
                        headers.set("apns-topic", properties.topic());
                        headers.set("apns-push-type", "alert");
                        headers.set("apns-priority", "10");
                        headers.set("apns-expiration",
                                String.valueOf(clock.instant().plus(expiry).getEpochSecond()));
                        headers.set("apns-collapse-id", message.about());
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload(message))
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        Refusal refusal = status == 200 ? null : refusal(response);
                        return new Answer(status,
                                refusal == null ? null : refusal.reason(),
                                refusal == null ? null : refusal.timestamp());
                    });
        } catch (RestClientException e) {
            // The type only: the message names the address, token and all.
            log.warn("Apple's push service was not reached: {}", e.getClass().getSimpleName());
            return new Answer(0, null, null);
        }
    }

    private static Refusal refusal(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
        try {
            return response.bodyTo(Refusal.class);
        } catch (RestClientException e) {
            return null;
        }
    }

    private static Map<String, Object> payload(PushMessage message) {
        Map<String, Object> aps = new LinkedHashMap<>();
        aps.put("alert", Map.of("title", message.title(), "body", message.body()));
        aps.put("sound", "default");
        aps.put("thread-id", message.series());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("aps", aps);
        payload.put("deepLink", message.deepLink());
        if (message.imageUrl() != null) {
            payload.put("imageUrl", message.imageUrl());
        }
        return payload;
    }

    private static PushSender.Result resultOf(Answer answer, DeviceToken device) {
        if (answer.status() == 200) {
            return PushSender.Result.DELIVERED;
        }
        if (answer.status() == 410) {
            // Gone when Apple last looked. Not if the app has registered the
            // same token again since: then it is back.
            boolean back = answer.timestamp() != null && device.getLastSeenAt() != null
                    && device.getLastSeenAt().isAfter(Instant.ofEpochMilli(answer.timestamp()));
            return back ? PushSender.Result.TEMPORARY_FAILURE : PushSender.Result.TOKEN_INVALID;
        }
        if ("BadDeviceToken".equals(answer.reason())) {
            return PushSender.Result.TOKEN_INVALID;
        }
        if (answer.status() >= 400 && answer.status() < 500 && answer.status() != 429) {
            // Something about the key, the topic or the message, the same for
            // every device. No reason to forget any of them.
            log.error("Apple's push service refused a message: {} {}", answer.status(), answer.reason());
        } else if (answer.status() != 0) {
            log.warn("Apple's push service could not take a message: {} {}", answer.status(), answer.reason());
        }
        // A 429 is about one device that was told too much, not about the service.
        return answer.status() == 0 || answer.status() >= 500
                ? PushSender.Result.UNAVAILABLE : PushSender.Result.TEMPORARY_FAILURE;
    }

    private synchronized String providerToken() {
        if (providerToken == null || !clock.instant().isBefore(signedAt.plus(TOKEN_LIFETIME))) {
            renew();
        }
        return providerToken;
    }

    /**
     * Apple refuses a server that changes its token more than once in 20
     * minutes, and a younger one it calls expired means a wrong clock here,
     * which a new one does not mend.
     */
    private synchronized boolean renewIfOldEnough() {
        if (signedAt != null && clock.instant().isBefore(signedAt.plus(TOKEN_MIN_AGE))) {
            log.error("Apple's push service calls a new token expired: check this server's clock");
            return false;
        }
        renew();
        return true;
    }

    private synchronized void renew() {
        Instant now = clock.instant();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(properties.keyId()).build(),
                new JWTClaimsSet.Builder().issuer(properties.teamId()).issueTime(Date.from(now)).build());
        try {
            jwt.sign(new ECDSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign the token for Apple's push service", e);
        }
        providerToken = jwt.serialize();
        signedAt = now;
    }

    private static ECPrivateKey keyFrom(NotificationProperties.Apns properties) {
        if (properties.teamId().isEmpty() && properties.keyId().isEmpty() && properties.privateKey().isEmpty()) {
            log.info("No APNs key: iPhones and iPads get no notifications");
            return null;
        }
        if (properties.teamId().isEmpty() || properties.keyId().isEmpty() || properties.privateKey().isEmpty()) {
            log.error("watch-guru.notifications.apns needs team-id, key-id and private-key together. "
                    + "Until then iPhones and iPads get no notifications.");
            return null;
        }
        try {
            return ApplePrivateKey.read(properties.privateKey());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            log.error("watch-guru.notifications.apns.private-key is not the contents of a .p8 file ({}). "
                    + "Until then iPhones and iPads get no notifications.", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Status 0 is no answer at all. */
    private record Answer(int status, String reason, Long timestamp) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Refusal(String reason, Long timestamp) {
    }
}

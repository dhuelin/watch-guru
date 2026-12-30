package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.time.LocalTime;

/**
 * New-episode notifications (#19).
 *
 * @param enabled       master switch for the scan; off leaves every other part
 *                      of the feature in place and simply sends nothing
 * @param lookbackDays  how far back an episode may have aired and still be
 *                      announced. Not one day: a scan that did not run, or a
 *                      user whose quiet hours covered the whole window, would
 *                      otherwise silently lose the episode
 * @param quietFrom     earliest local time a push may be sent
 * @param quietUntil    latest local time a push may be sent
 * @param dailyCap      most notifications one user may receive in a local day.
 *                      Six series returning at once is a real Tuesday, and six
 *                      pushes in a minute is how an app gets muted for good
 * @param expiry        how long a push service keeps trying a phone that is
 *                      switched off
 * @param connectTimeout how long to wait for a connection to a push service
 * @param readTimeout   how long to wait for its answer
 * @param apns          how to reach iPhones and iPads; empty until there is a key
 * @param fcm           how to reach Android phones; empty until there is a key
 */
@ConfigurationProperties(prefix = "watch-guru.notifications")
public record NotificationProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("3") int lookbackDays,
        @DefaultValue("09:00") LocalTime quietFrom,
        @DefaultValue("21:00") LocalTime quietUntil,
        @DefaultValue("3") int dailyCap,
        @DefaultValue("1d") Duration expiry,
        @DefaultValue("3s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @DefaultValue Apns apns,
        @DefaultValue Fcm fcm
) {

    /**
     * Apple's push service. The key is one with "Apple Push Notifications
     * service" ticked; the one for Sign in with Apple may be the same key.
     *
     * @param topic   the app's bundle id
     * @param baseUrl where builds from the App Store and TestFlight are
     *                reached; one run from Xcode registers with the sandbox
     *                instead, and its token is unknown here
     */
    public record Apns(
            @DefaultValue("") String teamId,
            @DefaultValue("") String keyId,
            @DefaultValue("") String privateKey,
            @DefaultValue("dev.huelin.watchguru") String topic,
            @DefaultValue("https://api.push.apple.com") String baseUrl
    ) {
        /** Leaves the key out of any log line. */
        @Override
        public String toString() {
            return "Apns[teamId=" + teamId + ", keyId=" + keyId + ", privateKey="
                    + (privateKey.isEmpty() ? "none" : "set") + ", topic=" + topic + "]";
        }
    }

    /**
     * Firebase Cloud Messaging.
     *
     * @param serviceAccount the contents of a service account's JSON key
     */
    public record Fcm(
            @DefaultValue("") String serviceAccount,
            @DefaultValue("https://fcm.googleapis.com") String baseUrl,
            @DefaultValue("https://oauth2.googleapis.com") String tokenUrl
    ) {
        /** Leaves the key out of any log line. */
        @Override
        public String toString() {
            return "Fcm[serviceAccount=" + (serviceAccount.isEmpty() ? "none" : "set") + "]";
        }
    }
}

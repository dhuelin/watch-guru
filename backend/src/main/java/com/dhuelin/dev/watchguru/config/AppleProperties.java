package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Talking to Apple about a Sign in with Apple, so that deleting an account can
 * end it there too (#419).
 *
 * <p>Signing in needs none of this: a token from Apple is verified with
 * Apple's public keys. Ending the authorisation is a call made as the
 * developer, and that takes a key a person creates in the developer portal.
 * Off until the three values are set; signing in and deleting an account work
 * without them.
 *
 * @param teamId         the ten characters of the developer team
 * @param keyId          the ten characters naming the key
 * @param privateKey     the contents of the {@code .p8} file Apple hands out
 *                       once. Line breaks may be missing or written as
 *                       {@code \n}: not every place secrets are kept in
 *                       preserves them
 * @param webClientId    the Services ID the Android app signs in with
 * @param webRedirectUri the return URL that app names in its request. Apple
 *                       wants it again with the code, and only for this
 *                       client: the iOS app's request has none
 * @param baseUrl        Apple's identity service
 */
@ConfigurationProperties(prefix = "watch-guru.apple")
public record AppleProperties(
        @DefaultValue("") String teamId,
        @DefaultValue("") String keyId,
        @DefaultValue("") String privateKey,
        @DefaultValue("dev.huelin.watchguru.signin") String webClientId,
        @DefaultValue("https://watch-guru-api.fly.dev/api/v1/auth/apple/callback") String webRedirectUri,
        @DefaultValue("https://appleid.apple.com") String baseUrl,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("4s") Duration readTimeout
) {

    public AppleProperties {
        teamId = teamId == null ? "" : teamId.strip();
        keyId = keyId == null ? "" : keyId.strip();
        privateKey = privateKey == null ? "" : privateKey.strip();
    }

    /** Leaves the key out: a record prints every component otherwise. */
    @Override
    public String toString() {
        return "AppleProperties[teamId=" + teamId + ", keyId=" + keyId
                + ", privateKey=" + (privateKey.isEmpty() ? "none" : "set") + "]";
    }
}

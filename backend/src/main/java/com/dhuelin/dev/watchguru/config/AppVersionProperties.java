package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Which app versions the backend still serves (#327). Read by the apps at
 * launch from {@code GET /api/v1/app-config}.
 *
 * <p>Raise {@code minimum} only together with a release whose changes an
 * older app cannot handle: every app below it shows a full-screen "Update
 * Watch Guru" and nothing else. {@code recommended} only shows a notice that
 * can be dismissed. Both blank (the default) means every version is fine.
 *
 * @param ios     the iPhone and iPad app
 * @param android the Android app
 */
@ConfigurationProperties(prefix = "watch-guru.app-versions")
public record AppVersionProperties(
        @DefaultValue Platform ios,
        @DefaultValue Platform android
) {

    /**
     * @param minimum     oldest version that may still be used, as
     *                    {@code MAJOR.MINOR.PATCH}; blank for none
     * @param recommended version users are nudged to; blank for none
     * @param storeUrl    where the update button leads; blank to let the app
     *                    use its own store link
     */
    public record Platform(
            @DefaultValue("") String minimum,
            @DefaultValue("") String recommended,
            @DefaultValue("") String storeUrl
    ) {
    }
}

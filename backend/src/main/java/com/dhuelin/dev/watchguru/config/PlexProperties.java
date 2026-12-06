package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Signing in with Plex, and reading watch history from the user's own server.
 *
 * <p>Unlike Trakt there is no application to register and no client secret:
 * Plex identifies an application by a stable client identifier it makes up
 * itself, and the user approves it on plex.tv. So this works on every
 * deployment that can seal credentials, with nothing to configure.
 *
 * @param clientIdentifier     how plex.tv knows this application. Must stay the
 *                             same for ever: a token is issued to this
 *                             identifier, and the user sees it in their list of
 *                             authorised devices
 * @param plexTvUrl            plex.tv's API
 * @param authAppUrl           Plex's sign-in page, which the user approves on
 * @param pinTtl               how long a sign-in may take before it is abandoned
 * @param pageSize             history entries per request to a server
 * @param maxPages             pages one run may read from one server. A first
 *                             sync of years of viewing is continued by the next
 *                             run, because the cursor only advances past what
 *                             was read
 * @param allowPrivateAddresses only for tests: whether a server address that
 *                             resolves to a private or loopback address may be
 *                             called. Never in production, where it would let
 *                             anybody point this service at its own network
 * @param appCallbackUri       where the browser goes once the user approved,
 *                             which closes the app's sign-in sheet
 */
@ConfigurationProperties(prefix = "watch-guru.plex")
public record PlexProperties(
        @DefaultValue("watch-guru-api-3f6c2a9e-plex") String clientIdentifier,
        @DefaultValue("Watch Guru") String product,
        @DefaultValue("https://plex.tv") String plexTvUrl,
        @DefaultValue("https://app.plex.tv/auth") String authAppUrl,
        @DefaultValue("15m") Duration pinTtl,
        @DefaultValue("100") int pageSize,
        @DefaultValue("20") int maxPages,
        @DefaultValue("4s") Duration connectTimeout,
        @DefaultValue("15s") Duration readTimeout,
        @DefaultValue("false") boolean allowPrivateAddresses,
        @DefaultValue("watchguru://plex/callback") String appCallbackUri
) {
}

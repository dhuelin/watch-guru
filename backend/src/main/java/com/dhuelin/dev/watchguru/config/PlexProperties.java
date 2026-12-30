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
 * @param maxRounds            how often one run may start again from its
 *                             cursor after stopping at the page limit or
 *                             the lookup budget, so that a first sync of
 *                             years of viewing finishes by itself instead
 *                             of a slice every fifteen minutes
 * @param roundPause           the breath between two rounds, which is what
 *                             keeps a long first sync from being one
 *                             unbroken burst at the metadata provider
 * @param allowPrivateAddresses only for tests: whether a server address that
 *                             resolves to a private or loopback address may be
 *                             called. Never in production, where it would let
 *                             anybody point this service at its own network
 * @param appCallbackUri       where the browser goes once the user approved,
 *                             which closes the app's sign-in sheet
 * @param activitySyncInterval how long after an account's last sync opening
 *                             the app syncs it again. The app being used is
 *                             what makes a fresh sync worth having; the
 *                             nightly run only catches whoever did not open it
 * @param catalogueWait        how long a sync waits at titles the catalogue
 *                             provider cannot be reached for, before it reports
 *                             them as not matched and reads on; as for Trakt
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
        @DefaultValue("200") int maxRounds,
        @DefaultValue("1s") Duration roundPause,
        @DefaultValue("4s") Duration connectTimeout,
        @DefaultValue("15s") Duration readTimeout,
        @DefaultValue("false") boolean allowPrivateAddresses,
        @DefaultValue("watchguru://plex/callback") String appCallbackUri,
        @DefaultValue("30m") Duration activitySyncInterval,
        @DefaultValue("24h") Duration catalogueWait
) {
}

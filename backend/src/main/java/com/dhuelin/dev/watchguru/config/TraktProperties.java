package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

/**
 * Connecting Trakt (#39).
 *
 * <p>Off unless a client id is configured. Trakt applications are free but
 * have to be registered by a person, and an "enabled" flag without
 * credentials would offer a Connect button that fails after the user has
 * already authorised -- the worst place to discover a deployment is not
 * configured. Trakt signs users in with PKCE and issues new applications no
 * client secret (#556), so the client id is all it takes; a secret is sent
 * only when one is set.
 *
 * <p>Trakt serves sign-in and data from two hosts (#489): every OAuth route
 * (the page the user approves on, the token exchange and renewal, the revoke)
 * is on {@code auth.trakt.tv}, everything else on {@code api.trakt.tv}. From
 * 1 February 2027 Trakt may refuse sign-ins that still go through the old
 * hosts. All three addresses are settings, so the next move is a change of
 * configuration. An address left empty counts as not set: an environment
 * variable that exists but is empty would otherwise send the token calls to
 * whatever the data host is, with no error anywhere.
 *
 * @param clientId     from the Trakt application registration
 * @param clientSecret optional: Trakt issues one only when it is asked for in
 *                     the Production access request. Sent with the token
 *                     calls when set; never leaves this service
 * @param baseUrl      where the data calls go (history, watchlist)
 * @param authBaseUrl  where the token calls go: {@code /oauth/token} and
 *                     {@code /oauth/revoke} are appended to it
 * @param authorizeUrl the page the user is sent to, to approve
 * @param redirectUri  where Trakt sends the user back. Must match the
 *                     registration exactly. Left empty it is built from
 *                     {@code watch-guru.plex.public-base-url}, which is the
 *                     same address the Plex webhook uses
 * @param pageSize     history items per request. Trakt's maximum is 250
 *                     (since June 2026; it returns its own number when asked
 *                     for more). 100 keeps one page small enough that a
 *                     failure loses little and the cursor moves often
 * @param maxPages     pages one round of a sync may read, before it writes
 *                     down how far it got
 * @param maxRounds    rounds one sync may run. A first sync of a decade of
 *                     history is tens of thousands of items and hundreds of
 *                     titles the catalogue has never held; it is read in
 *                     rounds with a pause between them, and what the last
 *                     round did not reach is where the next sync carries on.
 *                     Sync now runs one round and leaves the rest to a run
 *                     in the background
 * @param roundPause   the breath between two rounds, which is what keeps a
 *                     long history from being one unbroken burst of lookups
 *                     at the catalogue provider
 * @param catalogueWait how long a sync waits at a title the catalogue
 *                     provider cannot be reached for, before it reports the
 *                     title as not matched and reads on. An outage shorter
 *                     than this loses nothing; a title the provider fails on
 *                     for good holds the history up for this long, once
 * @param stateTtl     how long an authorisation started in a browser stays
 *                     redeemable
 * @param appCallbackUri where the callback hands the code and state on to, so
 *                     the signed-in app can finish the flow. Both apps
 *                     register this scheme; changing it means changing them
 */
@ConfigurationProperties(prefix = "watch-guru.trakt")
public record TraktProperties(
        String clientId,
        String clientSecret,
        @DefaultValue("https://api.trakt.tv") String baseUrl,
        @DefaultValue("https://auth.trakt.tv") String authBaseUrl,
        @DefaultValue("https://auth.trakt.tv/oauth/authorize") String authorizeUrl,
        @DefaultValue("") String redirectUri,
        @DefaultValue("100") int pageSize,
        @DefaultValue("20") int maxPages,
        @DefaultValue("10m") Duration stateTtl,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("15s") Duration readTimeout,
        @DefaultValue("watchguru://trakt/callback") String appCallbackUri,
        @DefaultValue("200") int maxRounds,
        @DefaultValue("1s") Duration roundPause,
        @DefaultValue("24h") Duration catalogueWait
) {

    public TraktProperties {
        baseUrl = address("base-url", baseUrl, "https://api.trakt.tv");
        authBaseUrl = address("auth-base-url", authBaseUrl, "https://auth.trakt.tv");
        authorizeUrl = address("authorize-url", authorizeUrl, "https://auth.trakt.tv/oauth/authorize");
        if (pageSize < 1 || maxPages < 1 || maxRounds < 1) {
            // Zero of any of them is a sync that reads nothing and says it is done.
            throw new IllegalArgumentException("watch-guru.trakt.page-size, max-pages and max-rounds must be "
                    + "at least 1, but are " + pageSize + ", " + maxPages + " and " + maxRounds);
        }
    }

    /**
     * One of the three addresses, without surrounding spaces or a trailing
     * slash, or the default when nothing was given. Anything that is not an
     * http(s) address stops the start-up with the setting's name, rather than
     * failing every Trakt call later with an error about a URI.
     */
    private static String address(String setting, String value, String fallback) {
        String given = value == null ? "" : value.strip();
        while (given.endsWith("/")) {
            given = given.substring(0, given.length() - 1);
        }
        if (given.isEmpty()) {
            return fallback;
        }
        URI uri;
        try {
            uri = new URI(given);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(
                    "watch-guru.trakt." + setting + " is not an address: " + given, e);
        }
        boolean web = "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
        if (!web || uri.getHost() == null) {
            throw new IllegalArgumentException(
                    "watch-guru.trakt." + setting + " must be an http(s) address, but is: " + given);
        }
        return given;
    }

    /** Whether this deployment has been given a Trakt application to act as. */
    public boolean isConfigured() {
        return clientId != null && !clientId.isBlank();
    }

    /** Whether a client secret was set, to send along with the token calls. */
    public boolean hasClientSecret() {
        return clientSecret != null && !clientSecret.isBlank();
    }
}

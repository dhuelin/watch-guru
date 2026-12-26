package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

/**
 * Connecting Trakt (#39).
 *
 * <p>Off unless a client id and secret are configured. Trakt applications are
 * free but have to be registered by a person, and an "enabled" flag without
 * credentials would offer a Connect button that fails after the user has
 * already authorised -- the worst place to discover a deployment is not
 * configured.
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
 * @param clientSecret likewise. Never leaves this service: the apps do not see
 *                     it, which is why the OAuth code is exchanged here rather
 *                     than on the phone
 * @param baseUrl      where the data calls go (history, watchlist)
 * @param authBaseUrl  where the token calls go: {@code /oauth/token} and
 *                     {@code /oauth/revoke} are appended to it
 * @param authorizeUrl the page the user is sent to, to approve
 * @param redirectUri  where Trakt sends the user back. Must match the
 *                     registration exactly. Left empty it is built from
 *                     {@code watch-guru.plex.public-base-url}, which is the
 *                     same address the Plex webhook uses
 * @param pageSize     history items per request. Trakt's maximum is 1000; 100
 *                     keeps one page small enough that a failure loses little
 *                     and the cursor moves often
 * @param maxPages     pages one sync may read. A first sync of a decade of
 *                     history is tens of thousands of items, and reading it in
 *                     bounded runs means no single run holds a connection open
 *                     for minutes -- the cursor makes the next run continue
 *                     where this one stopped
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
        @DefaultValue("watchguru://trakt/callback") String appCallbackUri
) {

    public TraktProperties {
        baseUrl = address("base-url", baseUrl, "https://api.trakt.tv");
        authBaseUrl = address("auth-base-url", authBaseUrl, "https://auth.trakt.tv");
        authorizeUrl = address("authorize-url", authorizeUrl, "https://auth.trakt.tv/oauth/authorize");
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
        return clientId != null && !clientId.isBlank()
                && clientSecret != null && !clientSecret.isBlank();
    }
}

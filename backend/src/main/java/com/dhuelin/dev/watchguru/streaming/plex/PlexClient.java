package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.config.PlexProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.Optional;

/**
 * plex.tv and Plex Media Server, in the calls this service makes.
 *
 * <p>Every failure arrives as {@link PlexException}; callers that need to tell
 * "sign in again" from "try later" ask {@link PlexException#isAuthFailure()}.
 */
@Component
public class PlexClient {

    private static final String TOKEN_HEADER = "X-Plex-Token";

    private static final ParameterizedTypeReference<List<PlexResponses.Resource>> RESOURCES =
            new ParameterizedTypeReference<>() {
            };

    private final RestClient client;
    private final PlexProperties properties;

    public PlexClient(RestClient plexRestClient, PlexProperties properties) {
        this.client = plexRestClient;
        this.properties = properties;
    }

    /**
     * Starts a sign-in. A strong PIN, because it is approved through Plex's
     * own sign-in page rather than typed in at plex.tv/link.
     */
    public PlexResponses.Pin createPin() {
        try {
            PlexResponses.Pin pin = client.post()
                    .uri(properties.plexTvUrl() + "/api/v2/pins?strong=true")
                    .retrieve()
                    .body(PlexResponses.Pin.class);
            if (pin == null || pin.id() == null || pin.code() == null) {
                throw new PlexException("plex.tv returned no PIN", false);
            }
            return pin;
        } catch (RestClientException e) {
            throw PlexException.from("starting a sign-in", true, e);
        }
    }

    /**
     * The PIN as it stands now.
     *
     * @return empty when plex.tv no longer knows it -- expired, or never ours
     */
    public Optional<PlexResponses.Pin> checkPin(long pinId, String code) {
        try {
            return Optional.ofNullable(client.get()
                    .uri(UriComponentsBuilder.fromUriString(properties.plexTvUrl())
                            .path("/api/v2/pins/{id}")
                            .queryParam("code", code)
                            .buildAndExpand(pinId)
                            .encode()
                            .toUri())
                    .retrieve()
                    .body(PlexResponses.Pin.class));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw PlexException.from("checking a sign-in", true, e);
        }
    }

    /** The account a token belongs to. A 401 means the token is finished. */
    public PlexResponses.User user(String token) {
        try {
            PlexResponses.User user = client.get()
                    .uri(properties.plexTvUrl() + "/api/v2/user")
                    .header(TOKEN_HEADER, token)
                    .retrieve()
                    .body(PlexResponses.User.class);
            if (user == null) {
                throw new PlexException("plex.tv returned no account", false);
            }
            return user;
        } catch (RestClientException e) {
            throw PlexException.from("reading the account", true, e);
        }
    }

    /** Every device on the account, servers among them, with how to reach each. */
    public List<PlexResponses.Resource> resources(String token) {
        try {
            List<PlexResponses.Resource> resources = client.get()
                    .uri(properties.plexTvUrl() + "/api/v2/resources?includeHttps=1&includeRelay=1")
                    .header(TOKEN_HEADER, token)
                    .retrieve()
                    .body(RESOURCES);
            return resources == null ? List.of() : resources;
        } catch (RestClientException e) {
            throw PlexException.from("listing your servers", true, e);
        }
    }

    /**
     * Tells plex.tv this application is finished with the token.
     *
     * <p>Never fatal, for the reason Trakt's revoke is not: the user asked to
     * disconnect, and the local end goes regardless.
     */
    public void signOut(String token) {
        try {
            client.delete()
                    .uri(properties.plexTvUrl() + "/api/v2/users/signout")
                    .header(TOKEN_HEADER, token)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            // Already signed out, unreachable, or the call moved: the token is
            // deleted here either way, and the user can remove the device in
            // their Plex account settings.
        }
    }

    /**
     * The ids a film or series in the library is known by elsewhere.
     *
     * <p>History names what was watched and nothing more, and a name is a poor
     * key: two series are called "One Piece", and a library set to German
     * calls every title something the catalogue does not. The library record
     * carries the provider's own id.
     *
     * @param server   an address {@link PlexServerAddress} has accepted
     * @param titleKey {@code /library/metadata/<digits>}, from a history entry.
     *                 Anything else is refused rather than requested: it came
     *                 from the server, and it becomes a path on it
     * @return {@link PlexResponses.ExternalIds#NONE} when the item has gone or
     *         carries none
     */
    public PlexResponses.ExternalIds externalIds(URI server, String serverToken, String titleKey) {
        if (titleKey == null || !titleKey.matches("/library/metadata/\\d{1,18}")) {
            return PlexResponses.ExternalIds.NONE;
        }
        URI uri = UriComponentsBuilder.fromUri(server)
                .path(titleKey)
                .queryParam("includeGuids", 1)
                .build().toUri();
        try {
            PlexResponses.MetadataEnvelope envelope = client.get()
                    .uri(uri)
                    .header(TOKEN_HEADER, serverToken)
                    .retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new PlexException("The Plex server answered with a redirect, which is "
                                + "not followed", false);
                    })
                    .body(PlexResponses.MetadataEnvelope.class);
            if (envelope == null || envelope.container() == null || envelope.container().items() == null
                    || envelope.container().items().isEmpty()) {
                return PlexResponses.ExternalIds.NONE;
            }
            return PlexResponses.ExternalIds.of(envelope.container().items().getFirst());
        } catch (HttpClientErrorException.NotFound e) {
            // Watched, then deleted from the library. The name is all there is.
            return PlexResponses.ExternalIds.NONE;
        } catch (RestClientException e) {
            throw PlexException.from("reading a library item", false, e);
        }
    }

    /**
     * One page of the server owner's own viewing, oldest first, so paging
     * forward from a cursor never leaves a gap behind it.
     *
     * @param server     an address {@link PlexServerAddress} has accepted
     * @param after      only viewings after this many epoch seconds, or null
     *                   for all of them
     */
    public PlexResponses.HistoryContainer history(URI server, String serverToken, Long after, int start) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromUri(server)
                .path("/status/sessions/history/all")
                .queryParam("sort", "viewedAt:asc")
                // On a server you own, your own account is always 1. Anybody
                // else in a Plex Home, or a friend it is shared with, has a
                // different id, and their evenings are not this user's.
                .queryParam("accountID", 1);
        String url = uri.build().toUriString();
        if (after != null) {
            // Plex's filter syntax puts the operator in the key, which a URI
            // builder would encode into something Plex does not recognise.
            url += "&viewedAt%3E=" + after;
        }
        try {
            PlexResponses.HistoryEnvelope envelope = client.get()
                    .uri(URI.create(url))
                    .header(TOKEN_HEADER, serverToken)
                    .header("X-Plex-Container-Start", Integer.toString(start))
                    .header("X-Plex-Container-Size", Integer.toString(properties.pageSize()))
                    .retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new PlexException("The Plex server answered with a redirect, which is "
                                + "not followed", false);
                    })
                    .body(PlexResponses.HistoryEnvelope.class);
            if (envelope == null || envelope.container() == null) {
                return new PlexResponses.HistoryContainer(0, 0, List.of());
            }
            return envelope.container();
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.UNAUTHORIZED || e.getStatusCode() == HttpStatus.FORBIDDEN) {
                throw new PlexException("The Plex server did not let this account read its history",
                        false, e);
            }
            throw PlexException.from("reading history", false, e);
        } catch (RestClientException e) {
            throw PlexException.from("reading history", false, e);
        }
    }
}

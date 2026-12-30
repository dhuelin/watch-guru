package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.config.TraktProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Trakt's HTTP API, in the calls this service makes.
 *
 * <p>Two hosts (#489): the token calls go to Trakt's sign-in host, the data
 * calls to its API host. One client serves both, so both carry the headers
 * that name this application.
 *
 * <p>Everything here is a network call to somebody else's service, so every
 * failure arrives as {@link TraktException} -- one type, whether Trakt was
 * unreachable, rate limiting, or refused the credentials. Callers that need to
 * tell "reconnect" from "try later" ask {@link TraktException#isAuthFailure()},
 * which is the only distinction that changes what a user is told.
 */
@Component
public class TraktClient {

    private static final Logger log = LoggerFactory.getLogger(TraktClient.class);

    private static final ParameterizedTypeReference<List<TraktResponses.HistoryItem>> HISTORY =
            new ParameterizedTypeReference<>() {
            };

    private static final ParameterizedTypeReference<List<TraktResponses.WatchlistEntry>> WATCHLIST =
            new ParameterizedTypeReference<>() {
            };

    private final RestClient client;
    private final TraktProperties properties;

    public TraktClient(RestClient traktRestClient, TraktProperties properties) {
        this.client = traktRestClient;
        this.properties = properties;
    }

    /**
     * Turns the code from the callback into a token pair.
     *
     * @param codeVerifier the PKCE verifier whose challenge went on the
     *                     authorisation (#556), or null for an authorisation
     *                     that was started without one
     */
    public TraktResponses.Token exchange(String code, String redirectUri, String codeVerifier) {
        Map<String, String> body = application();
        body.put("code", code);
        body.put("redirect_uri", redirectUri);
        body.put("grant_type", "authorization_code");
        if (codeVerifier != null) {
            body.put("code_verifier", codeVerifier);
        }
        return token(body);
    }

    /** Renews an access token that is expiring, using the refresh token. */
    public TraktResponses.Token refresh(String refreshToken, String redirectUri) {
        Map<String, String> body = application();
        body.put("refresh_token", refreshToken);
        body.put("redirect_uri", redirectUri);
        body.put("grant_type", "refresh_token");
        return token(body);
    }

    /**
     * What names the application in a token call: the client id, and the
     * client secret only when this deployment has one (#556).
     *
     * <p>Trakt issues new applications no secret and signs users in with PKCE
     * instead, so a secret is the exception. Sending an empty one would be a
     * wrong credential rather than a missing one.
     */
    private Map<String, String> application() {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("client_id", properties.clientId());
        if (properties.hasClientSecret()) {
            body.put("client_secret", properties.clientSecret());
        }
        return body;
    }

    /**
     * Tells Trakt the token is finished with.
     *
     * <p>Called on disconnect, and its failure is never fatal: the user asked
     * to disconnect, so the local end of the connection goes regardless. A
     * token left live at Trakt is untidy; refusing to disconnect because Trakt
     * was unreachable would be worse.
     */
    public void revoke(String accessToken) {
        try {
            client.post()
                    .uri(authUri("/oauth/revoke"))
                    .body(revocation(accessToken))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            int code = e.getStatusCode().value();
            if (code >= 400 && code < 500 && code != 408 && code != 429) {
                // RFC 7009: revoking a token that is already invalid is a 200,
                // so a 4xx here is Trakt refusing this application -- possibly
                // because it wants a client secret this deployment has none of
                // (#556). Every disconnect then leaves its token live at Trakt,
                // against what the privacy policy says.
                log.error("Trakt refused revoking a token with {}. Check the Trakt application: client id{} "
                        + "(docs/TRAKT.md#renewal).", code, secretHint());
            } else {
                log.warn("Could not revoke a Trakt token: {}", e.toString());
            }
        } catch (RestClientException e) {
            log.warn("Could not revoke a Trakt token: {}", e.toString());
        }
    }

    /**
     * What to add to a refusal about the secret: with none set, Trakt may
     * want one for renewal and revoke, which its documentation leaves open
     * (#556).
     */
    private String secretHint() {
        return properties.hasClientSecret()
                ? " and secret"
                : "; no client secret is set, and Trakt may want one for renewal and revoke "
                        + "(ask for it in the Production access request, then set WATCH_GURU_TRAKT_CLIENT_SECRET)";
    }

    private Map<String, String> revocation(String accessToken) {
        Map<String, String> body = application();
        body.put("token", accessToken);
        return body;
    }

    /**
     * Which Trakt account a token is for, as a name to compare with and not
     * to show.
     *
     * @return empty when Trakt did not say, whatever the reason: the caller
     *         has a connection that works and must not lose it over this
     */
    public Optional<String> account(String accessToken) {
        try {
            TraktResponses.Settings settings = client.get()
                    .uri("/users/settings")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(TraktResponses.Settings.class);
            TraktResponses.UserIds ids = settings == null || settings.user() == null ? null : settings.user().ids();
            if (ids != null && ids.uuid() != null && !ids.uuid().isBlank()) {
                return Optional.of("uuid:" + ids.uuid());
            }
            if (ids != null && ids.slug() != null && !ids.slug().isBlank()) {
                return Optional.of("slug:" + ids.slug());
            }
            log.warn("Trakt did not say which account a new connection is for");
        } catch (RestClientException e) {
            log.warn("Could not ask Trakt which account a new connection is for: {}", e.toString());
        }
        return Optional.empty();
    }

    /**
     * One page of watched history, newest first.
     *
     * <p>Trakt has no other order, and its pages are counted from the newest
     * entry, so a page number means something else as soon as a viewing is
     * added or removed. A caller that reads a long history therefore moves
     * {@code endAt} down as it goes and asks for the first page again,
     * rather than asking for page after page.
     *
     * @param startAt only viewings at or after this instant, or null for no
     *                lower limit: how a sync asks for what is new since the
     *                last one
     * @param endAt   only viewings up to this instant, or null for no upper
     *                limit: how a sync reads on, backwards, from where it
     *                stopped
     */
    public TraktResponses.HistoryPage history(String accessToken, Instant startAt, Instant endAt, int page) {
        try {
            ResponseEntity<List<TraktResponses.HistoryItem>> response = client.get()
                    .uri(uri -> {
                        uri.path("/sync/history")
                                .queryParam("page", page)
                                .queryParam("limit", properties.pageSize());
                        if (startAt != null) {
                            uri.queryParam("start_at", startAt.toString());
                        }
                        if (endAt != null) {
                            uri.queryParam("end_at", endAt.toString());
                        }
                        return uri.build();
                    })
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .toEntity(HISTORY);

            return new TraktResponses.HistoryPage(
                    response.getBody() == null ? List.of() : response.getBody(),
                    page,
                    pageCount(response.getHeaders()));
        } catch (RestClientException e) {
            throw TraktException.from("reading history", e);
        }
    }

    /**
     * The whole watchlist, films and series (#305).
     *
     * <p>Unpaged: Trakt returns every item when no page is asked for, and a
     * watchlist is capped per account, so this is bounded.
     */
    public List<TraktResponses.WatchlistEntry> watchlist(String accessToken) {
        try {
            List<TraktResponses.WatchlistEntry> entries = new ArrayList<>();
            for (String type : List.of("movies", "shows")) {
                List<TraktResponses.WatchlistEntry> page = client.get()
                        .uri("/sync/watchlist/{type}", type)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .retrieve()
                        .body(WATCHLIST);
                if (page != null) {
                    entries.addAll(page);
                }
            }
            return entries;
        } catch (RestClientException e) {
            throw TraktException.from("reading the watchlist", e);
        }
    }

    /** Adds titles to the watchlist. Refused with 420 when the list is full. */
    public TraktResponses.WatchlistChangeResult addToWatchlist(String accessToken,
                                                               TraktResponses.WatchlistChange change) {
        return changeWatchlist(accessToken, "/sync/watchlist", change, "adding to the watchlist");
    }

    /** Takes titles off the watchlist. Titles not on it are reported, not refused. */
    public TraktResponses.WatchlistChangeResult removeFromWatchlist(String accessToken,
                                                                    TraktResponses.WatchlistChange change) {
        return changeWatchlist(accessToken, "/sync/watchlist/remove", change, "removing from the watchlist");
    }

    /**
     * Longest wait for Trakt's {@code Retry-After} before giving up on a
     * write: Trakt allows one authenticated write a second, so a 429 normally
     * asks for a second or two.
     */
    private static final long MAX_RETRY_AFTER_SECONDS = 10;

    private TraktResponses.WatchlistChangeResult changeWatchlist(String accessToken, String path,
                                                                 TraktResponses.WatchlistChange change,
                                                                 String what) {
        try {
            return postChange(accessToken, path, change);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() != 429) {
                throw TraktException.from(what, e);
            }
            // Rate limited: wait as long as Trakt asks (bounded), then once more.
            pause(retryAfterSeconds(e.getResponseHeaders()));
            try {
                return postChange(accessToken, path, change);
            } catch (RestClientException again) {
                throw TraktException.from(what, again);
            }
        } catch (RestClientException e) {
            throw TraktException.from(what, e);
        }
    }

    private TraktResponses.WatchlistChangeResult postChange(String accessToken, String path,
                                                            TraktResponses.WatchlistChange change) {
        TraktResponses.WatchlistChangeResult result = client.post()
                .uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .body(change)
                .retrieve()
                .body(TraktResponses.WatchlistChangeResult.class);
        return result == null ? new TraktResponses.WatchlistChangeResult(null) : result;
    }

    private static long retryAfterSeconds(HttpHeaders headers) {
        String value = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        try {
            long seconds = value == null ? 1 : Long.parseLong(value.trim());
            return Math.clamp(seconds, 1, MAX_RETRY_AFTER_SECONDS);
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static void pause(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private TraktResponses.Token token(Map<String, String> body) {
        try {
            TraktResponses.Token token = client.post()
                    .uri(authUri("/oauth/token"))
                    .body(body)
                    .retrieve()
                    .body(TraktResponses.Token.class);

            if (token == null || token.accessToken() == null || token.accessToken().isBlank()) {
                // Not a refusal: Trakt said 200. The next run asks again, and
                // if the refresh token was spent on this, Trakt says so then.
                throw new TraktException("Trakt answered a token call without an access token", false);
            }
            return token;
        } catch (RestClientException e) {
            TraktException failure = TraktException.fromTokenCall(e);
            if (failure.isApplicationRefused()) {
                // Every connection fails the same way until this is fixed,
                // and no user can fix it: make it findable in the log.
                log.error("{}. Check the Trakt application: client id{}, the redirect URI "
                        + "registered for it, and that Trakt still lists it as approved "
                        + "(docs/TRAKT.md#renewal).", failure.getMessage(), secretHint());
            }
            throw failure;
        }
    }

    /**
     * An address on Trakt's sign-in host. Absolute, so the client's base
     * address (the API host) is not put in front of it.
     */
    private URI authUri(String path) {
        // No trailing slash to mind: TraktProperties hands the address out without one.
        return URI.create(properties.authBaseUrl() + path);
    }

    /**
     * How many pages Trakt says there are, or 0 when it does not say.
     *
     * <p>Not 1 for a missing header: that would read as "this was the last
     * page", and a long history would end after its first hundred viewings
     * with nothing to show for it. Unknown, the caller reads on until a page
     * comes back empty.
     */
    private static int pageCount(HttpHeaders headers) {
        String value = headers.getFirst("X-Pagination-Page-Count");
        try {
            return value == null ? 0 : Math.max(Integer.parseInt(value.trim()), 1);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}

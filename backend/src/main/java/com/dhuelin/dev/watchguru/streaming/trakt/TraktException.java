package com.dhuelin.dev.watchguru.streaming.trakt;

import org.springframework.core.NestedExceptionUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestClientException;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Anything Trakt could not do for us.
 *
 * <p>One distinction is carried, because it is the only one that changes what
 * a user should be told: a 401 or 403 means the authorisation is no longer
 * good and they have to reconnect, while everything else means try later.
 */
public class TraktException extends RuntimeException {

    /** Trakt's answer when a list is at the account's limit (#305). */
    static final int LIMIT_REACHED = 420;

    private final boolean authFailure;
    private final boolean applicationRefused;
    private final int status;

    public TraktException(String message, boolean authFailure) {
        this(message, authFailure, false, 0, null);
    }

    public TraktException(String message, boolean authFailure, Throwable cause) {
        this(message, authFailure, false, 0, cause);
    }

    private TraktException(String message, boolean authFailure, int status, Throwable cause) {
        this(message, authFailure, false, status, cause);
    }

    private TraktException(String message, boolean authFailure, boolean applicationRefused,
                           int status, Throwable cause) {
        super(message, cause);
        this.authFailure = authFailure;
        this.applicationRefused = applicationRefused;
        this.status = status;
    }

    public boolean isAuthFailure() {
        return authFailure;
    }

    /**
     * Trakt refused a token call for a reason that lies with this
     * deployment's Trakt application, not with the user's authorisation: a
     * wrong client id or secret or redirect URI, or an application Trakt has not
     * approved. Something for whoever runs the server to fix.
     */
    public boolean isApplicationRefused() {
        return applicationRefused;
    }

    /**
     * Trakt refused because a list is full: free accounts have a capped
     * watchlist, and Trakt answers 420 rather than a 4xx anybody else uses.
     */
    public boolean isLimitReached() {
        return status == LIMIT_REACHED;
    }

    /** Trakt answered 429: this person's requests for the time being are used up. */
    public boolean isRateLimited() {
        return status == 429;
    }

    /**
     * A token exchange or renewal that failed.
     *
     * <p>Trakt answers a token call it cannot complete with an OAuth error
     * body, and the body is what says whose problem it is:
     *
     * <ul>
     *   <li>{@code invalid_grant}: the code or the refresh token is spent,
     *       revoked or unknown. The user has to connect again.</li>
     *   <li>any other refusal ({@code invalid_client}, {@code invalid_request},
     *       403 for an application Trakt has not approved): this
     *       deployment's registration is wrong. Reconnecting would fail the
     *       same way, so nobody is sent to do it; see
     *       {@link #isApplicationRefused()}.</li>
     *   <li>no answer, 429 or a 5xx: Trakt is having a bad moment, and the
     *       next run tries again.</li>
     * </ul>
     *
     * <p>A 401 with no OAuth body counts as the first: it is how Trakt's
     * earlier API refused a refresh token.
     */
    static TraktException fromTokenCall(RestClientException cause) {
        if (cause instanceof RestClientResponseException answer) {
            int code = answer.getStatusCode().value();
            String body = answer.getResponseBodyAsString();
            String error = field(ERROR, body);
            String description = field(ERROR_DESCRIPTION, body);
            boolean reconnect = "invalid_grant".equals(error) || (error == null && code == 401);
            boolean application = !reconnect && code >= 400 && code < 500 && code != 408 && code != 429;
            String said = error == null ? "" : " (" + error + (description == null ? "" : ": " + description) + ")";
            return new TraktException(
                    "Trakt refused exchanging a token with " + code + said, reconnect, application, code, cause);
        }
        if (cause instanceof ResourceAccessException) {
            return new TraktException("Trakt could not be reached while exchanging a token", false, cause);
        }
        // An answer that arrived and could not be read. Not "unreachable":
        // Trakt may well have issued a pair. Only the kind of failure goes in
        // the message, which is logged and kept with the sync run; the detail
        // (it can quote the answer) stays in the cause.
        return new TraktException("Trakt answered a token call in a form that could not be read ("
                + NestedExceptionUtils.getMostSpecificCause(cause).getClass().getSimpleName() + ")",
                false, cause);
    }

    private static final Pattern ERROR = Pattern.compile("\"error\"\\s*:\\s*\"([^\"]{1,80})\"");
    private static final Pattern ERROR_DESCRIPTION =
            Pattern.compile("\"error_description\"\\s*:\\s*\"([^\"]{1,200})\"");

    /** One string field of Trakt's small error body, or null. For the log, so kept short. */
    private static String field(Pattern pattern, String body) {
        if (body == null) {
            return null;
        }
        Matcher found = pattern.matcher(body);
        return found.find() ? found.group(1).replaceAll("[\\p{Cntrl}]", " ") : null;
    }

    static TraktException from(String what, RestClientException cause) {
        if (cause instanceof RestClientResponseException status) {
            int code = status.getStatusCode().value();
            boolean auth = code == 401 || code == 403;
            return new TraktException(
                    "Trakt refused " + what + " with " + code, auth, code, cause);
        }
        return new TraktException("Trakt could not be reached while " + what, false, cause);
    }
}

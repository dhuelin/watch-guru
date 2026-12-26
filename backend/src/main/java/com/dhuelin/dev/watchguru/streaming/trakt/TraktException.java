package com.dhuelin.dev.watchguru.streaming.trakt;

import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestClientException;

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
    private final int status;

    public TraktException(String message, boolean authFailure) {
        this(message, authFailure, 0, null);
    }

    public TraktException(String message, boolean authFailure, Throwable cause) {
        this(message, authFailure, 0, cause);
    }

    private TraktException(String message, boolean authFailure, int status, Throwable cause) {
        super(message, cause);
        this.authFailure = authFailure;
        this.status = status;
    }

    public boolean isAuthFailure() {
        return authFailure;
    }

    /**
     * Trakt refused because a list is full: free accounts have a capped
     * watchlist, and Trakt answers 420 rather than a 4xx anybody else uses.
     */
    public boolean isLimitReached() {
        return status == LIMIT_REACHED;
    }

    /**
     * A token exchange or renewal that failed. OAuth refuses a code or a
     * refresh token that is spent, revoked or unknown with 400
     * ({@code invalid_grant}), so here that means reconnect, as 401 and 403
     * do. Anything else (no answer, 429, a 5xx) is Trakt having a bad
     * moment: the token is as good as it was, and the next run tries again.
     */
    static TraktException fromTokenCall(RestClientException cause) {
        if (cause instanceof RestClientResponseException status) {
            int code = status.getStatusCode().value();
            boolean refused = code == 400 || code == 401 || code == 403;
            return new TraktException(
                    "Trakt refused exchanging a token with " + code, refused, code, cause);
        }
        return new TraktException("Trakt could not be reached while exchanging a token", false, cause);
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

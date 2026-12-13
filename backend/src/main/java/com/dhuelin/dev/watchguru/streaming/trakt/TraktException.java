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

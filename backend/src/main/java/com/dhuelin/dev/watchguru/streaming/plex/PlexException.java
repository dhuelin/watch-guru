package com.dhuelin.dev.watchguru.streaming.plex;

import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;

/**
 * Anything plex.tv or a Plex server could not do for us.
 *
 * <p>As with Trakt, one distinction is carried because it is the only one that
 * changes what a user is told: a 401 means the sign-in is no longer good and
 * they have to sign in again, while everything else means try later.
 */
public class PlexException extends RuntimeException {

    private final boolean authFailure;

    public PlexException(String message, boolean authFailure) {
        super(message);
        this.authFailure = authFailure;
    }

    public PlexException(String message, boolean authFailure, Throwable cause) {
        super(message, cause);
        this.authFailure = authFailure;
    }

    public boolean isAuthFailure() {
        return authFailure;
    }

    /**
     * @param whose "plex.tv" or "your Plex server". Only plex.tv's 401 means
     *              the sign-in is finished; a server's 401 means this account
     *              is not allowed to read that server's history, which signing
     *              in again would not change
     */
    static PlexException from(String what, boolean fromPlexTv, RestClientException cause) {
        if (cause instanceof HttpStatusCodeException status) {
            int code = status.getStatusCode().value();
            return new PlexException((fromPlexTv ? "plex.tv" : "The Plex server") + " refused "
                    + what + " with " + code, fromPlexTv && code == 401, cause);
        }
        return new PlexException((fromPlexTv ? "plex.tv" : "The Plex server")
                + " could not be reached while " + what, false, cause);
    }
}

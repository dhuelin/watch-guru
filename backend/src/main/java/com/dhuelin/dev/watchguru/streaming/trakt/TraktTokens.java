package com.dhuelin.dev.watchguru.streaming.trakt;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/**
 * What is sealed in the credential store for one Trakt connection.
 *
 * <p>An absolute {@link #expiresAt} rather than the {@code expires_in} Trakt
 * sends: a duration only means something next to the moment it was issued, and
 * that moment is precisely what is lost once a row is written.
 *
 * @param account which Trakt account the tokens are for, as
 *                {@link TraktClient#account} names it: compared when somebody
 *                connects again (#501). Null when Trakt did not say, and for
 *                a connection sealed before this was kept
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TraktTokens(String accessToken, String refreshToken, Instant expiresAt, String account) {

    /**
     * Renews well before the end. Syncs run every couple of hours, so with a
     * margin shorter than that most renewals came after the token had died;
     * and a renewal that Trakt cannot serve just now is no trouble while the
     * token in hand still works for a few hours.
     */
    private static final long RENEW_BEFORE_SECONDS = 6 * 60 * 60;

    /**
     * @param token Trakt's answer. Without {@code expires_in} the token is
     *              taken to need renewing at the next sync: asking once too
     *              often is cheap, trusting a lifetime nobody stated is not.
     */
    public static TraktTokens from(TraktResponses.Token token, String account, Instant now) {
        long lifetime = token.expiresIn() == null ? 0 : Math.max(token.expiresIn(), 0);
        return new TraktTokens(token.accessToken(), token.refreshToken(), now.plusSeconds(lifetime), account);
    }

    public boolean needsRenewal(Instant now) {
        return expiresAt == null || expiresAt.minusSeconds(RENEW_BEFORE_SECONDS).isBefore(now);
    }

    /** Whether Trakt would refuse the access token by now. */
    public boolean isExpired(Instant now) {
        return expiresAt == null || !expiresAt.isAfter(now);
    }

    /** Never the tokens themselves: a record prints every field, and this one ends up in logs. */
    @Override
    public String toString() {
        return "TraktTokens[expiresAt=" + expiresAt + "]";
    }
}

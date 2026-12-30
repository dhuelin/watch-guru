package com.dhuelin.dev.watchguru.streaming.trakt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** When a stored Trakt token is renewed, and until when it is still used. */
class TraktTokensTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    private static TraktTokens lasting(Duration life) {
        return TraktTokens.from(
                new TraktResponses.Token("access", "refresh", life.toSeconds(), null, "public", "bearer"), null, NOW);
    }

    @Test
    @DisplayName("a fresh seven-day token is left alone")
    void freshTokenIsLeftAlone() {
        TraktTokens tokens = lasting(Duration.ofDays(7));

        assertThat(tokens.needsRenewal(NOW)).isFalse();
        assertThat(tokens.needsRenewal(NOW.plus(Duration.ofDays(6)))).isFalse();
    }

    @Test
    @DisplayName("renewal starts hours before the end, while the token still works")
    void renewsHoursBeforeTheEnd() {
        TraktTokens tokens = lasting(Duration.ofDays(7));
        // Syncs are two hours apart: at least two of them fall in this window.
        Instant fiveHoursLeft = NOW.plus(Duration.ofDays(7)).minus(Duration.ofHours(5));

        assertThat(tokens.needsRenewal(fiveHoursLeft)).isTrue();
        assertThat(tokens.isExpired(fiveHoursLeft)).isFalse();
    }

    @Test
    @DisplayName("at its end the token is no use any more")
    void expiresAtItsEnd() {
        TraktTokens tokens = lasting(Duration.ofDays(7));

        assertThat(tokens.isExpired(NOW.plus(Duration.ofDays(7)).minusSeconds(1))).isFalse();
        assertThat(tokens.isExpired(NOW.plus(Duration.ofDays(7)))).isTrue();
    }

    @Test
    @DisplayName("a token nobody gave a lifetime is renewed at the next sync")
    void noLifetimeMeansRenewNext() {
        TraktTokens tokens = TraktTokens.from(
                new TraktResponses.Token("access", "refresh", null, null, null, null), null, NOW);

        assertThat(tokens.expiresAt()).isEqualTo(NOW);
        assertThat(tokens.needsRenewal(NOW)).isTrue();
    }

    @Test
    @DisplayName("printing the tokens shows neither of them")
    void printsNoToken() {
        assertThat(lasting(Duration.ofDays(7)).toString()).doesNotContain("access").doesNotContain("refresh");
    }
}

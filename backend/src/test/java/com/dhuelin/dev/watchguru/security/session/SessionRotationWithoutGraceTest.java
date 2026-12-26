package com.dhuelin.dev.watchguru.security.session;

import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The grace window for a repeated refresh is a setting, and zero turns it off:
 * every repeat is reuse again, as it was before #406.
 */
@SpringBootTest(properties = "watch-guru.auth.session.refresh-grace=0s")
@Testcontainers
@Import(PostgresTestConfig.class)
class SessionRotationWithoutGraceTest {

    @Autowired private SessionService sessions;
    @Autowired private RefreshTokenRepository refreshTokens;
    @Autowired private AppUserRepository users;

    @Test
    @DisplayName("with the grace window off, a repeat right away ends the session")
    void aRepeatIsReuse() {
        String email = "no-grace-" + UUID.randomUUID() + "@example.test";
        AppUser user = new AppUser(email, "No Grace");
        user.setAuthSubject("https://accounts.google.com|" + email);
        user.setAuthIssuer("https://accounts.google.com");
        user.setEmailVerified(true);
        user = users.save(user);

        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session second = sessions.refresh(first.refreshToken());

        assertThatThrownBy(() -> sessions.refresh(first.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
        assertThatThrownBy(() -> sessions.refresh(second.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
        assertThat(refreshTokens.findByTokenHash(SessionService.hash(second.refreshToken())))
                .get()
                .extracting(RefreshToken::getRevokedReason)
                .isEqualTo("reuse_detected");
    }

    @Test
    @DisplayName("a grace window below zero or above five minutes is refused at start-up")
    void aWindowOutOfBoundsIsRefused() {
        // A long window would switch reuse detection off for the token spent
        // last, so it cannot be set by a slip of the keyboard (30d for 30s).
        for (Duration grace : new Duration[] {Duration.ofSeconds(-1), Duration.ofMinutes(5).plusSeconds(1), Duration.ofDays(30)}) {
            assertThatThrownBy(() -> session(grace))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("refresh-grace");
        }
        assertThat(session(Duration.ZERO).refreshGrace()).isZero();
        assertThat(session(Duration.ofMinutes(5)).refreshGrace()).isEqualTo(Duration.ofMinutes(5));
    }

    private static AuthProperties.Session session(Duration grace) {
        return new AuthProperties.Session(
                "secret", "https://watch-guru.test", "watch-guru-api",
                Duration.ofMinutes(15), Duration.ofDays(30), grace);
    }
}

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
    @DisplayName("a grace window below zero is refused at start-up")
    void aNegativeWindowIsRefused() {
        assertThatThrownBy(() -> new AuthProperties.Session(
                "secret", "https://watch-guru.test", "watch-guru-api",
                Duration.ofMinutes(15), Duration.ofDays(30), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("refresh-grace");
    }
}

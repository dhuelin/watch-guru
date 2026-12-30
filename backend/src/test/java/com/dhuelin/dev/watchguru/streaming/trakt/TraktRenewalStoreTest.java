package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.config.PublicUrlProperties;
import com.dhuelin.dev.watchguru.config.TraktProperties;
import com.dhuelin.dev.watchguru.security.credentials.EncryptedCredentialStore;
import com.dhuelin.dev.watchguru.security.oauth.OAuthStateService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Keeping the pair Trakt issues at a renewal. By then the old refresh token is
 * spent, so a write that fails once must not be the end of the connection.
 */
class TraktRenewalStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    private final JsonMapper json = JsonMapper.builder().build();
    private final EncryptedCredentialStore credentials = mock(EncryptedCredentialStore.class);
    private final TraktClient trakt = mock(TraktClient.class);
    private final LinkedStreamingAccount account = mock(LinkedStreamingAccount.class);
    private TraktConnectionService connections;

    @BeforeEach
    void setUp() {
        TraktProperties properties = new TraktProperties("id", "secret", "", "", "",
                "https://api.watch-guru.test/api/v1/streaming/trakt/callback", 100, 20,
                Duration.ofMinutes(10), Duration.ofSeconds(5), Duration.ofSeconds(15), "watchguru://trakt/callback",
                200, Duration.ofSeconds(1), Duration.ofHours(24));
        connections = new TraktConnectionService(
                mock(LinkedStreamingAccountRepository.class), mock(StreamingServiceRepository.class),
                mock(AppUserRepository.class), mock(OAuthStateService.class), credentials, trakt, properties,
                mock(PublicUrlProperties.class), json, Clock.fixed(NOW, ZoneOffset.UTC),
                mock(TraktWatchlistSync.class));

        when(account.getId()).thenReturn(7L);
        when(account.getCredentialRef()).thenReturn("ref-1");
        // One hour left: inside the renewal window, and still usable.
        when(credentials.read("ref-1")).thenReturn(Optional.of(json.writeValueAsString(
                new TraktTokens("access-1", "refresh-1", NOW.plus(Duration.ofHours(1)), "uuid:one"))));
        when(trakt.refresh(eq("refresh-1"), any())).thenReturn(new TraktResponses.Token(
                "access-2", "refresh-2", Duration.ofDays(7).toSeconds(), null, "public", "bearer"));
    }

    @Test
    @DisplayName("a write that fails once is tried again, and the new pair is kept")
    void storesAtTheSecondAttempt() {
        doThrow(new TransientDataAccessResourceException("connection lost"))
                .doNothing()
                .when(credentials).replace(eq("ref-1"), any());

        assertThat(connections.accessTokenFor(account)).contains("access-2");

        verify(credentials, times(2)).replace(eq("ref-1"), any());
        verify(trakt, times(1)).refresh(any(), any());
    }

    @Test
    @DisplayName("a store that stays down is reported, not swallowed")
    void givesUpAfterThreeAttempts() {
        doThrow(new TransientDataAccessResourceException("database down"))
                .when(credentials).replace(eq("ref-1"), any());

        assertThatThrownBy(() -> connections.accessTokenFor(account))
                .isInstanceOf(TransientDataAccessResourceException.class);

        verify(credentials, times(3)).replace(eq("ref-1"), any());
        // Trakt is not asked again: the refresh token it knew is spent.
        verify(trakt, times(1)).refresh(any(), any());
    }

    @Test
    @DisplayName("what is stored is the new pair, with the moment it ends and whose it is")
    void storesTheNewPair() {
        doNothing().when(credentials).replace(eq("ref-1"), any());

        connections.accessTokenFor(account);

        verify(credentials).replace(eq("ref-1"), org.mockito.ArgumentMatchers.argThat(sealed -> {
            TraktTokens kept = json.readValue(sealed, TraktTokens.class);
            return "access-2".equals(kept.accessToken()) && "refresh-2".equals(kept.refreshToken())
                    && NOW.plus(Duration.ofDays(7)).equals(kept.expiresAt())
                    && "uuid:one".equals(kept.account());
        }));
    }
}

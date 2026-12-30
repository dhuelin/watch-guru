package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.config.PlexProperties;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlexActivitySyncTest {

    private static final Instant NOW = Instant.parse("2026-12-10T20:00:00Z");

    private final LinkedStreamingAccountRepository accounts = mock(LinkedStreamingAccountRepository.class);
    private final PlexSyncService sync = mock(PlexSyncService.class);
    private final MutableClock clock = new MutableClock(NOW);
    private LinkedStreamingAccount account;
    private PlexActivitySync activity;

    @BeforeEach
    void setUp() {
        PlexProperties properties = new PlexProperties("client-id", "Watch Guru", "https://plex.tv",
                "https://app.plex.tv/auth", Duration.ofMinutes(15), 100, 20, 200, Duration.ZERO,
                Duration.ofSeconds(4), Duration.ofSeconds(15), false, "watchguru://plex/callback",
                Duration.ofMinutes(30), Duration.ofHours(24));
        account = new LinkedStreamingAccount();
        account.setId(7L);
        account.setStatus(LinkStatus.CONNECTED);
        account.setLastSyncAt(NOW.minus(Duration.ofHours(3)));
        when(accounts.findByUserIdAndStreamingServiceSlug(1L, PlexConnectionService.SLUG))
                .thenReturn(Optional.of(account));
        activity = new PlexActivitySync(accounts, sync, properties, clock);
    }

    @Test
    @DisplayName("opening the app syncs a stale account, then not again for half an hour")
    void syncsOncePerInterval() {
        activity.userActive(1L);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        activity.userActive(1L);
        verify(sync, times(1)).syncSoon(7L);
        verify(accounts, times(1)).findByUserIdAndStreamingServiceSlug(1L, PlexConnectionService.SLUG);

        account.setLastSyncAt(NOW);
        clock.now = NOW.plus(Duration.ofMinutes(31));
        activity.userActive(1L);
        verify(sync, times(2)).syncSoon(7L);
    }

    @Test
    @DisplayName("an account synced a moment ago, by the night run or Sync now, is left alone")
    void skipsFreshAccounts() {
        account.setLastSyncAt(NOW.minus(Duration.ofMinutes(5)));
        activity.userActive(1L);
        verify(sync, never()).syncSoon(anyLong());
    }

    @Test
    @DisplayName("a signed-out or broken lookup never fails the request")
    void neverThrows() {
        when(accounts.findByUserIdAndStreamingServiceSlug(2L, PlexConnectionService.SLUG))
                .thenThrow(new IllegalStateException("database down"));
        activity.userActive(2L);
        activity.userActive(3L);
        verify(sync, never()).syncSoon(anyLong());
    }

    private static final class MutableClock extends Clock {
        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

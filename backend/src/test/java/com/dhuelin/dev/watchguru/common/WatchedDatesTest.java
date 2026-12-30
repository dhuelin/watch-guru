package com.dhuelin.dev.watchguru.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class WatchedDatesTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-30T23:30:00Z"), ZoneOffset.UTC);

    @Test
    @DisplayName("tomorrow by UTC may have begun somewhere, the day after has not")
    void days() {
        assertThat(WatchedDates.stillToCome(LocalDate.of(2026, 12, 31), CLOCK)).isFalse();
        assertThat(WatchedDates.stillToCome(LocalDate.of(2027, 1, 1), CLOCK)).isTrue();
    }

    @Test
    @DisplayName("moments follow the same line, and the furthest ones do not overflow")
    void moments() {
        assertThat(WatchedDates.stillToCome(Instant.parse("2026-12-31T23:59:59Z"), CLOCK)).isFalse();
        assertThat(WatchedDates.stillToCome(Instant.parse("2027-01-01T00:00:00Z"), CLOCK)).isTrue();
        assertThat(WatchedDates.stillToCome(Instant.MAX, CLOCK)).isTrue();
        assertThat(WatchedDates.stillToCome(Instant.MIN, CLOCK)).isFalse();
    }
}

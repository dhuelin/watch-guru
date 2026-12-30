package com.dhuelin.dev.watchguru.common;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/** Which dates a viewing can have. */
public final class WatchedDates {

    private WatchedDates() {
    }

    /**
     * Whether this day has not begun anywhere yet. Tomorrow by UTC does not
     * count: east of Greenwich it may have.
     */
    public static boolean stillToCome(LocalDate day, Clock clock) {
        return day.isAfter(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).plusDays(1));
    }

    /** The same for a moment. Compared as moments: the furthest ones have no date. */
    public static boolean stillToCome(Instant moment, Clock clock) {
        Instant dayAfterTomorrow = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)
                .plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant();
        return !moment.isBefore(dayAfterTomorrow);
    }
}

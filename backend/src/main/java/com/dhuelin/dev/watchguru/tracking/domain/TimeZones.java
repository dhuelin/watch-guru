package com.dhuelin.dev.watchguru.tracking.domain;

import java.time.ZoneId;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Which time zones an account may have: named regions, such as
 * {@code Europe/Zurich}.
 *
 * <p>Not everything {@link ZoneId#of} reads. An offset such as
 * {@code GMT+02:00} is right for half the year at most, and Postgres takes the
 * same text for two hours the other way; and Java's {@code SystemV} names are
 * known to nothing else.
 */
public final class TimeZones {

    // Kept: the JDK builds a new set at each call.
    private static final Set<String> REGIONS = ZoneId.getAvailableZoneIds().stream()
            .filter(id -> !id.startsWith("SystemV/"))
            .collect(Collectors.toUnmodifiableSet());

    private TimeZones() {
    }

    public static boolean isRegion(String id) {
        return id != null && REGIONS.contains(id);
    }

    public static Set<String> regions() {
        return REGIONS;
    }
}

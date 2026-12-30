package com.dhuelin.dev.watchguru.tracking.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** What Postgres is given when its list of time zones is not Java's (#477). */
class DatabaseZonesTest {

    private static final Set<String> NAMES = Set.of("Asia/Kolkata", "Europe/Zurich", "UTC");

    @Test
    @DisplayName("a zone both know keeps its name")
    void known() {
        assertThat(DatabaseZones.nameIn(NAMES, ZoneId.of("Europe/Zurich"))).isEqualTo("Europe/Zurich");
    }

    @Test
    @DisplayName("an old name the database lacks becomes the current one")
    void oldName() {
        assertThat(DatabaseZones.nameIn(NAMES, ZoneId.of("Asia/Calcutta"))).isEqualTo("Asia/Kolkata");
    }

    @Test
    @DisplayName("a zone with no counterpart is UTC, not an error")
    void unknown() {
        assertThat(DatabaseZones.nameIn(NAMES, ZoneId.of("America/New_York"))).isEqualTo("UTC");
    }
}

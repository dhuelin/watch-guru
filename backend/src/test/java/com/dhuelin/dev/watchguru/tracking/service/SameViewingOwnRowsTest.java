package com.dhuelin.dev.watchguru.tracking.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Which references belong to the tracker a file's row came from (#409). */
class SameViewingOwnRowsTest {

    @Test
    @DisplayName("a reference starts with its tracker")
    void tracker() {
        assertThat(SameViewing.ownRows("tvtime:episode:8231")).isEqualTo("tvtime:%");
        assertThat(SameViewing.ownRows("letterboxd:0a1b2c3d4e5f6071")).isEqualTo("letterboxd:%");
        assertThat(SameViewing.ownRows("netflix:Heat@2024-03-09")).isEqualTo("netflix:%");
        assertThat(SameViewing.ownRows("imdb:tt0113277")).isEqualTo("imdb:%");
        assertThat(SameViewing.ownRows("wg:9f8e7d6c5b4a3921")).isEqualTo("wg:%");
    }

    @Test
    @DisplayName("a reference that names no tracker has no rows of its own, and no wildcard gets through")
    void noTracker() {
        assertThat(SameViewing.ownRows(null)).isEmpty();
        assertThat(SameViewing.ownRows("")).isEmpty();
        assertThat(SameViewing.ownRows("Heat (1995)")).isEmpty();
        assertThat(SameViewing.ownRows(":starts with a colon")).isEmpty();
        assertThat(SameViewing.ownRows("%:anything")).isEmpty();
        assertThat(SameViewing.ownRows("tv_time:episode")).isEmpty();
        assertThat(SameViewing.ownRows("TVTIME:episode")).isEmpty();
    }
}

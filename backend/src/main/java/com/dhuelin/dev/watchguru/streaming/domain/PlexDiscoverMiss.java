package com.dhuelin.dev.watchguru.streaming.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * A title a search on Plex found no match for (#307), by its
 * {@code WatchlistKey} code, so it is not searched for again on every run.
 */
@Entity
@Table(name = "plex_discover_miss")
@Getter
@Setter
@NoArgsConstructor
public class PlexDiscoverMiss {

    @Id
    @Column(name = "title_key", length = 32)
    private String titleKey;

    @Column(name = "checked_at", nullable = false)
    private Instant checkedAt;

    public PlexDiscoverMiss(String titleKey, Instant checkedAt) {
        this.titleKey = titleKey;
        this.checkedAt = checkedAt;
    }
}

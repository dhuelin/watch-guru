package com.dhuelin.dev.watchguru.streaming.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Whether one linked account syncs its watchlist with the Watchlist here, and
 * where the last sync left it (#305).
 *
 * <p>{@link #snapshot} is the set of titles both sides agreed on after the
 * last sync ({@code WatchlistKey.encodeAll}); null means never synced, so the
 * next run is a union. The counts and {@link #note} are what the last run did,
 * for the connection screen.
 */
@Entity
@Table(name = "watchlist_sync")
@Getter
@Setter
@NoArgsConstructor
public class WatchlistSync {

    @Id
    @Column(name = "linked_account_id")
    private Long linkedAccountId;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "snapshot", columnDefinition = "text")
    private String snapshot;

    @Column(name = "synced_at")
    private Instant syncedAt;

    @Column(name = "added_here", nullable = false)
    private int addedHere;

    @Column(name = "removed_here", nullable = false)
    private int removedHere;

    @Column(name = "added_there", nullable = false)
    private int addedThere;

    @Column(name = "removed_there", nullable = false)
    private int removedThere;

    @Column(name = "note", columnDefinition = "text")
    private String note;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * A sync reads this row, talks to the provider for seconds, then writes
     * its result. If the switch was turned off or the link disconnected in
     * between, that write fails here instead of quietly turning it back on.
     */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    public WatchlistSync(Long linkedAccountId) {
        this.linkedAccountId = linkedAccountId;
    }

    /** Forgets the last sync, so the next one is a union again. */
    public void reset() {
        snapshot = null;
        syncedAt = null;
        addedHere = 0;
        removedHere = 0;
        addedThere = 0;
        removedThere = 0;
        note = null;
    }

    @PrePersist
    @PreUpdate
    void touch() {
        this.updatedAt = Instant.now();
    }
}

package com.dhuelin.dev.watchguru.streaming.domain;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Which TMDB title a Plex Discover id is (#307), shared by every account: the
 * id is Plex's, not the account's. {@link #tmdbId} null means Plex knows none.
 */
@Entity
@Table(name = "plex_discover_title")
@Getter
@Setter
@NoArgsConstructor
public class PlexDiscoverTitle {

    @Id
    @Column(name = "rating_key", length = 64)
    private String ratingKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "title_type", length = 20)
    private TitleType titleType;

    @Column(name = "tmdb_id")
    private Long tmdbId;

    @Column(name = "checked_at", nullable = false)
    private Instant checkedAt;

    public PlexDiscoverTitle(String ratingKey, TitleType titleType, Long tmdbId, Instant checkedAt) {
        this.ratingKey = ratingKey;
        this.titleType = titleType;
        this.tmdbId = tmdbId;
        this.checkedAt = checkedAt;
    }
}

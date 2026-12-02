package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;
import java.util.List;

/**
 * Freshness windows for locally cached TMDB data.
 *
 * @param detailTtl       how long a cached title detail record is served before refetching
 * @param availabilityTtl how long cached streaming availability is served before refetching
 * @param contentLanguages ISO 639-1 codes, other than the default language,
 *                         that the catalogue's text is translated into. Kept
 *                         to the languages the apps ship: every one is a set
 *                         of rows per title and provider calls to fill them,
 *                         so the server must not accept whatever a client
 *                         sends
 */
@ConfigurationProperties(prefix = "watch-guru.catalog")
public record CatalogProperties(
        Duration detailTtl,
        Duration availabilityTtl,
        List<String> contentLanguages
) {
    @ConstructorBinding
    public CatalogProperties {
        contentLanguages = contentLanguages == null ? List.of() : List.copyOf(contentLanguages);
    }

    /** Without translations; for tests that do not need them. */
    public CatalogProperties(Duration detailTtl, Duration availabilityTtl) {
        this(detailTtl, availabilityTtl, List.of());
    }
}

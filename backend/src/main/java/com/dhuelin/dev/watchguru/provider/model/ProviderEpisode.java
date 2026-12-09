package com.dhuelin.dev.watchguru.provider.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * @param episodeType the provider's own label: "standard", "mid_season" or
 *                    "finale", or null when it gives none
 */
public record ProviderEpisode(
        Long providerId,
        Integer seasonNumber,
        Integer episodeNumber,
        String name,
        String overview,
        LocalDate airDate,
        Integer runtimeMinutes,
        String stillPath,
        BigDecimal voteAverage,
        String episodeType
) {

    public ProviderEpisode(Long providerId, Integer seasonNumber, Integer episodeNumber, String name,
                           String overview, LocalDate airDate, Integer runtimeMinutes, String stillPath,
                           BigDecimal voteAverage) {
        this(providerId, seasonNumber, episodeNumber, name, overview, airDate, runtimeMinutes, stillPath,
                voteAverage, null);
    }
}

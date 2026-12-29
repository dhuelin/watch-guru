package com.dhuelin.dev.watchguru.provider.model;

/**
 * An entry from the provider's catalogue of streaming services for one region.
 *
 * @param displayPriority how prominent the service is in that region, lower
 *                        first; null when the provider gave none
 */
public record ProviderWatchService(
        Long serviceProviderId,
        String name,
        String logoPath,
        Integer displayPriority
) {
}

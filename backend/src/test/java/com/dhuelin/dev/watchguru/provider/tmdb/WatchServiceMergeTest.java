package com.dhuelin.dev.watchguru.provider.tmdb;

import com.dhuelin.dev.watchguru.provider.model.ProviderWatchService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How TMDB's film and series provider lists become one list for a country
 * (#537): the country's own priority, and the better of the two places.
 */
class WatchServiceMergeTest {

    private static TmdbResponses.WatchProvider provider(long id, Integer global, Map<String, Integer> byRegion) {
        return new TmdbResponses.WatchProvider(id, "Service " + id, null, global, byRegion);
    }

    private static TmdbResponses.WatchProviderList list(TmdbResponses.WatchProvider... providers) {
        return new TmdbResponses.WatchProviderList(List.of(providers));
    }

    @Test
    void theCountrysPriorityWinsOverTheGlobalOne() {
        List<ProviderWatchService> merged = TmdbMetadataProvider.mergeWatchServices(
                List.of(list(provider(8, 40, Map.of("DE", 2, "US", 1)))), "DE");

        assertThat(merged).extracting(ProviderWatchService::displayPriority).containsExactly(2);
    }

    @Test
    void withoutAPriorityForTheCountryTheGlobalOneIsUsed() {
        List<ProviderWatchService> merged = TmdbMetadataProvider.mergeWatchServices(
                List.of(list(provider(8, 40, Map.of("US", 1)), provider(9, null, null))), "DE");

        assertThat(merged).extracting(ProviderWatchService::displayPriority).containsExactly(40, null);
    }

    @Test
    void aServiceInBothListsKeepsItsBetterPlace() {
        List<ProviderWatchService> merged = TmdbMetadataProvider.mergeWatchServices(List.of(
                list(provider(8, null, Map.of("DE", 9)), provider(9, null, null)),
                list(provider(8, null, Map.of("DE", 3)), provider(9, null, Map.of("DE", 5)))), "DE");

        assertThat(merged).extracting(ProviderWatchService::serviceProviderId).containsExactly(8L, 9L);
        assertThat(merged).extracting(ProviderWatchService::displayPriority).containsExactly(3, 5);
    }

    @Test
    void aMissingListIsSkipped() {
        List<ProviderWatchService> merged = TmdbMetadataProvider.mergeWatchServices(
                java.util.Arrays.asList(null, list(provider(8, 1, null))), "DE");

        assertThat(merged).hasSize(1);
    }
}

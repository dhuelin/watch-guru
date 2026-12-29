package com.dhuelin.dev.watchguru.streaming;

import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.UpstreamUnavailableException;
import com.dhuelin.dev.watchguru.provider.model.ProviderWatchService;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.service.AvailabilityService;
import com.dhuelin.dev.watchguru.streaming.service.StreamingServicePicker;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Which services a picker offers (#537): the person's own country's, most
 * popular there first, without the same service resold through another store
 * or at an ad-supported price, and the connections last.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class StreamingServicePickerTest {

    // Countries no other test uses, emptied before each test so a rerun on
    // the same database starts from "never fetched".
    private static final String COUNTRY = "XA";
    private static final String OTHER_COUNTRY = "XB";

    @Autowired
    private StreamingServicePicker picker;
    @Autowired
    private AvailabilityService availability;
    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private MetadataProvider provider;

    @BeforeEach
    void forgetCountries() {
        jdbc.update("DELETE FROM streaming_service_region WHERE region IN (?, ?)", COUNTRY, OTHER_COUNTRY);
    }

    private static ProviderWatchService service(String name, Integer priority) {
        return new ProviderWatchService(TestIds.next(), name + " " + TestIds.next(), null, priority);
    }

    private static List<String> names(List<StreamingService> services) {
        return services.stream().map(StreamingService::getName).toList();
    }

    @Test
    @DisplayName("the country's services, most popular first, without channels and ad tiers, connections last")
    void ordersAndTrims() {
        ProviderWatchService second = service("Second", 5);
        ProviderWatchService first = service("First", 1);
        ProviderWatchService unranked = service("Unranked", null);
        ProviderWatchService channel = new ProviderWatchService(
                TestIds.next(), "Picker " + TestIds.next() + " Amazon Channel", null, 2);
        ProviderWatchService adTier = new ProviderWatchService(
                TestIds.next(), "Picker " + TestIds.next() + " with Ads", null, 3);
        ProviderWatchService elsewhere = service("Elsewhere", 1);
        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of(second, first, unranked, channel, adTier));
        when(provider.listWatchServices(OTHER_COUNTRY)).thenReturn(List.of(elsewhere));
        availability.reconcileServices(OTHER_COUNTRY);

        List<String> picked = names(picker.forRegion(COUNTRY));

        assertThat(picked).startsWith(first.name(), second.name(), unranked.name());
        assertThat(picked).doesNotContain(channel.name(), adTier.name(), elsewhere.name());
        // The connections follow the services, so a viewing from Plex can
        // still be filtered by and corrected to.
        assertThat(picked.subList(3, picked.size()))
                .containsExactly("Emby", "Jellyfin", "Plex", "Plex", "Trakt");
    }

    @Test
    @DisplayName("a country is fetched the first time it is asked for, and not again")
    void fetchesANewCountryOnce() {
        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of(service("Once", 1)));

        picker.forRegion(COUNTRY);
        picker.forRegion(COUNTRY);

        verify(provider, times(1)).listWatchServices(COUNTRY);
    }

    @Test
    @DisplayName("a service a country's latest list leaves out leaves its picker")
    void forgetsWhatALaterListDrops() {
        ProviderWatchService stays = service("Stays", 1);
        ProviderWatchService leaves = service("Leaves", 2);
        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of(stays, leaves));
        availability.reconcileServices(COUNTRY);

        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of(stays));
        availability.reconcileServices(COUNTRY);

        assertThat(names(picker.forRegion(COUNTRY))).contains(stays.name()).doesNotContain(leaves.name());
    }

    @Test
    @DisplayName("an empty answer keeps the country's list rather than emptying it")
    void anEmptyAnswerChangesNothing() {
        ProviderWatchService stays = service("Kept", 1);
        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of(stays));
        availability.reconcileServices(COUNTRY);

        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of());
        availability.reconcileServices(COUNTRY);

        assertThat(names(picker.forRegion(COUNTRY))).contains(stays.name());
    }

    @Test
    @DisplayName("with no answer for the country, every known service without the duplicates, never nothing")
    void fallsBackWhenTheProviderIsDown() {
        ProviderWatchService known = service("Known", 1);
        ProviderWatchService channel = new ProviderWatchService(
                TestIds.next(), "Fallback " + TestIds.next() + " Apple TV Channel", null, 2);
        when(provider.listWatchServices(OTHER_COUNTRY)).thenReturn(List.of(known, channel));
        availability.reconcileServices(OTHER_COUNTRY);
        when(provider.listWatchServices(COUNTRY)).thenThrow(new UpstreamUnavailableException("down"));

        List<String> picked = names(picker.forRegion(COUNTRY));

        assertThat(picked).contains(known.name()).doesNotContain(channel.name());
        assertThat(picked.getLast()).isEqualTo("Trakt");
    }
}

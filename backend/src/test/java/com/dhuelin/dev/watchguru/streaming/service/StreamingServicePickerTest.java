package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.UpstreamUnavailableException;
import com.dhuelin.dev.watchguru.provider.model.ProviderWatchService;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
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
    private StreamingServiceRepository services;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private MetadataProvider provider;

    @BeforeEach
    void forgetCountries() {
        jdbc.update("DELETE FROM streaming_service_region WHERE region IN (?, ?)", COUNTRY, OTHER_COUNTRY);
        picker.forgetAttempts();
    }

    private static ProviderWatchService service(String name, Integer priority) {
        return new ProviderWatchService(TestIds.next(), name + " " + TestIds.next(), null, priority);
    }

    private static ProviderWatchService named(String name, Integer priority) {
        return new ProviderWatchService(TestIds.next(), name, null, priority);
    }

    private static List<String> names(List<StreamingService> services) {
        return services.stream().map(StreamingService::getName).toList();
    }

    @Test
    @DisplayName("the country's services, most popular first, without duplicates, connections last")
    void ordersAndTrims() {
        ProviderWatchService second = service("Second", 5);
        ProviderWatchService first = service("First", 1);
        ProviderWatchService unranked = service("Unranked", null);
        String base = "Picker " + TestIds.next();
        ProviderWatchService standalone = named(base + "+", 6);
        ProviderWatchService channel = named(base + " Plus Amazon Channel", 2);
        ProviderWatchService adTier = named("Picker " + TestIds.next() + " with Ads", 3);
        ProviderWatchService elsewhere = service("Elsewhere", 1);
        when(provider.listWatchServices(COUNTRY))
                .thenReturn(List.of(second, first, unranked, standalone, channel, adTier));
        when(provider.listWatchServices(OTHER_COUNTRY)).thenReturn(List.of(elsewhere));
        availability.reconcileServices(OTHER_COUNTRY);

        List<String> picked = names(picker.forRegion(COUNTRY));

        assertThat(picked).startsWith(first.name(), second.name(), standalone.name(), unranked.name());
        assertThat(picked).doesNotContain(channel.name(), adTier.name(), elsewhere.name());
        // The connections follow the services, so a viewing from Plex can
        // still be filtered by and corrected to; Plex once, not twice.
        assertThat(picked.subList(4, picked.size())).containsExactly("Emby", "Jellyfin", "Plex", "Trakt");
    }

    @Test
    @DisplayName("a channel whose service the country does not list itself stays")
    void aChannelWithoutItsServiceStays() {
        ProviderWatchService onlyAsChannel = named("Picker " + TestIds.next() + " Apple TV Channel", 1);
        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of(onlyAsChannel));

        assertThat(names(picker.forRegion(COUNTRY))).contains(onlyAsChannel.name());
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
    @DisplayName("a country that gave nothing is not asked again on the next request")
    void anEmptyCountryIsNotAskedOnEveryRequest() {
        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of());

        picker.forRegion(COUNTRY);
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

        // The country's own rows, not the picker: its fallback lists every
        // service anyway, and would pass whatever happened to the rows.
        assertThat(names(services.findListedIn(COUNTRY))).containsExactly(stays.name());
    }

    @Test
    @DisplayName("with no answer for the country, every known service without the duplicates, never nothing")
    void fallsBackWhenTheProviderIsDown() {
        ProviderWatchService known = service("Known", 0);
        String base = "Fallback " + TestIds.next();
        ProviderWatchService standalone = named(base, 50);
        ProviderWatchService channel = named(base + " Apple TV Channel", 2);
        when(provider.listWatchServices(OTHER_COUNTRY)).thenReturn(List.of(known, standalone, channel));
        availability.reconcileServices(OTHER_COUNTRY);
        when(provider.listWatchServices(COUNTRY)).thenThrow(new UpstreamUnavailableException("down"));

        List<String> picked = names(picker.forRegion(COUNTRY));

        assertThat(picked).contains(known.name(), standalone.name()).doesNotContain(channel.name());
        // Ranked by the best place anywhere, so the head is not just "A".
        assertThat(picked.indexOf(known.name())).isLessThan(picked.indexOf(standalone.name()));
        // The connections only at the end, Plex once.
        assertThat(picked.subList(picked.size() - 4, picked.size()))
                .containsExactly("Emby", "Jellyfin", "Plex", "Trakt");
        assertThat(picked.stream().filter("Plex"::equals)).hasSize(1);
    }

    @Test
    @DisplayName("channel and ad-tier names are read the way TMDB writes them")
    void namesAreReadAsTmdbWritesThem() {
        assertThat(StreamingServicePicker.channelBase("Paramount Plus Amazon Channel")).isEqualTo("Paramount Plus");
        assertThat(StreamingServicePicker.channelBase("AMC Plus Apple TV Channel ")).isEqualTo("AMC Plus");
        assertThat(StreamingServicePicker.channelBase("Starz Roku Premium Channel")).isEqualTo("Starz");
        assertThat(StreamingServicePicker.channelBase("MGM Plus Amazon Channels")).isEqualTo("MGM Plus");
        assertThat(StreamingServicePicker.channelBase("Discovery Channel")).isNull();
        assertThat(StreamingServicePicker.channelBase("Apple TV")).isNull();
        assertThat(StreamingServicePicker.channelBase("Amazon Prime Video")).isNull();
        assertThat(StreamingServicePicker.isAdTier("Netflix Standard with Ads")).isTrue();
        assertThat(StreamingServicePicker.isAdTier("Netflix")).isFalse();
        assertThat(StreamingServicePicker.isAdTier("Netflix basic with Ads")).isTrue();
        assertThat(StreamingServicePicker.isAdTier("Amazon Prime Video with Ads")).isTrue();
        for (String service : List.of("YouTube", "Roku", "Apple TV Plus", "History Channel", "Amazon Video")) {
            assertThat(StreamingServicePicker.channelBase(service)).as(service).isNull();
            assertThat(StreamingServicePicker.isAdTier(service)).as(service).isFalse();
        }
        assertThat(StreamingServicePicker.nameKey("Paramount+"))
                .isEqualTo(StreamingServicePicker.nameKey("Paramount Plus"));
    }

    @Test
    @DisplayName("the history adds the services of the person's own viewings, once and after the country's")
    void theHistoryAddsWhatWasWatchedOn() {
        ProviderWatchService here = service("Here", 1);
        ProviderWatchService abroad = service("Abroad", 1);
        ProviderWatchService channel = named(here.name() + " Amazon Channel", 2);
        ProviderWatchService notWatched = service("Not watched", 3);
        when(provider.listWatchServices(COUNTRY)).thenReturn(List.of(here, channel));
        when(provider.listWatchServices(OTHER_COUNTRY)).thenReturn(List.of(abroad, notWatched));
        availability.reconcileServices(OTHER_COUNTRY);
        availability.reconcileServices(COUNTRY);
        long user = user();
        for (ProviderWatchService watchedOn : List.of(here, abroad, abroad, channel)) {
            watched(user, watchedOn);
        }
        watched(user(), notWatched);

        List<String> picked = names(picker.forHistory(COUNTRY, user));

        assertThat(picked).startsWith(here.name())
                .endsWith(abroad.name(), channel.name())
                .doesNotContain(notWatched.name())
                .doesNotHaveDuplicates();
        // Any other picker stays as it was.
        assertThat(names(picker.forRegion(COUNTRY))).doesNotContain(abroad.name(), channel.name());
    }

    private long user() {
        return users.save(new AppUser("picker-" + TestIds.next() + "@example.com", "Picker")).getId();
    }

    private void watched(long user, ProviderWatchService service) {
        Long title = jdbc.queryForObject("""
                INSERT INTO title (tmdb_id, title_type, primary_title, adult)
                VALUES (?, 'MOVIE', 'Watched somewhere', FALSE) RETURNING id""", Long.class, TestIds.next());
        jdbc.update("""
                INSERT INTO watch_event (user_id, title_id, watched_at, origin, streaming_service_id)
                VALUES (?, ?, now(), 'MANUAL', ?)""",
                user, title, services.findByTmdbProviderId(service.serviceProviderId()).orElseThrow().getId());
    }
}

package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.provider.UpstreamUnavailableException;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.Arrays;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The weekly refresh (#537): every country once, and one failure stops nothing. */
class StreamingServiceReconcileJobTest {

    @Test
    void everyCountryOnceTheDefaultFirstAndAFailureDoesNotStopTheRest() {
        AvailabilityService availability = mock(AvailabilityService.class);
        AppUserRepository users = mock(AppUserRepository.class);
        TmdbProperties tmdb = mock(TmdbProperties.class);
        when(tmdb.defaultRegion()).thenReturn("us");
        when(users.findDistinctRegions()).thenReturn(Arrays.asList("DE", "US", null, "CH"));
        when(availability.reconcileServices("DE")).thenThrow(new UpstreamUnavailableException("down"));

        new StreamingServiceReconcileJob(availability, users, tmdb).run();

        InOrder order = inOrder(availability);
        order.verify(availability).reconcileServices("US");
        order.verify(availability).reconcileServices("DE");
        order.verify(availability).reconcileServices("CH");
        verify(availability, times(3)).reconcileServices(anyString());
    }
}

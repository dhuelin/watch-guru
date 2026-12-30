package com.dhuelin.dev.watchguru.catalog.service;

import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.domain.Limit;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Which followed series get their turn when there are more than a run takes (#450). */
class FollowedSeriesRefreshJobTest {

    private static final Instant NOW = Instant.parse("2027-01-10T02:30:00Z");
    private static final Instant BEFORE = NOW.minus(FollowedSeriesRefreshJob.FRESH_FOR);

    private final TitleRepository titles = mock(TitleRepository.class);
    private final CatalogService catalog = mock(CatalogService.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final FollowedSeriesRefreshJob job = new FollowedSeriesRefreshJob(
            titles, catalog, Clock.fixed(NOW, ZoneOffset.UTC), meters, 4);

    @BeforeEach
    void everySeasonArrives() {
        when(catalog.refreshCurrentSeasons(anyLong())).thenReturn(true);
    }

    private void due(List<Long> onAir, List<Long> longestWaiting) {
        when(titles.findFollowedSeriesOnAirFetchedBefore(BEFORE,
                LocalDate.parse("2026-09-12"), LocalDate.parse("2027-01-24"), Limit.of(3))).thenReturn(onAir);
        when(titles.findFollowedRunningSeriesFetchedBefore(BEFORE, Limit.of(4))).thenReturn(longestWaiting);
    }

    @Test
    @DisplayName("series on the air first, then those waiting longest, each once and no more than a run takes")
    void onAirFirst() {
        due(List.of(10L, 11L, 12L), List.of(1L, 10L, 2L, 3L));
        when(titles.countFollowedRunningSeriesFetchedBefore(BEFORE)).thenReturn(7L);

        assertThat(job.refreshDue()).isEqualTo(4);

        InOrder order = inOrder(catalog);
        for (long id : new long[]{10, 11, 12, 1}) {
            order.verify(catalog).refreshCurrentSeasons(id);
        }
        verifyNoMoreInteractions(catalog);
        assertThat(meters.get("watchguru.catalog.followed.waiting").gauge().value()).isEqualTo(7);
    }

    @Test
    @DisplayName("with nothing on the air the whole run goes to the others, and one that fails costs only itself")
    void theRestFillTheRun() {
        due(List.of(), List.of(1L, 2L, 3L, 4L));
        doThrow(new IllegalStateException("odd series")).when(catalog).refreshCurrentSeasons(2L);
        when(catalog.refreshCurrentSeasons(1L)).thenReturn(false); // a season did not come

        assertThat(job.refreshDue()).isEqualTo(2);
        verify(catalog).refreshCurrentSeasons(3L);
        verify(catalog).refreshCurrentSeasons(4L);
    }
}

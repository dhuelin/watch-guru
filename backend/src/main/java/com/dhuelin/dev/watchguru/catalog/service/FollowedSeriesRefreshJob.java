package com.dhuelin.dev.watchguru.catalog.service;

import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Keeps the episode lists of followed, still-running series current.
 *
 * <p>Titles are otherwise refreshed only when someone opens one and its
 * cached copy is a week old, which is fine for a cast list and wrong for a
 * calendar: a new season announced on Monday would not be on Coming up, or
 * be announced by a push, until somebody happened to open the series. So
 * every followed series that has not ended, and was not refreshed in the
 * last day, is fetched again.
 *
 * <p>One transaction per series, through the catalogue bean's own proxy, so
 * one series TMDB cannot answer for costs only that series. Bounded per run,
 * and twice a day, so that more than one run's worth still gets its turn
 * (#450). Most of a run goes to series on the air now or about to be, where a
 * day late shows; the rest to whatever has waited longest, so that none waits
 * for ever. What is left over is logged and measured
 * ({@code watchguru.catalog.followed.waiting}).
 */
@Component
public class FollowedSeriesRefreshJob {

    private static final Logger log = LoggerFactory.getLogger(FollowedSeriesRefreshJob.class);

    /** Refreshed more recently than this, a series is left alone. */
    static final Duration FRESH_FOR = Duration.ofHours(20);

    /** An episode this soon makes a series one to refresh first. */
    static final int SOON_DAYS = 14;

    private final TitleRepository titles;
    private final CatalogService catalog;
    private final Clock clock;
    private final int maxPerRun;
    private final AtomicLong waiting = new AtomicLong();

    public FollowedSeriesRefreshJob(TitleRepository titles,
                                    CatalogService catalog,
                                    Clock clock,
                                    MeterRegistry meters,
                                    @Value("${watch-guru.catalog.followed-refresh-max:400}") int maxPerRun) {
        this.titles = titles;
        this.catalog = catalog;
        this.clock = clock;
        this.maxPerRun = maxPerRun;
        Gauge.builder("watchguru.catalog.followed.waiting", waiting, AtomicLong::get)
                .description("Followed series still due a refresh after the last run")
                .register(meters);
    }

    @Scheduled(cron = "${watch-guru.catalog.followed-refresh-cron:0 30 2,14 * * *}")
    public void run() {
        refreshDue();
    }

    /** @return how many series were refreshed */
    public int refreshDue() {
        Instant before = clock.instant().minus(FRESH_FOR);
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        Set<Long> due = new LinkedHashSet<>(titles.findFollowedSeriesOnAirFetchedBefore(before,
                today.minusDays(CatalogService.RECENT_SEASON_DAYS), today.plusDays(SOON_DAYS),
                Limit.of(Math.max(1, maxPerRun * 3 / 4))));
        for (Long titleId : titles.findFollowedRunningSeriesFetchedBefore(before, Limit.of(maxPerRun))) {
            if (due.size() >= maxPerRun) {
                break;
            }
            due.add(titleId);
        }
        int refreshed = 0;
        for (Long titleId : due) {
            try {
                if (catalog.refreshCurrentSeasons(titleId)) {
                    refreshed++;
                }
            } catch (RuntimeException e) {
                // TMDB down or one odd series: the rest still get their turn,
                // and this one is among the first of the next run.
                log.warn("Could not refresh series {}: {}", titleId, e.toString());
            }
        }
        if (!due.isEmpty()) {
            log.info("Refreshed {} of {} followed series", refreshed, due.size());
        }
        waiting.set(titles.countFollowedRunningSeriesFetchedBefore(before));
        if (waiting.get() > 0) {
            // Told apart, because only the second says that the runs are too
            // small: a series TMDB no longer has fails in every one of them.
            int failed = due.size() - refreshed;
            log.warn("{} followed series are still due a refresh: {} failed, {} did not fit the run",
                    waiting.get(), failed, Math.max(0, waiting.get() - failed));
        }
        return refreshed;
    }
}

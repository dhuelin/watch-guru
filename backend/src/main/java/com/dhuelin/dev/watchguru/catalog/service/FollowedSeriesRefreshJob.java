package com.dhuelin.dev.watchguru.catalog.service;

import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Keeps the episode lists of followed, still-running series current.
 *
 * <p>Titles are otherwise refreshed only when someone opens one and its
 * cached copy is a week old, which is fine for a cast list and wrong for a
 * calendar: a new season announced on Monday would not be on Coming up, or
 * be announced by a push, until somebody happened to open the series. So
 * once a night every followed series that has not ended, and was not
 * refreshed in the last day, is fetched again.
 *
 * <p>One transaction per series, through the catalogue bean's own proxy, so
 * one series TMDB cannot answer for costs only that series. Bounded per run;
 * the least recently refreshed go first, so whatever is left over is first
 * the next night.
 */
@Component
public class FollowedSeriesRefreshJob {

    private static final Logger log = LoggerFactory.getLogger(FollowedSeriesRefreshJob.class);

    /** Refreshed more recently than this, a series is left alone. */
    static final Duration FRESH_FOR = Duration.ofHours(20);

    private final TitleRepository titles;
    private final CatalogService catalog;
    private final Clock clock;
    private final int maxPerRun;

    public FollowedSeriesRefreshJob(TitleRepository titles,
                                    CatalogService catalog,
                                    Clock clock,
                                    @Value("${watch-guru.catalog.followed-refresh-max:400}") int maxPerRun) {
        this.titles = titles;
        this.catalog = catalog;
        this.clock = clock;
        this.maxPerRun = maxPerRun;
    }

    @Scheduled(cron = "${watch-guru.catalog.followed-refresh-cron:0 30 2 * * *}")
    public void run() {
        refreshDue();
    }

    /** @return how many series were refreshed */
    public int refreshDue() {
        List<Long> due = titles.findFollowedRunningSeriesFetchedBefore(
                clock.instant().minus(FRESH_FOR), Limit.of(maxPerRun));
        int refreshed = 0;
        for (Long titleId : due) {
            try {
                catalog.refreshCurrentSeasons(titleId);
                refreshed++;
            } catch (RuntimeException e) {
                // TMDB down or one odd series: the rest still get their turn,
                // and this one is first in line tomorrow.
                log.warn("Could not refresh series {}: {}", titleId, e.toString());
            }
        }
        if (!due.isEmpty()) {
            log.info("Refreshed {} of {} followed series", refreshed, due.size());
        }
        return refreshed;
    }
}

package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Deletes old records of syncs (#479).
 *
 * <p>One is written for every run of every link and every delivery of a media
 * server: thousands a year for one person, of which the app shows the last
 * ten. The newest ones of a link stay however old they are, so a link that
 * has not synced for months still says when it last did.
 */
@Component
public class SyncRunCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(SyncRunCleanupJob.class);

    static final Duration KEPT = Duration.ofDays(30);
    static final int KEPT_PER_LINK = 20;

    private final SyncRunRepository runs;
    private final Clock clock;

    public SyncRunCleanupJob(SyncRunRepository runs, Clock clock) {
        this.runs = runs;
        this.clock = clock;
    }

    @Scheduled(cron = "${watch-guru.streaming.run-cleanup-cron:0 35 4 * * *}")
    public int run() {
        int deleted = runs.deleteOld(clock.instant().minus(KEPT), KEPT_PER_LINK);
        if (deleted > 0) {
            log.info("Deleted {} sync run(s) older than {} days", deleted, KEPT.toDays());
        }
        return deleted;
    }
}

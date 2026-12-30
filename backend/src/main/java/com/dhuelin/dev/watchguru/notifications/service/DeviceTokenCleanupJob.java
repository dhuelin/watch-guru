package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.notifications.repository.DeviceTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;

/**
 * Forgets devices the app has not been opened on for a long time (#478).
 *
 * <p>Every launch registers the device again, so one not seen since then is an
 * install that is gone, mostly. Nine months and not a few weeks: a notice that
 * a series is back is worth most to somebody who has not opened the app since
 * its last season, and an install the push service itself knows to be gone is
 * dropped at the next notice anyway.
 */
@Component
public class DeviceTokenCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(DeviceTokenCleanupJob.class);

    static final Duration KEPT = Duration.ofDays(270);

    private final DeviceTokenRepository devices;
    private final Clock clock;

    public DeviceTokenCleanupJob(DeviceTokenRepository devices, Clock clock) {
        this.devices = devices;
        this.clock = clock;
    }

    @Scheduled(cron = "${watch-guru.notifications.device-cleanup-cron:0 25 4 * * *}")
    @Transactional
    public int run() {
        int deleted = devices.deleteNotSeenSince(clock.instant().minus(KEPT));
        if (deleted > 0) {
            log.info("Deleted {} device(s) not seen for {} days", deleted, KEPT.toDays());
        }
        return deleted;
    }
}

package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Refreshes the streaming-service table from the provider on a schedule.
 *
 * <p>This used to be an endpoint any signed-in user could call, with any
 * region, as often as they liked. The table is shared by everyone and every
 * call spends TMDB requests, so it is now the server's job and nobody else's.
 *
 * <p>Weekly, for the provider's default region and every country a user is
 * in (#537), since the pickers offer the services of the user's own country:
 * the catalogue of services barely moves, and a missed run costs nothing but
 * a list that is a week old. Two provider requests per country.
 */
@Component
public class StreamingServiceReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(StreamingServiceReconcileJob.class);

    private final AvailabilityService availability;
    private final AppUserRepository users;
    private final TmdbProperties tmdbProperties;

    public StreamingServiceReconcileJob(AvailabilityService availability,
                                        AppUserRepository users,
                                        TmdbProperties tmdbProperties) {
        this.availability = availability;
        this.users = users;
        this.tmdbProperties = tmdbProperties;
    }

    @Scheduled(cron = "${watch-guru.streaming.reconcile-cron:0 40 3 * * MON}")
    public void run() {
        // Each country once, the default among them: it is usually also a
        // country users are in.
        Set<String> regions = new LinkedHashSet<>();
        regions.add(tmdbProperties.defaultRegion().toUpperCase(Locale.ROOT));
        for (String region : users.findDistinctRegions()) {
            if (region != null && !region.isBlank()) {
                regions.add(region.toUpperCase(Locale.ROOT));
            }
        }
        regions.forEach(this::reconcile);
    }

    private void reconcile(String region) {
        try {
            availability.reconcileServices(region);
        } catch (RuntimeException e) {
            // Includes a provider that is not configured at all. Nothing
            // depends on this run succeeding, so it is logged, not thrown,
            // and one country failing does not stop the next.
            log.warn("Streaming-service reconcile failed for {}: {}", region, e.toString());
        }
    }
}

package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.config.PlexProperties;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Syncs a Plex account when its owner is using the app (#187).
 *
 * <p>Instead of reading every signed-in account every fifteen minutes, day and
 * night, whether anybody looks or not: the moment a fresh sync is worth
 * having is when somebody opens the app, so that is when it happens, at most
 * once per {@link PlexProperties#activitySyncInterval()}. The nightly
 * {@link PlexSyncJob} catches up whoever did not open it.
 *
 * <p>Asked on every Up Next load, which the app repeats every two minutes in
 * the foreground, so a user is looked at in the database at most once per
 * interval; in between the answer comes from memory.
 */
@Component
public class PlexActivitySync {

    private static final Logger log = LoggerFactory.getLogger(PlexActivitySync.class);

    private final LinkedStreamingAccountRepository accounts;
    private final PlexSyncService sync;
    private final PlexProperties properties;
    private final Clock clock;

    /** When each user may next be looked at. */
    private final Map<Long, Instant> notBefore = new ConcurrentHashMap<>();

    public PlexActivitySync(LinkedStreamingAccountRepository accounts, PlexSyncService sync,
                            PlexProperties properties, Clock clock) {
        this.accounts = accounts;
        this.sync = sync;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Starts a background sync if the user's Plex account has not synced for
     * a while. Never throws, and the sync itself runs in the background: at
     * most once per interval this costs the request a lookup and the insert
     * of the run record.
     */
    public void userActive(Long userId) {
        Instant now = clock.instant();
        Instant due = now.plus(properties.activitySyncInterval());
        // Atomic, so two Up Next loads at once look the user up only once.
        if (notBefore.compute(userId, (id, next) -> next != null && now.isBefore(next) ? next : due) != due) {
            return;
        }
        // Entries only matter until they expire; dropping the expired ones
        // keeps the map at the size of the users active in one interval.
        if (notBefore.size() > 1_000) {
            notBefore.values().removeIf(at -> at.isBefore(now));
        }
        try {
            accounts.findByUserIdAndStreamingServiceSlug(userId, PlexConnectionService.SLUG)
                    .filter(LinkedStreamingAccount::isSyncable)
                    .filter(account -> account.getLastSyncAt() == null || account.getLastSyncAt()
                            .isBefore(now.minus(properties.activitySyncInterval())))
                    .ifPresent(account -> sync.syncSoon(account.getId()));
        } catch (RuntimeException e) {
            log.warn("Could not start a Plex sync for user {}: {}", userId, e.toString());
        }
    }
}

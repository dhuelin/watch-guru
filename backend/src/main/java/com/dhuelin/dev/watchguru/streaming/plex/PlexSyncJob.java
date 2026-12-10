package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Reads every signed-in Plex account once a night.
 *
 * <p>Only a safety net (#187). An account is synced when its owner opens the
 * app ({@link PlexActivitySync}), which is when the episode just finished
 * should be ticked off; reading every account every fifteen minutes around
 * the clock cost calls to every server and the metadata provider for nobody.
 * This run catches up whoever did not open the app that day.
 */
@Component
public class PlexSyncJob {

    private static final Logger log = LoggerFactory.getLogger(PlexSyncJob.class);

    private final LinkedStreamingAccountRepository accounts;
    private final PlexSyncService sync;

    public PlexSyncJob(LinkedStreamingAccountRepository accounts, PlexSyncService sync) {
        this.accounts = accounts;
        this.sync = sync;
    }

    @Scheduled(cron = "${watch-guru.plex.cron:0 40 4 * * *}")
    public void run() {
        syncAll();
    }

    /** @return how many viewings were recorded across every connection */
    public int syncAll() {
        List<LinkedStreamingAccount> connected = accounts.findSyncable(
                PlexConnectionService.SLUG, List.of(LinkStatus.CONNECTED, LinkStatus.ERROR));
        int imported = 0;
        for (LinkedStreamingAccount account : connected) {
            try {
                imported += sync.sync(account).map(PlexSyncService.Result::imported).orElse(0);
            } catch (RuntimeException e) {
                // One account's failure must not cost everybody else theirs.
                log.warn("Plex sync failed for link {}: {}", account.getId(), e.toString());
            }
        }
        if (imported > 0) {
            log.info("Plex sync recorded {} viewing(s) across {} connection(s)", imported, connected.size());
        }
        return imported;
    }
}

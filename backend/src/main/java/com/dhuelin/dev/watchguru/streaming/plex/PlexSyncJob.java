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
 * Reads every signed-in Plex account on a schedule.
 *
 * <p>Every fifteen minutes, more often than Trakt's two hours. A Plex sign-in
 * stands in for a webhook, which is instant, and the point of connecting Plex
 * is that the episode you just finished is ticked off when you pick up your
 * phone. Each run is one call to plex.tv and one small request per server,
 * filtered to what is new.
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

    @Scheduled(cron = "${watch-guru.plex.cron:0 */15 * * * *}")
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

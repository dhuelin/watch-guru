package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.common.DatabaseTrouble;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.config.PlexProperties;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportMatcher;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.SyncRun;
import com.dhuelin.dev.watchguru.streaming.domain.SyncStatus;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads what somebody watched on their own Plex servers and records it here.
 *
 * <p>The account's token lists the servers it owns at plex.tv; each is then
 * asked for the owner's own history since the last run. Only owned servers,
 * because a server shared by a friend does not let a guest read its history --
 * and only the owner's account on each, so a Plex Home housemate's evening
 * stays theirs.
 *
 * <p>Not transactional as a whole, for the reason {@code TraktSyncService}
 * gives: each write runs in its own transaction, and a duplicate ends in a
 * unique-index violation that must not take the sync-run record down with it.
 */
@Service
public class PlexSyncService {

    private static final Logger log = LoggerFactory.getLogger(PlexSyncService.class);

    /**
     * Metadata-provider lookups one round may spend, across every server and
     * page. A first sync of years of viewing names hundreds of titles the
     * catalogue has never held; when the budget runs out, reading that server
     * stops just before the first title it could not look up, and the next
     * round starts there after a pause. A long history thus fills in within
     * one run, without gaps.
     */
    private static final int PROVIDER_LOOKUPS_PER_ROUND = 25;

    private static final String EXPIRED = "sync.plex.expired";

    /**
     * Where a server's history waits for the catalogue provider.
     *
     * <p>Stored beside the servers in the cursor, as {@code "~server@at":since}.
     * No server's identifier starts with a tilde.
     *
     * @param at    when the viewing it stopped at was watched, in epoch seconds
     * @param since when it first stopped there, or {@link #OVER}
     */
    private record Held(long at, long since) {
        static final long OVER = 0;
        static final String MARK = "~";
    }

    private static final TypeReference<LinkedHashMap<String, Long>> CURSORS = new TypeReference<>() {
    };

    private final LinkedStreamingAccountRepository accounts;
    private final SyncRunRepository syncRuns;
    private final PlexConnectionService connections;
    private final PlexClient plex;
    private final ImportMatcher matcher;
    private final StreamingWatchWriter writer;
    private final PlexProperties properties;
    private final JsonMapper json;
    private final Clock clock;
    private final PlexWatchlistSync watchlistSync;

    /** Accounts with a run under way in this process. */
    private final Set<Long> running = ConcurrentHashMap.newKeySet();
    /** Accounts whose full sync was asked for while another run was going. */
    private final Set<Long> fullWanted = ConcurrentHashMap.newKeySet();
    /** Accounts with one more ordinary run asked for while another was going. */
    private final Set<Long> wanted = ConcurrentHashMap.newKeySet();

    public PlexSyncService(LinkedStreamingAccountRepository accounts,
                           SyncRunRepository syncRuns,
                           PlexConnectionService connections,
                           PlexClient plex,
                           ImportMatcher matcher,
                           StreamingWatchWriter writer,
                           PlexProperties properties,
                           JsonMapper json,
                           Clock clock,
                           PlexWatchlistSync watchlistSync) {
        this.accounts = accounts;
        this.syncRuns = syncRuns;
        this.connections = connections;
        this.plex = plex;
        this.matcher = matcher;
        this.writer = writer;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
        this.watchlistSync = watchlistSync;
    }

    /**
     * A sync in the background, without holding up the request.
     *
     * <p>A first sync of years of viewing takes minutes, far longer than a
     * request may wait; the app reloads the status and shows the run's
     * progress instead. Reloaded by id because the caller's entity belongs to
     * a finished transaction.
     *
     * @return false when this account is already syncing, which is not an
     *         error: the run in progress is what the caller wanted
     */
    public boolean syncSoon(Long accountId) {
        return syncSoon(accountId, false);
    }

    /**
     * As above, optionally re-reading the whole history.
     *
     * @param full read every server from the very first viewing rather than
     *             from the cursor, to fill in anything an earlier sync missed.
     *             Episodes and films already watched are left as they are, so
     *             nothing becomes a rewatch and nothing is unwatched (#187)
     */
    public boolean syncSoon(Long accountId, boolean full) {
        LinkedStreamingAccount account = accounts.findWithUserAndServiceById(accountId).orElse(null);
        if (account == null || !account.isSyncable()) {
            return false;
        }
        if (!running.add(accountId)) {
            if (full) {
                // Say, an ordinary sync the app started on opening: the full
                // one the person asked for follows it rather than being lost.
                fullWanted.add(accountId);
            }
            return false;
        }
        // The run is on record before this returns, so the app's next look
        // at the status already finds it running and follows its progress.
        SyncRun run;
        try {
            run = syncRuns.save(new SyncRun(account));
        } catch (RuntimeException e) {
            running.remove(accountId);
            throw e;
        }
        Thread.ofVirtual().name("plex-sync-" + accountId).start(() -> {
            try {
                syncAlone(account, run, full);
            } catch (RuntimeException e) {
                log.warn("Plex sync failed for link {}: {}", accountId, e.toString());
                closeIfOpen(run);
            } finally {
                running.remove(accountId);
                startWantedFullSync(accountId);
            }
        });
        return true;
    }


    /**
     * A sync in the background now, or, when one is going, one more right
     * after it: Sync now and the Watchlist switch need a run that starts
     * after the request, since the one going may have read the Watchlist
     * already (#307). Two requests during one run make one more run.
     */
    public void syncSoonOrAfter(Long accountId) {
        if (syncSoon(accountId)) {
            return;
        }
        // Busy, or not syncable (then the queued run finds that and stops).
        wanted.add(accountId);
        // The run going lets go and then looks for a request; this asks and
        // then looks for a run. Whichever order they happen in, one of the
        // two starts it, and only one can take it.
        if (!running.contains(accountId)) {
            startWantedFullSync(accountId);
        }
    }

    /** Whether a sync is running for the link right now (in this process). */
    public boolean isRunning(Long accountId) {
        return running.contains(accountId);
    }

    /** Starts the run asked for while another was going, if one was: a full one first. */
    private void startWantedFullSync(Long accountId) {
        boolean full = fullWanted.remove(accountId);
        if (full) {
            // A full run is an ordinary one and more.
            wanted.remove(accountId);
        } else if (!wanted.remove(accountId)) {
            return;
        }
        try {
            // False only when another run started first, after the request:
            // that one serves it.
            syncSoon(accountId, full);
        } catch (RuntimeException e) {
            log.warn("Could not start the queued Plex sync for link {}: {}", accountId, e.toString());
        }
    }

    /**
     * Closes runs a stopped process left open. A run is only ever in the
     * memory of the process that started it, so at start-up none can still
     * be going, and one marked so would say "in progress" for ever.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void closeInterruptedRuns() {
        String note = Words.kept(() -> Words.say("sync.interrupted"));
        int closed = syncRuns.closeInterrupted(clock.instant(), Words.inEnglish(note), note);
        if (closed > 0) {
            log.info("Closed {} sync run(s) interrupted by a restart", closed);
        }
    }

    /** Whether the link's sign-in has stopped working, so the app offers it again. */
    public static boolean signInExpired(LinkedStreamingAccount account) {
        return account.getStatus() == LinkStatus.ERROR && account.lastSyncSaid(EXPIRED);
    }

    /** What one run did. */
    public record Result(int imported, int skipped, int failed, List<String> problems) {
    }

    /**
     * Reads everything watched since each server's cursor, to the end.
     *
     * <p>One run for one account at a time: the first sync after signing in,
     * "Sync now" and the schedule used to overlap, and the loser of the two
     * saves ended in an error that left its run "in progress" for good.
     *
     * @return what the run did, or empty when the account cannot be synced at
     *         all (the reason is then on the link) or is syncing already
     */
    public Optional<Result> sync(LinkedStreamingAccount given) {
        return sync(given, false);
    }

    /** As above, optionally from the start; see {@link #syncSoon(Long, boolean)}. */
    public Optional<Result> sync(LinkedStreamingAccount given, boolean full) {
        if (!running.add(given.getId())) {
            return Optional.empty();
        }
        try {
            // Read afresh: the schedule loads every account before syncing
            // the first, and one run can now take minutes.
            LinkedStreamingAccount account = accounts.findWithUserAndServiceById(given.getId()).orElse(null);
            if (account == null || !account.isSyncable()) {
                return Optional.empty();
            }
            return syncAlone(account, null, full);
        } finally {
            running.remove(given.getId());
            startWantedFullSync(given.getId());
        }
    }

    /**
     * @param started the run already on record when the sync was asked for
     *                in the background, or null to start one here
     * @param full    whether to read from the start; see {@link #syncSoon(Long, boolean)}
     */
    private Optional<Result> syncAlone(LinkedStreamingAccount account, SyncRun started, boolean full) {
        // Kept, because whoever reads what this says has a language and this has none.
        return Words.kept(() -> run(account, started, full));
    }

    private Optional<Result> run(LinkedStreamingAccount account, SyncRun started, boolean full) {
        String token = connections.tokenFor(account).orElse(null);
        if (token == null) {
            markBroken(account, Words.say(EXPIRED), started);
            watchlistSync.noteFailure(account);
            return Optional.empty();
        }

        List<PlexResponses.Resource> servers;
        try {
            servers = plex.resources(token).stream()
                    .filter(PlexResponses.Resource::isOwnedServer)
                    .toList();
        } catch (PlexException e) {
            markBroken(account, Words.say(e.isAuthFailure() ? EXPIRED : "sync.plex.unreachable"), started);
            watchlistSync.noteFailure(account);
            log.warn("Plex sync could not list servers for link {}: {}", account.getId(), e.toString());
            return Optional.empty();
        }
        if (servers.isEmpty()) {
            markBroken(account, Words.say("sync.plex.no_server"), started);
            // No history to read, but the Watchlist is the account's, not a server's.
            watchlistSync.sync(account, token);
            return Optional.empty();
        }

        SyncRun run = started != null ? started : syncRuns.save(new SyncRun(account));
        Map<String, Long> stored = cursorsOf(account);
        Tally tally = new Tally(run, full, stored, takeHeld(stored));
        // A full sync reads from nothing, but never stores a cursor older than
        // the one it found: a full sync cut short must not send the next
        // ordinary one back over years of history.
        Map<String, Long> cursors = full ? new LinkedHashMap<>() : stored;
        try {
            List<String> unreachable = readAll(account, servers, token, cursors, tally);
            Result result = finish(account, servers, cursors, tally, unreachable);
            // After the history, so whatever was watched on Plex is already
            // Watching or Watched here when the watchlists are compared (#307).
            watchlistSync.sync(account, token);
            return Optional.of(result);
        } catch (RuntimeException e) {
            // Whatever went wrong, the run does not stay "in progress", and
            // what was read so far is not read again.
            log.warn("Plex sync stopped for link {}: {}", account.getId(), e.toString());
            watchlistSync.noteFailure(account);
            try {
                SyncRun stopped = tally.run;
                stopped.setItemsImported(tally.imported);
                stopped.setItemsSkipped(tally.skipped);
                stopped.setItemsFailed(tally.failed);
                stopped.fail(Words.say("sync.stopped"));
                syncRuns.save(stopped);
                saveCursors(account.getId(), tally.keep(cursors));
                accounts.findById(account.getId()).ifPresent(current -> {
                    current.setLastSyncAt(clock.instant());
                    current.setLastSyncError(Words.say("sync.stopped"));
                    accounts.save(current);
                });
            } catch (RuntimeException cleanup) {
                // The database is likely what failed. The start-up clean-up
                // closes the run if nothing else can.
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    /**
     * Reads every server in rounds until each has nothing more to give.
     *
     * <p>A round stops reading a server at its page limit or when the lookup
     * budget is spent, with the cursor just before what it did not reach.
     * The next round starts from there with a fresh budget, after a pause, so
     * a long history arrives in one run without a gap and without one
     * unbroken burst of lookups.
     *
     * @return the names of the servers that could not be reached at all
     */
    private List<String> readAll(LinkedStreamingAccount account, List<PlexResponses.Resource> servers,
                                 String token, Map<String, Long> cursors, Tally tally) {
        Set<String> unreachable = new LinkedHashSet<>();
        Set<String> done = new HashSet<>();
        for (int round = 0; round < properties.maxRounds(); round++) {
            tally.lookupsLeft = PROVIDER_LOOKUPS_PER_ROUND;
            boolean more = false;
            for (PlexResponses.Resource server : servers) {
                String key = keyOf(server);
                if (done.contains(key) || unreachable.contains(nameOf(server))) {
                    continue;
                }
                String serverToken = server.accessToken() != null ? server.accessToken() : token;
                Read read = readServer(account, server, serverToken, cursors, tally, round == 0);
                if (read == Read.UNREACHABLE) {
                    unreachable.add(nameOf(server));
                } else if (read == Read.MORE) {
                    more = true;
                } else {
                    // Read to its end, or waiting for the catalogue provider,
                    // which the next run asks again.
                    done.add(key);
                }
            }
            boolean stillWanted = saveCursors(account.getId(), tally.keep(cursors));
            tally.more = more;
            if (!more || !stillWanted) {
                break;
            }
            pause();
        }
        return new ArrayList<>(unreachable);
    }

    private Result finish(LinkedStreamingAccount account, List<PlexResponses.Resource> servers,
                          Map<String, Long> cursors, Tally tally, List<String> unreachable) {
        SyncRun run = tally.run;
        run.setItemsImported(tally.imported);
        run.setItemsSkipped(tally.skipped);
        run.setItemsFailed(tally.failed);
        if (run.getItemsTotal() != null && !tally.more && tally.waitingFor == null) {
            run.setItemsProcessed(Math.max(run.getItemsProcessed(), run.getItemsTotal()));
        }

        List<String> messages = new ArrayList<>();
        if (!unreachable.isEmpty()) {
            messages.add(Words.say("sync.plex.server_unreachable", String.join(", ", unreachable)));
        }
        if (tally.more) {
            // A full run's place in the old history is not kept: the stored
            // cursor is the newest point, which is where an ordinary sync goes on.
            messages.add(Words.say(tally.full ? "sync.plex.more_full" : "sync.more"));
        }
        if (tally.waitingFor != null) {
            messages.add(Words.say("sync.catalogue_unreachable", tally.waitingFor));
        }
        if (!tally.problems.isEmpty()) {
            messages.add(Words.say("sync.unmatched", tally.failed, String.join(", ", tally.problems)));
        }
        String error = messages.isEmpty() ? null : String.join(" ", messages);

        if (unreachable.size() == servers.size()) {
            run.fail(error);
        } else {
            run.setErrorMessage(error);
            run.finish();
        }
        syncRuns.save(run);

        // Reloaded, because the link may have changed while the run was
        // reading (a new sign-in, a disconnect); the run writes only its own
        // fields onto whatever is current.
        accounts.findById(account.getId()).ifPresent(current -> {
            current.setLastSyncCursor(write(tally.keep(cursors)));
            current.setLastSyncAt(clock.instant());
            if (current.getStatus() != LinkStatus.DISCONNECTED) {
                current.setLastSyncError(error);
                current.setStatus(unreachable.size() == servers.size() ? LinkStatus.ERROR : LinkStatus.CONNECTED);
            }
            accounts.save(current);
        });
        return new Result(tally.imported, tally.skipped, tally.failed, List.copyOf(tally.problems));
    }

    private final class Tally {
        SyncRun run;
        int imported;
        int skipped;
        int failed;
        int processed;
        Integer total;
        int lookupsLeft = PROVIDER_LOOKUPS_PER_ROUND;
        boolean more;
        /** Distinct titles, so a series with forty unknown episodes is named once. */
        final Set<String> problems = new LinkedHashSet<>();
        /** Library ids already asked for, by the item's key on its server. */
        final Map<String, PlexResponses.ExternalIds> ids = new HashMap<>();

        /** Whether this run re-reads everything, filling gaps only. */
        final boolean full;
        /** The cursors the run started from, which it never moves back. */
        final Map<String, Long> stored;

        /** Where each server's history waits for the catalogue provider, or gave up last. */
        final Map<String, Held> held;
        /** Servers where a wait ran out in this run. */
        final Set<String> gaveUp = new HashSet<>();
        /** The title a server's history stopped at in this run, by name, for the message. */
        String waitingFor;

        Tally(SyncRun run, boolean full, Map<String, Long> stored, Map<String, Held> held) {
            this.held = held;
            this.run = run;
            this.full = full;
            this.stored = Map.copyOf(stored);
        }

        /** The cursors to store: the later of where the run is and where it started. */
        Map<String, Long> keep(Map<String, Long> cursors) {
            Map<String, Long> kept = new LinkedHashMap<>(stored);
            cursors.forEach((key, value) -> kept.merge(key, value, Math::max));
            held.forEach((key, place) -> {
                // Only while the history stands there: read on, it is over.
                if (Long.valueOf(place.at()).equals(kept.get(key))) {
                    kept.put(Held.MARK + key + "@" + place.at(), place.since());
                }
            });
            return kept;
        }

        /**
         * Whether to stop at a viewing whose title the provider could not be
         * asked about, instead of passing over it for good (#501).
         *
         * <p>For {@code catalogue-wait}, from when that server's history
         * first stopped there. After that it is given up as not matched, and
         * so is every other one in the same run: a series the provider
         * always fails on holds the history up once, not once an episode.
         * Anywhere else in the history the wait starts anew.
         *
         * <p>Not for a viewing an earlier run got past already, which a full
         * sync reads again: waiting there would keep the rest from it. Nor
         * for the one given up last, which every run reads again while it is
         * the newest.
         */
        boolean waitAt(String serverKey, PlexResponses.HistoryItem item, String title) {
            long at = item.viewedAt();
            Long reached = stored.get(serverKey);
            if (reached != null && at < reached) {
                return false;
            }
            if (gaveUp.contains(serverKey)) {
                held.put(serverKey, new Held(at, Held.OVER));
                return false;
            }
            long now = clock.instant().getEpochSecond();
            Held here = held.get(serverKey);
            if (here == null || here.at() != at) {
                here = new Held(at, now);
                held.put(serverKey, here);
            }
            if (here.since() == Held.OVER) {
                return false;
            }
            if (now - here.since() >= properties.catalogueWait().toSeconds()) {
                gaveUp.add(serverKey);
                held.put(serverKey, new Held(at, Held.OVER));
                return false;
            }
            waitingFor = title;
            return true;
        }

        /**
         * A server's history was read to its end without stopping, so
         * whatever it waited for has been answered or given up. The clock
         * must not run on: the newest viewing is read again by every sync,
         * and an outage weeks later would find its day long used up.
         */
        void waitOver(String serverKey) {
            held.computeIfPresent(serverKey, (key, place) -> new Held(place.at(), Held.OVER));
        }

        /** Undoes what a read that broke off had decided about a server's wait. */
        void backTo(String serverKey, Held place, boolean hadGivenUp) {
            if (place == null) {
                held.remove(serverKey);
            } else {
                held.put(serverKey, place);
            }
            if (!hadGivenUp) {
                gaveUp.remove(serverKey);
            }
        }

        void countTotal(Integer more) {
            if (more != null && more > 0) {
                total = (total == null ? 0 : total) + more;
            }
        }

        /** Writes how far the run has got, for the app's progress bar. */
        void saveProgress() {
            run.setItemsImported(imported);
            run.setItemsSkipped(skipped);
            run.setItemsFailed(failed);
            run.setItemsProcessed(total == null ? processed : Math.min(processed, total));
            run.setItemsTotal(total);
            run = syncRuns.save(run);
        }
    }

    /** How reading a server went. */
    private enum Read { DONE, MORE, WAITING, UNREACHABLE }

    /**
     * Reads one server, trying each of its addresses until one answers.
     *
     * @param counting whether this is the run's first look at the server, when
     *                 its answer says how much there is to read
     */
    private Read readServer(LinkedStreamingAccount account, PlexResponses.Resource server,
                            String serverToken, Map<String, Long> cursors, Tally tally, boolean counting) {
        String key = keyOf(server);
        Long cursor = cursors.get(key);
        // Plex's filter is strictly "after", in whole seconds, and two
        // viewings can share a second. Asking from the second before re-reads
        // only the cursor's own second, whose duplicates the unique index
        // discards.
        Long after = cursor == null ? null : cursor - 1;

        int processedBefore = tally.processed;
        for (URI address : addresses(server)) {
            Held heldBefore = tally.held.get(key);
            boolean gaveUpBefore = tally.gaveUp.contains(key);
            boolean answered = false;
            try {
                Page read = readFrom(account, key, address, serverToken, after, tally, counting);
                answered = true;
                // An empty answer has settled nothing.
                if (read.end() == Read.DONE && read.newest() != null) {
                    tally.waitOver(key);
                }
                if (read.newest() != null && (cursor == null || read.newest() > cursor)) {
                    cursors.put(key, read.newest());
                }
                return read.end();
            } catch (PlexException e) {
                // What this address got through is read again from the next.
                tally.processed = processedBefore;
                // The next address may work: a direct connection blocked by a
                // router is exactly what the relay is for.
                log.debug("Plex server {} did not answer at {}: {}", key, address.getHost(), e.toString());
            } finally {
                if (!answered) {
                    // The cursor has not moved, so the wait has not either.
                    tally.backTo(key, heldBefore, gaveUpBefore);
                }
            }
        }
        return Read.UNREACHABLE;
    }

    /**
     * @param newest the newest viewing read, in epoch seconds, or null when none
     * @param end    whether reading stopped before the end of the history, and why
     */
    private record Page(Long newest, Read end) {
    }

    /**
     * Reads one address, oldest first from the cursor, so a round that stops
     * at its page limit is continued by the next one rather than leaving a gap.
     */
    private Page readFrom(LinkedStreamingAccount account, String serverKey, URI address, String serverToken,
                          Long after, Tally tally, boolean counting) {
        Long newest = null;
        int start = 0;
        for (int page = 0; page < properties.maxPages(); page++) {
            PlexResponses.HistoryContainer container = plex.history(address, serverToken, after, start);
            List<PlexResponses.HistoryItem> items = container == null || container.items() == null
                    ? List.of() : container.items();
            if (counting && page == 0 && container != null) {
                tally.countTotal(container.totalSize());
            }

            List<PlexResponses.HistoryItem> wanted = new ArrayList<>();
            List<ImportRow> rows = new ArrayList<>();
            for (PlexResponses.HistoryItem item : items) {
                if (item.viewedAt() == null || (after != null && item.viewedAt() <= after)) {
                    continue;
                }
                if (newest == null || item.viewedAt() > newest) {
                    newest = item.viewedAt();
                }
                if (item.accountID() != null && item.accountID() != 1L) {
                    // The filter asked for the owner only; a server that
                    // ignored it does not get to put a housemate's viewing here.
                    tally.processed++;
                    continue;
                }
                Optional<ImportRow> row = PlexHistory.asRow(item, account.getUser().zone(),
                        idsOf(serverKey, address, serverToken, item, tally));
                if (row.isEmpty()) {
                    tally.skipped++;
                    tally.processed++;
                    continue;
                }
                wanted.add(item);
                rows.add(row.get());
            }
            Stop stop = record(account, serverKey, wanted, rows, tally);
            tally.saveProgress();
            if (stop != null) {
                // Hold the cursor at the first title that could not be looked
                // up. The next round, or the next run, asks from the second
                // before it, so it is read again.
                return new Page(wanted.get(stop.index()).viewedAt(), stop.why());
            }

            if (items.size() < properties.pageSize()) {
                return new Page(newest, Read.DONE);
            }
            start += items.size();
        }
        return new Page(newest, Read.MORE);
    }

    /**
     * Which title the server's library says an entry is, asked once per
     * series or film in a run. A server that cannot say leaves the name to do
     * the matching, as before.
     */
    private PlexResponses.ExternalIds idsOf(String serverKey, URI address, String serverToken,
                                            PlexResponses.HistoryItem item, Tally tally) {
        String titleKey = item.titleKey();
        if (titleKey == null) {
            return PlexResponses.ExternalIds.NONE;
        }
        // Library ids are each server's own: 77 on one server is not 77 on another.
        return tally.ids.computeIfAbsent(serverKey + " " + titleKey, k -> {
            try {
                return plex.externalIds(address, serverToken, titleKey);
            } catch (PlexException e) {
                log.debug("Plex could not say which title {} is: {}", k, e.toString());
                return PlexResponses.ExternalIds.NONE;
            }
        });
    }

    /**
     * Where a page stopped.
     *
     * @param index the first row not dealt with
     * @param why   {@link Read#MORE} for this round's lookups, {@link Read#WAITING}
     *              for the catalogue provider
     */
    private record Stop(int index, Read why) {
    }

    /**
     * Matches a page in one go, so a series watched ten times is looked up once.
     *
     * @return where it stopped, or null when the whole page is dealt with;
     *         rows from there on are left for the next round or run
     */
    private Stop record(LinkedStreamingAccount account, String serverKey, List<PlexResponses.HistoryItem> items,
                        List<ImportRow> rows, Tally tally) {
        if (rows.isEmpty()) {
            return null;
        }
        ImportMatcher.Counted counted = matcher.matchCounting(rows, tally.lookupsLeft);
        tally.lookupsLeft -= counted.lookupsSpent();
        int end = counted.firstRefused() >= 0 ? counted.firstRefused() : rows.size();

        for (int i = 0; i < end; i++) {
            if (counted.unreachable().contains(i)
                    && tally.waitAt(serverKey, items.get(i), rows.get(i).titleText())) {
                return new Stop(i, Read.WAITING);
            }
            tally.processed++;
            MatchedRow match = counted.rows().get(i);
            if (match.status() != MatchStatus.MATCHED || match.titleId() == null) {
                unmatched(match, tally);
                continue;
            }
            try {
                StreamingWatchWriter.Outcome outcome = writer.write(account.getUser(), match,
                        account.getStreamingService().getId(), PlexHistory.watchedAt(items.get(i)), tally.full);
                switch (outcome) {
                    case WRITTEN -> tally.imported++;
                    case ALREADY_WATCHED, SAME_VIEWING, UNWATCHED_BY_USER -> tally.skipped++;
                    case NOT_PLACED -> unmatched(match, tally);
                }
            } catch (RuntimeException e) {
                if (DatabaseTrouble.isRecordedViewing(e)) {
                    // By an earlier run, or by the Plex webhook, which
                    // produces the same identity for the same viewing.
                    tally.skipped++;
                    continue;
                }
                if (DatabaseTrouble.passes(e)) {
                    throw e;
                }
                // This one will not go in, however often it is read (#448).
                log.error("A Plex viewing of \"{}\" cannot be recorded for link {}", match.titleName(),
                        account.getId(), e);
                unmatched(match, tally);
            }
        }
        return counted.firstRefused() < 0 ? null : new Stop(counted.firstRefused(), Read.MORE);
    }

    private static void unmatched(MatchedRow match, Tally tally) {
        tally.failed++;
        ImportRow row = match.row();
        if (match.note() != null) {
            log.info("Plex entry not matched: \"{}\" S{}E{}: {}", row.titleText(), row.seasonNumber(),
                    row.episodeNumber(), Words.inEnglish(match.note()));
        }
        if (tally.problems.size() < 10) {
            tally.problems.add(row.titleText());
        }
    }

    private static String keyOf(PlexResponses.Resource server) {
        return server.clientIdentifier() == null ? "unknown" : server.clientIdentifier();
    }

    private static String nameOf(PlexResponses.Resource server) {
        return server.name() == null ? Words.say("sync.plex.your_server")
                : server.name().replaceAll("\\p{Cntrl}", "");
    }

    /**
     * Keeps the cursors after every round, so a run cut off is not read again.
     *
     * @return whether the link still wants syncing; a disconnect while the
     *         run was reading ends it after this round
     */
    private boolean saveCursors(Long accountId, Map<String, Long> cursors) {
        LinkedStreamingAccount current = accounts.findById(accountId).orElse(null);
        if (current == null || !current.isSyncable()) {
            return false;
        }
        current.setLastSyncCursor(write(cursors));
        accounts.save(current);
        return true;
    }

    private void pause() {
        try {
            Thread.sleep(properties.roundPause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted between rounds", e);
        }
    }

    /**
     * The server's addresses worth trying, best first: direct before relayed,
     * and only those {@link PlexServerAddress} accepts. A LAN address is never
     * among them -- it is the user's network, not one this service is on.
     */
    private List<URI> addresses(PlexResponses.Resource server) {
        if (server.connections() == null) {
            return List.of();
        }
        return server.connections().stream()
                .filter(c -> !Boolean.TRUE.equals(c.local()))
                .sorted(Comparator.comparing(c -> Boolean.TRUE.equals(c.relay())))
                .map(c -> PlexServerAddress.check(c.uri(), properties.allowPrivateAddresses()))
                .flatMap(Optional::stream)
                .distinct()
                .toList();
    }

    private Map<String, Long> cursorsOf(LinkedStreamingAccount account) {
        String cursor = account.getLastSyncCursor();
        if (cursor == null || cursor.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return json.readValue(cursor, CURSORS);
        } catch (JacksonException e) {
            log.warn("Link {} has an unreadable Plex cursor; reading from the start", account.getId());
            return new LinkedHashMap<>();
        }
    }

    /** Takes the places that wait for the catalogue provider out of a stored cursor, which leaves the servers. */
    private static Map<String, Held> takeHeld(Map<String, Long> stored) {
        Map<String, Held> held = new HashMap<>();
        stored.entrySet().removeIf(entry -> {
            String key = entry.getKey();
            if (!key.startsWith(Held.MARK)) {
                return false;
            }
            int at = key.lastIndexOf('@');
            try {
                held.put(key.substring(Held.MARK.length(), at),
                        new Held(Long.parseLong(key.substring(at + 1)), entry.getValue()));
            } catch (IndexOutOfBoundsException | NumberFormatException e) {
                log.warn("Unreadable place in a Plex cursor: {}", key);
            }
            return true;
        });
        return held;
    }

    private String write(Map<String, Long> cursors) {
        return json.writeValueAsString(cursors);
    }

    /** Ends a run that a failure left open, so it does not say "in progress" until a restart. */
    private void closeIfOpen(SyncRun run) {
        try {
            syncRuns.findById(run.getId())
                    .filter(r -> r.getStatus() == SyncStatus.RUNNING)
                    .ifPresent(r -> {
                        r.fail(Words.kept(() -> Words.say("sync.stopped")));
                        syncRuns.save(r);
                    });
        } catch (RuntimeException e) {
            log.warn("Could not close sync run {}: {}", run.getId(), e.toString());
        }
    }

    private void markBroken(LinkedStreamingAccount account, String message, SyncRun started) {
        if (started != null) {
            started.fail(message);
            syncRuns.save(started);
        }
        accounts.findById(account.getId())
                .filter(current -> current.getStatus() != LinkStatus.DISCONNECTED)
                .ifPresent(current -> {
            current.setStatus(LinkStatus.ERROR);
            current.setLastSyncError(message);
            current.setLastSyncAt(clock.instant());
            accounts.save(current);
        });
    }
}

package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.common.DatabaseTrouble;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.config.TraktProperties;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportMatcher;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.SyncRun;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads what somebody watched from Trakt and records it here.
 *
 * <p>Trakt is the highest-value of the three integrations for a reason that has
 * nothing to do with Trakt itself: other people have already solved the hard
 * part. Somebody scrobbling from Plex, Kodi or Infuse already has their whole
 * viewing in Trakt, so one connection here picks up every source they use.
 *
 * <p>Not transactional as a whole, for the reason {@code PlexWebhookService}
 * gives: each write runs in its own transaction, a duplicate ends in a
 * unique-index violation, and an enclosing transaction would be marked
 * rollback-only by it -- taking the sync-run record down at the moment it
 * became interesting.
 */
@Service
public class TraktSyncService {

    private static final Logger log = LoggerFactory.getLogger(TraktSyncService.class);

    /**
     * Metadata-provider lookups one round may spend, as for Plex.
     *
     * <p>A first sync is somebody's whole history, and a decade of viewing
     * contains hundreds of titles this catalogue has never held. Unbounded,
     * one connection could spend an API key's daily budget in a minute. A
     * round out of lookups stops at the first title it could not look up,
     * and the next round reads from there after a pause.
     */
    private static final int PROVIDER_LOOKUPS_PER_ROUND = 25;

    private final LinkedStreamingAccountRepository accounts;
    private final SyncRunRepository syncRuns;
    private final TraktConnectionService connections;
    private final TraktClient trakt;
    private final ImportMatcher matcher;
    private final StreamingWatchWriter writer;
    private final TraktProperties properties;
    private final Clock clock;
    private final TraktWatchlistSync watchlistSync;
    private final WatchEventRepository watchEvents;

    /** Links being synced in this process; see {@link #sync}. */
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    /** Links whose background sync was asked for while one was running. */
    private final Set<Long> wanted = ConcurrentHashMap.newKeySet();

    public TraktSyncService(LinkedStreamingAccountRepository accounts,
                            SyncRunRepository syncRuns,
                            TraktConnectionService connections,
                            TraktClient trakt,
                            ImportMatcher matcher,
                            StreamingWatchWriter writer,
                            TraktProperties properties,
                            Clock clock,
                            TraktWatchlistSync watchlistSync,
                            WatchEventRepository watchEvents) {
        this.watchlistSync = watchlistSync;
        this.watchEvents = watchEvents;
        this.accounts = accounts;
        this.syncRuns = syncRuns;
        this.connections = connections;
        this.trakt = trakt;
        this.matcher = matcher;
        this.writer = writer;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * What one run did.
     *
     * @param more whether it stopped with history still to read and nothing
     *             in the way of reading it: its rounds were used up
     */
    public record Result(int imported, int skipped, int failed, List<String> problems, boolean more) {
    }

    /**
     * {@link #sync} in the background, for a request that should answer at
     * once: turning Watchlist sync on starts a first merge that can take
     * longer than an app waits for a response (#305). If a run is going for
     * the link, this one follows it rather than being lost. The link is read
     * again on that thread with what the sync needs, since the request's own
     * copy cannot load anything once the request has ended.
     */
    public void syncInBackground(Long accountId) {
        wanted.add(accountId);
        startWanted(accountId);
    }

    /** Whether a sync is running for the link right now (in this process). */
    public boolean isRunning(Long accountId) {
        return running.contains(accountId);
    }

    /**
     * Starts the background run asked for, unless one is going; the one
     * going calls this again when it ends. Both sides check after their own
     * change, so a request made while a run finishes is never lost.
     */
    private void startWanted(Long accountId) {
        if (!running.add(accountId)) {
            return;
        }
        if (!wanted.remove(accountId)) {
            // Nothing asked for after all. Let go, and look once more in case
            // a request landed between the two checks.
            running.remove(accountId);
            if (wanted.contains(accountId)) {
                startWanted(accountId);
            }
            return;
        }
        Thread.ofVirtual().name("trakt-sync-" + accountId).start(() -> {
            try {
                accounts.findWithUserAndServiceById(accountId)
                        .ifPresent(account -> syncAlone(account, properties.maxRounds(), false));
            } catch (RuntimeException e) {
                log.warn("Background Trakt sync failed for link {}: {}", accountId, e.toString());
            } finally {
                running.remove(accountId);
                startWanted(accountId);
            }
        });
    }

    /**
     * Reads what was watched since this connection's cursor, and what an
     * earlier run left of the older history, then syncs the Watchlist if
     * that is switched on.
     *
     * <p>One run per link at a time, whoever asks (the schedule, Sync now,
     * the Watchlist switch): two runs of one link would write the same
     * viewings and the same Watchlist changes twice. A call that finds one
     * running returns empty and leaves it to that one.
     *
     * @return what the run did, or empty when the account cannot be synced --
     *         disconnected, holding a token this deployment can no longer
     *         open, or already being synced
     */
    public Optional<Result> sync(LinkedStreamingAccount account) {
        Long accountId = account.getId();
        if (!running.add(accountId)) {
            return Optional.empty();
        }
        try {
            return syncAlone(account, properties.maxRounds(), false);
        } finally {
            running.remove(accountId);
            startWanted(accountId);
        }
    }

    /** What Sync now did: ran (with what it found, if it could run), or queued a run. */
    public record NowResult(Optional<Result> result, boolean queued) {
    }

    /**
     * Sync now: runs at once, or, when a run of this link is already going,
     * queues one more after it. That run may have read the Watchlist before
     * the edits the user wants sent, so it is not enough on its own (#305).
     * A queued run is never lost: see {@link #startWanted}.
     *
     * <p>A run started here reads one round, which is what a request can
     * wait for. A history with more to it than that (a first sync) is read
     * on in the background, and the answer says so.
     */
    public NowResult syncNow(LinkedStreamingAccount account) {
        Long accountId = account.getId();
        if (!running.add(accountId)) {
            syncInBackground(accountId);
            return new NowResult(Optional.empty(), true);
        }
        try {
            Optional<Result> result = syncAlone(account, 1, true);
            boolean more = result.map(Result::more).orElse(false);
            if (more) {
                // Started by the finally below, once this run has let go.
                wanted.add(accountId);
            }
            return new NowResult(result, more);
        } finally {
            running.remove(accountId);
            startWanted(accountId);
        }
    }

    /**
     * @param asRead       the link as the caller read it, which may be a
     *                     while ago: the schedule reads its links once and
     *                     syncs them one after the other
     * @param rounds       how many rounds this run may read
     * @param readOnAtOnce whether a run that stops with more to read is
     *                     followed by another straight away (Sync now)
     */
    private Optional<Result> syncAlone(LinkedStreamingAccount asRead, int rounds, boolean readOnAtOnce) {
        // Kept, because whoever reads what this says has a language and this has none.
        return Words.kept(() -> run(asRead, rounds, readOnAtOnce));
    }

    private Optional<Result> run(LinkedStreamingAccount asRead, int rounds, boolean readOnAtOnce) {
        // The link as it is now. Since the caller read it, it may have been
        // disconnected, connected again, or read on by a run in the
        // background; a run on the old copy would use credentials that are
        // gone and tell a link that was just connected that its access expired.
        LinkedStreamingAccount account = accounts.findWithUserAndServiceById(asRead.getId()).orElse(null);
        if (account == null || !account.isSyncable()) {
            return Optional.empty();
        }
        // Which connection this run is for. A reconnect after a disconnect
        // stores its credentials anew, and what this run finds out about its
        // own token then says nothing about the link any more.
        String connection = account.getCredentialRef();
        String token;
        try {
            token = connections.accessTokenFor(account).orElse(null);
        } catch (TraktException e) {
            log.warn("Could not renew Trakt access for link {}: {}", account.getId(), e.toString());
            if (!e.isAuthFailure()) {
                // Trakt did not answer, answered 429 or 5xx, or refused this
                // deployment's application. Reconnecting fixes none of those,
                // so nobody is asked to. Whether the refresh token survived
                // shows at the next run: Trakt refuses a spent one by name.
                if (markBroken(account, connection, Words.say("sync.trakt.unreachable"))) {
                    watchlistSync.noteFailure(account);
                }
                return Optional.empty();
            }
            token = null;
        }
        if (token == null) {
            // The refresh token is spent, revoked, or sealed under a key this
            // deployment no longer holds. All of them mean the same to the
            // user: authorise again.
            if (markBroken(account, connection, Words.say("sync.trakt.expired"))) {
                watchlistSync.noteFailure(account);
            }
            return Optional.empty();
        }

        Reading reading = new Reading(account, connection, token,
                syncRuns.save(new SyncRun(account)), cursorOf(account), readOnAtOnce);
        try {
            Result result = read(reading, rounds);
            if (!result.more() && !reading.gone) {
                // After the history, so whatever was watched on Trakt is already
                // Watching or Watched here when the watchlists are compared (#305).
                // A run with rounds still to come leaves it to the run that reads
                // on; one that waits for the catalogue provider does not, since
                // that wait can last a day and the Watchlist need not.
                // With this run's own token: a reconnect in between gets its own run.
                watchlistSync.sync(account, token);
            }
            return Optional.of(result);
        } catch (TraktException e) {
            // What the rounds before this one read is kept: each wrote down
            // how far it got.
            reading.count();
            if (e.isRateLimited()) {
                // Trakt allows one person a number of reads in five minutes
                // and this run has used them. Nothing is wrong with the link,
                // so nothing is said on it; the next sync carries on from
                // the place the last round kept.
                reading.run.finish();
                syncRuns.save(reading.run);
                log.info("Trakt asked link {} to slow down; the next sync carries on", account.getId());
                return Optional.of(reading.result(false));
            }
            String message = Words.say(e.isAuthFailure() ? "sync.trakt.expired" : "sync.trakt.unreachable");
            reading.run.fail(message);
            syncRuns.save(reading.run);
            if (markBroken(account, connection, message)) {
                watchlistSync.noteFailure(account);
            }
            log.warn("Trakt sync failed for link {}: {}", account.getId(), e.toString());
            return Optional.empty();
        } catch (RuntimeException e) {
            // Say, the link changed under this run (disconnected meanwhile).
            // The run is closed rather than left showing as running for good.
            reading.count();
            reading.run.fail(Words.say("sync.stopped"));
            syncRuns.save(reading.run);
            if (stillThisConnection(account.getId(), connection)) {
                watchlistSync.noteFailure(account);
            }
            log.warn("Trakt sync stopped for link {}: {}", account.getId(), e.toString());
            return Optional.empty();
        }
    }

    /** How a round ended. */
    private enum Round {
        /** Nothing is left to read. */
        DONE,
        /** Its pages or its lookups are used up; the next round carries on. */
        MORE,
        /** It stopped at a title the catalogue provider could not be reached for. */
        WAITING
    }

    /**
     * Reads in rounds until there is nothing left, the rounds are used up,
     * or the catalogue provider cannot be reached.
     *
     * <p>Each round writes down how far it got, so a run that is cut off (a
     * deploy, Trakt's rate limit) is carried on and not started again.
     */
    private Result read(Reading reading, int rounds) {
        Round round = Round.MORE;
        for (int i = 0; i < rounds && round == Round.MORE; i++) {
            if (i > 0) {
                pause();
            }
            reading.lookupsLeft = PROVIDER_LOOKUPS_PER_ROUND;
            round = readRound(reading);
            if (!keep(reading)) {
                // Disconnected while this was reading, or connected anew:
                // nothing more to do, and nothing to say on a link that is
                // no longer this run's.
                reading.gone = true;
                reading.run.finish();
                reading.saveProgress();
                return reading.result(false);
            }
        }
        return finish(reading, round);
    }

    /** One round: what is new first, then the older stretch still to read. */
    private Round readRound(Reading reading) {
        int pagesLeft = properties.maxPages();
        while (true) {
            Stretch stretch = reading.fresh != null ? reading.fresh : reading.older;
            if (stretch == null) {
                return Round.DONE;
            }
            if (pagesLeft-- <= 0) {
                return Round.MORE;
            }
            TraktResponses.HistoryPage page = trakt.history(reading.token, stretch.since, stretch.before, stretch.page);
            if (stretch == reading.fresh) {
                reading.sawNewest(page.items());
            }

            Stop stop = settle(reading, page.items());
            if (stop != null) {
                stretch.holdAt(stop.at());
                return stop.waiting() ? Round.WAITING : Round.MORE;
            }
            Instant oldest = oldestOf(page.items());
            if (page.items().isEmpty() || (stretch.page > 1 && !reading.broughtNew)) {
                // Only an empty page says a stretch is read to its end. Trakt
                // tells clients not to go by its page counts, which are
                // placeholders on some endpoints, and that a page shorter
                // than the limit need not be the last. A page after the
                // first that holds nothing but the page before counts as
                // empty: one endpoint was seen to repeat its last page
                // instead, and reading that again would never end.
                if (stretch == reading.fresh) {
                    reading.fresh = null;
                } else {
                    reading.older = null;
                }
            } else if (oldest == null) {
                stretch.page++;
            } else {
                stretch.readOn(oldest);
            }
        }
    }

    /**
     * Where a round stopped within a page.
     *
     * @param at      when the viewing it stopped at was watched; that viewing
     *                is read again
     * @param waiting whether it stopped for the catalogue provider, which a
     *                later run may reach, and not for this round's lookups
     */
    private record Stop(Instant at, boolean waiting) {
    }

    /**
     * Records a page's viewings in order, newest first.
     *
     * <p>Matched in one go, so a series watched ten times is looked up once,
     * and with what is left of the round's lookups: one budget per round, not
     * one per viewing (#410).
     *
     * @return where the round stops, or null when the whole page is dealt with
     */
    private Stop settle(Reading reading, List<TraktResponses.HistoryItem> items) {
        AppUser user = reading.account.getUser();
        // Reading on from a second re-reads the viewings that share it. What
        // this run dealt with on the page before is passed over, uncounted.
        Set<Long> dealtWith = reading.justRead;
        reading.justRead = new HashSet<>();
        reading.broughtNew = items.stream().anyMatch(item -> !dealtWith.contains(item.id()));

        List<ImportRow> pageRows = new ArrayList<>(items.size());
        List<String> refs = new ArrayList<>();
        for (TraktResponses.HistoryItem item : items) {
            ImportRow row = dealtWith.contains(item.id()) ? null : TraktHistory.asRow(item, user.zone()).orElse(null);
            pageRows.add(row);
            if (row != null) {
                refs.add(row.sourceRef());
            }
        }
        // What is recorded already needs no matching: a stretch that is read
        // again (the minute before the cursor, a history from before #410)
        // costs one query a page.
        Set<String> recorded = refs.isEmpty() ? Set.of()
                : watchEvents.findExistingOriginRefs(user.getId(), WatchOrigin.STREAMING_SYNC, refs);
        List<ImportRow> rows = pageRows.stream()
                .filter(row -> row != null && !recorded.contains(row.sourceRef()))
                .toList();
        ImportMatcher.Counted counted = rows.isEmpty()
                ? new ImportMatcher.Counted(List.of(), 0, -1)
                : matcher.matchCounting(rows, reading.lookupsLeft);
        reading.lookupsLeft -= counted.lookupsSpent();

        int next = 0;
        for (int i = 0; i < items.size(); i++) {
            TraktResponses.HistoryItem item = items.get(i);
            ImportRow row = pageRows.get(i);
            if (dealtWith.contains(item.id())) {
                reading.justRead.add(item.id());
                continue;
            }
            if (row == null || recorded.contains(row.sourceRef())) {
                // Not a film or an episode, or recorded by an earlier run.
                reading.justRead.add(item.id());
                reading.skipped++;
                reading.processed++;
                continue;
            }
            int index = next++;
            if (index == counted.firstRefused()) {
                // Out of lookups: the next round reads from here with new ones.
                return new Stop(item.watchedAt(), false);
            }
            if (counted.unreachable().contains(index)) {
                String title = TraktCursor.keyOf(
                        row.imdbId(), String.valueOf(row.titleType()), row.titleText(), row.year());
                if (!reading.waitedLongEnoughFor(title)) {
                    reading.waitAt(title, row.titleText());
                    return new Stop(item.watchedAt(), true);
                }
                // Waited for long enough: given up as not matched, and the
                // rest of the history is no longer held up by it.
                reading.justRead.add(item.id());
                reading.processed++;
                reading.unmatched(row);
                continue;
            }
            reading.justRead.add(item.id());
            reading.processed++;
            MatchedRow match = counted.rows().get(index);
            if (match.status() != MatchStatus.MATCHED || match.titleId() == null) {
                reading.unmatched(row);
                continue;
            }
            try {
                switch (writer.write(user, match, reading.account.getStreamingService().getId(), item.watchedAt())) {
                    case WRITTEN -> reading.imported++;
                    // Unwatched by the person after this viewing (#187), or the
                    // viewing is already here from another source (#409): left
                    // out on purpose.
                    case ALREADY_WATCHED, SAME_VIEWING, UNWATCHED_BY_USER -> reading.skipped++;
                    case NOT_PLACED -> reading.unmatched(row);
                }
            } catch (DataIntegrityViolationException e) {
                // Recorded since this page was looked up: the unique index
                // on (user, origin, origin_ref) fired. Trakt's history id
                // makes this exact rather than a guess.
                reading.skipped++;
            } catch (RuntimeException e) {
                if (DatabaseTrouble.passes(e)) {
                    throw e;
                }
                // This one will not go in, however often it is read (#448).
                log.error("A Trakt viewing of \"{}\" cannot be recorded for link {}", match.titleName(),
                        reading.account.getId(), e);
                reading.unmatched(row);
            }
        }
        return null;
    }

    private static Instant oldestOf(List<TraktResponses.HistoryItem> items) {
        Instant oldest = null;
        for (TraktResponses.HistoryItem item : items) {
            if (item.watchedAt() != null && (oldest == null || item.watchedAt().isBefore(oldest))) {
                oldest = item.watchedAt();
            }
        }
        return oldest;
    }

    /**
     * Writes down how far the run has got.
     *
     * @return whether the link is still this run's; a disconnect while the
     *         run was reading ends it after this round
     */
    private boolean keep(Reading reading) {
        reading.saveProgress();
        LinkedStreamingAccount current = accounts.findById(reading.account.getId()).orElse(null);
        if (current == null || !sameConnection(current, reading.connection)) {
            return false;
        }
        current.setLastSyncCursor(reading.cursor().write());
        accounts.save(current);
        return true;
    }

    /**
     * Whether the link is still the connection a run started with: not
     * disconnected, and not connected anew since. A run writes to the link
     * only while that holds.
     */
    private static boolean sameConnection(LinkedStreamingAccount current, String connection) {
        return current.isSyncable() && Objects.equals(current.getCredentialRef(), connection);
    }

    private boolean stillThisConnection(Long accountId, String connection) {
        return accounts.findById(accountId).filter(current -> sameConnection(current, connection)).isPresent();
    }

    private Result finish(Reading reading, Round round) {
        SyncRun run = reading.run;
        List<String> messages = new ArrayList<>();
        if (round == Round.DONE) {
            reading.readEverything();
        }
        if (round == Round.WAITING) {
            messages.add(Words.say("sync.catalogue_unreachable", reading.waitingFor));
        } else if (round == Round.MORE && !reading.readOnAtOnce) {
            // Not after Sync now's one round: the run that reads on has
            // started by the time anybody could read this, and the apps show
            // whatever is written here as something that needs attention.
            messages.add(Words.say("sync.more"));
        }
        if (!reading.problems.isEmpty()) {
            messages.add(Words.say("sync.unmatched", reading.failed, String.join(", ", reading.problems)));
        }
        String error = messages.isEmpty() ? null : String.join(" ", messages);
        run.setErrorMessage(error);
        run.finish();
        reading.saveProgress();

        // Reloaded, as after every round: the link may have changed while the
        // run was reading, and the run writes only its own fields.
        accounts.findById(reading.account.getId())
                .filter(current -> sameConnection(current, reading.connection)).ifPresent(current -> {
            current.setLastSyncCursor(reading.cursor().write());
            current.setLastSyncAt(clock.instant());
            current.setLastSyncError(error);
            current.setStatus(LinkStatus.CONNECTED);
            accounts.save(current);
        });
        return reading.result(round == Round.MORE);
    }

    /**
     * A stretch of history being read, from its newest end down.
     *
     * <p>Read by moving {@code before} down and asking for the first page
     * again, not by asking for page after page: Trakt counts pages from the
     * newest entry, so a viewing added or removed while a long history is
     * read would shift every page, and one would be read twice or not at all.
     * Only when more viewings share one second than fit on a page (a whole
     * series ticked at once) are pages counted, within that second and
     * within one run.
     */
    private static final class Stretch {
        final Instant since;
        Instant before;
        int page;

        /** Starts at the first page: see {@link TraktCursor.Older} for why no page is kept. */
        Stretch(Instant since, Instant before) {
            this.since = since;
            this.before = before;
            this.page = 1;
        }

        static Stretch of(TraktCursor.Older older) {
            return older == null ? null : new Stretch(older.since(), older.before());
        }

        TraktCursor.Older asOlder() {
            return new TraktCursor.Older(since, before);
        }

        /** The page is dealt with down to its oldest viewing: read on below it. */
        void readOn(Instant oldest) {
            if (!moveBelow(oldest)) {
                // The whole page shares the second it was asked up to.
                page++;
            }
        }

        /** Stopped at a viewing: it, and whatever shares its second, is read again. */
        void holdAt(Instant viewing) {
            moveBelow(viewing);
        }

        /**
         * Asks from the second after {@code instant} down. A second later and
         * not the instant itself, so that the instant is included whether
         * Trakt's upper limit counts it in or out; what is read twice for it
         * is recognised by its Trakt id.
         *
         * @return false when that is where this stretch already is
         */
        private boolean moveBelow(Instant instant) {
            Instant next = TraktCursor.seconds(instant).plusSeconds(1);
            if (before != null && !next.isBefore(before)) {
                return false;
            }
            before = next;
            page = 1;
            return true;
        }
    }

    /** One run's place in the history, and what it has done so far. */
    private final class Reading {
        /** How many titles given up are remembered; the oldest goes first. */
        private static final int GIVEN_UP_KEPT = 5;

        final LinkedStreamingAccount account;
        /** The link's credentials when the run started: see {@link #sameConnection}. */
        final String connection;
        final String token;
        /** Whether another run follows at once when this one stops with more to read. */
        final boolean readOnAtOnce;
        SyncRun run;

        /** Where the next sync asks for what is new. */
        Instant from;
        /** What is new since the cursor, until it is read; a first sync's whole history. */
        Stretch fresh;
        /** The older stretch an earlier sync did not finish, if any. */
        Stretch older;
        TraktCursor.Held held;
        /** Whether this run met a viewing of that title that could not be looked up. */
        boolean heldMet;
        /** The titles given up after their wait, oldest first. */
        final LinkedHashSet<String> gaveUp = new LinkedHashSet<>();
        /** Those of them this run met again, still not to be looked up. */
        final Set<String> gaveUpMet = new HashSet<>();
        /** The title the run stopped at, by name, for the message. */
        String waitingFor;
        /** Whether the link was disconnected, or connected anew, while the run was reading. */
        boolean gone;

        int imported;
        int skipped;
        int failed;
        int processed;
        int lookupsLeft = PROVIDER_LOOKUPS_PER_ROUND;
        /** The viewings of the page before, by Trakt's id: see {@link #settle}. */
        Set<Long> justRead = new HashSet<>();
        /** Whether the page read last held a viewing the page before it did not. */
        boolean broughtNew;
        /** Distinct titles, so a series with forty unknown episodes is named once. */
        final Set<String> problems = new LinkedHashSet<>();

        Reading(LinkedStreamingAccount account, String connection, String token, SyncRun run,
                TraktCursor cursor, boolean readOnAtOnce) {
            this.account = account;
            this.connection = connection;
            this.token = token;
            this.readOnAtOnce = readOnAtOnce;
            this.run = run;
            // A cursor that is ahead of now already (a viewing dated ahead
            // took it there before the cursor was held back, see sawNewest)
            // comes back to a minute ago, or what is watched until that
            // date would not be asked for.
            Instant latest = TraktCursor.seconds(clock.instant().minusSeconds(60));
            this.from = cursor.from() != null && cursor.from().isAfter(latest) ? latest : cursor.from();
            this.fresh = new Stretch(this.from, null);
            this.older = Stretch.of(cursor.older());
            this.held = cursor.held();
            this.gaveUp.addAll(cursor.gaveUp());
        }

        /**
         * Moves the cursor for what is new up to the newest viewing there is.
         *
         * <p>A minute before it, not the instant itself: Trakt's
         * {@code start_at} is inclusive, two viewings can share a second, and
         * one recorded a moment late must still be asked for. What the
         * overlap reads twice is recognised by its Trakt id.
         *
         * <p>Never past a minute ago: a viewing dated ahead of now (a slip
         * in a date typed by hand) would take the cursor with it, and what
         * is watched until that date would not be asked for.
         */
        void sawNewest(List<TraktResponses.HistoryItem> firstPage) {
            if (fresh.before != null || fresh.page != 1) {
                return;
            }
            Instant latest = TraktCursor.seconds(clock.instant().minusSeconds(60));
            for (TraktResponses.HistoryItem item : firstPage) {
                if (item.watchedAt() == null) {
                    continue;
                }
                Instant candidate = TraktCursor.seconds(item.watchedAt().minusSeconds(60));
                if (candidate.isAfter(latest)) {
                    candidate = latest;
                }
                if (from == null || candidate.isAfter(from)) {
                    from = candidate;
                }
            }
        }

        /**
         * What to store: the cursor, and everything not read yet as one
         * stretch. In a run the two are read apart; stored, what is new and
         * not read yet joins the older stretch below it.
         */
        TraktCursor cursor() {
            TraktCursor.Older rest = fresh != null
                    ? fresh.asOlder().joinedWith(older == null ? null : older.asOlder())
                    : older == null ? null : older.asOlder();
            return new TraktCursor(from, rest, held, List.copyOf(gaveUp));
        }

        /**
         * Whether the title a viewing could not be looked up for has been
         * waited for since longer than the limit. Then it is given up, and
         * so is every other viewing of it, in this run and in the next ones:
         * a series the provider fails on for good holds the history up once,
         * not once an episode, and not once more after another title was
         * waited for in between.
         *
         * <p>Each title is waited for by itself. While the provider is down
         * for longer than the limit, one title is given up for each limit
         * that passes; the last few given up are remembered, not all.
         */
        boolean waitedLongEnoughFor(String title) {
            if (gaveUp.contains(title)) {
                gaveUpMet.add(title);
                return true;
            }
            boolean same = held != null && held.title().equals(title);
            heldMet |= same;
            if (!same || clock.instant().isBefore(held.since().plus(properties.catalogueWait()))) {
                return false;
            }
            held = null;
            gaveUp.add(title);
            gaveUpMet.add(title);
            while (gaveUp.size() > GIVEN_UP_KEPT) {
                gaveUp.remove(gaveUp.getFirst());
            }
            return true;
        }

        void waitAt(String title, String name) {
            if (held == null || !held.title().equals(title)) {
                held = new TraktCursor.Held(title, TraktCursor.seconds(clock.instant()));
            }
            heldMet = true;
            waitingFor = name;
        }

        /**
         * A run that read everything and did not meet the title it had
         * waited for has nothing to wait for any more: the provider was
         * reached for it, or its viewings are gone from Trakt. The same
         * goes for the titles given up.
         */
        void readEverything() {
            if (!heldMet) {
                held = null;
            }
            gaveUp.retainAll(gaveUpMet);
        }

        void unmatched(ImportRow row) {
            failed++;
            if (problems.size() < 10) {
                problems.add(row.titleText());
            }
        }

        /** Puts what the run has done so far on its record. */
        void count() {
            run.setItemsImported(imported);
            run.setItemsSkipped(skipped);
            run.setItemsFailed(failed);
            run.setItemsProcessed(processed);
        }

        /** Writes how far the run has got, for the status the apps show. */
        void saveProgress() {
            count();
            run = syncRuns.save(run);
        }

        Result result(boolean more) {
            return new Result(imported, skipped, failed, List.copyOf(problems), more);
        }
    }

    private TraktCursor cursorOf(LinkedStreamingAccount account) {
        try {
            // Nothing stored: the whole history, newest first. A first
            // connection should bring somebody's library with it rather than
            // starting from today.
            return TraktCursor.parse(account.getLastSyncCursor());
        } catch (RuntimeException e) {
            log.warn("Link {} has an unreadable sync cursor '{}'; reading from the start",
                    account.getId(), account.getLastSyncCursor());
            return TraktCursor.NOTHING_READ;
        }
    }

    /**
     * Marks the link as failing, on the row as it is now: a run that got some
     * rounds in has written to it since its copy was read.
     *
     * @return false, with nothing written, when the link is no longer the
     *         connection the run started with: what went wrong with that
     *         one is not this one's fault
     */
    private boolean markBroken(LinkedStreamingAccount account, String connection, String message) {
        LinkedStreamingAccount current = accounts.findById(account.getId()).orElse(null);
        if (current == null || !sameConnection(current, connection)) {
            return false;
        }
        current.setStatus(LinkStatus.ERROR);
        current.setLastSyncError(message);
        current.setLastSyncAt(clock.instant());
        accounts.save(current);
        return true;
    }

    private void pause() {
        if (properties.roundPause().isZero()) {
            return;
        }
        try {
            Thread.sleep(properties.roundPause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted between rounds", e);
        }
    }
}

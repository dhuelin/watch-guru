package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.config.PlexProperties;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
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
     * Metadata-provider lookups one run may spend, across every server and
     * page. A first sync of years of viewing names hundreds of titles the
     * catalogue has never held; when the budget runs out, reading that server
     * stops just before the first title it could not look up, and the next run
     * starts there. A long history thus fills in over a few runs, without gaps.
     */
    private static final int PROVIDER_LOOKUPS_PER_RUN = 25;

    static final String EXPIRED = "Your Plex sign-in has expired. Sign in with Plex again to resume syncing.";
    static final String NO_SERVER = "This Plex account owns no server, so there is no history to read. "
            + "Watching on a friend's server is not something Plex lets anybody else read.";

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

    public PlexSyncService(LinkedStreamingAccountRepository accounts,
                           SyncRunRepository syncRuns,
                           PlexConnectionService connections,
                           PlexClient plex,
                           ImportMatcher matcher,
                           StreamingWatchWriter writer,
                           PlexProperties properties,
                           JsonMapper json,
                           Clock clock) {
        this.accounts = accounts;
        this.syncRuns = syncRuns;
        this.connections = connections;
        this.plex = plex;
        this.matcher = matcher;
        this.writer = writer;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
    }

    /**
     * The first sync after signing in, without holding up the request.
     *
     * <p>A first sync can be many pages and several slow addresses, and the app
     * is waiting on the sign-in it just finished; it reloads the status to see
     * the history arrive. Reloaded by id because the caller's entity belongs to
     * a finished transaction.
     */
    public void syncSoon(Long accountId) {
        Thread.ofVirtual().name("plex-first-sync-" + accountId).start(() -> {
            try {
                accounts.findWithUserAndServiceById(accountId).ifPresent(this::sync);
            } catch (RuntimeException e) {
                log.warn("First Plex sync failed for link {}: {}", accountId, e.toString());
            }
        });
    }

    /** Whether the link's sign-in has stopped working, so the app offers it again. */
    public static boolean signInExpired(LinkedStreamingAccount account) {
        return account.getStatus() == LinkStatus.ERROR && EXPIRED.equals(account.getLastSyncError());
    }

    /** What one run did. */
    public record Result(int imported, int skipped, int failed, List<String> problems) {
    }

    /**
     * Reads everything watched since each server's cursor.
     *
     * @return what the run did, or empty when the account cannot be synced at
     *         all; the reason is then on the link
     */
    public Optional<Result> sync(LinkedStreamingAccount account) {
        if (!account.isSyncable()) {
            return Optional.empty();
        }
        String token = connections.tokenFor(account).orElse(null);
        if (token == null) {
            markBroken(account, EXPIRED);
            return Optional.empty();
        }

        List<PlexResponses.Resource> servers;
        try {
            servers = plex.resources(token).stream()
                    .filter(PlexResponses.Resource::isOwnedServer)
                    .toList();
        } catch (PlexException e) {
            markBroken(account, e.isAuthFailure() ? EXPIRED
                    : "plex.tv could not be reached. The next sync will try again.");
            log.warn("Plex sync could not list servers for link {}: {}", account.getId(), e.toString());
            return Optional.empty();
        }
        if (servers.isEmpty()) {
            markBroken(account, NO_SERVER);
            return Optional.empty();
        }

        SyncRun run = syncRuns.save(new SyncRun(account));
        Map<String, Long> cursors = cursorsOf(account);
        Tally tally = new Tally();
        List<String> unreachable = new ArrayList<>();

        for (PlexResponses.Resource server : servers) {
            String serverToken = server.accessToken() != null ? server.accessToken() : token;
            if (!readServer(account, server, serverToken, cursors, tally)) {
                unreachable.add(server.name() == null ? "your server" : server.name());
            }
        }

        run.setItemsImported(tally.imported);
        run.setItemsSkipped(tally.skipped);
        run.setItemsFailed(tally.failed);

        List<String> messages = new ArrayList<>();
        if (!unreachable.isEmpty()) {
            messages.add("Could not reach " + String.join(", ", unreachable) + ". Turn on Remote Access "
                    + "in your Plex server's settings so Watch Guru can read its history.");
        }
        if (!tally.problems.isEmpty()) {
            messages.add(tally.failed + " item(s) could not be matched, including "
                    + String.join(", ", tally.problems) + ".");
        }
        String error = messages.isEmpty() ? null : String.join(" ", messages);

        if (unreachable.size() == servers.size()) {
            run.fail(error);
        } else {
            run.setErrorMessage(error);
            run.finish();
        }
        syncRuns.save(run);

        account.setLastSyncCursor(write(cursors));
        account.setLastSyncAt(clock.instant());
        account.setLastSyncError(error);
        account.setStatus(unreachable.size() == servers.size() ? LinkStatus.ERROR : LinkStatus.CONNECTED);
        accounts.save(account);
        return Optional.of(new Result(tally.imported, tally.skipped, tally.failed, tally.problems));
    }

    private static final class Tally {
        int imported;
        int skipped;
        int failed;
        int lookupsLeft = PROVIDER_LOOKUPS_PER_RUN;
        final List<String> problems = new ArrayList<>();
    }

    /**
     * Reads one server, trying each of its addresses until one answers.
     *
     * @return whether the server could be read at all
     */
    private boolean readServer(LinkedStreamingAccount account, PlexResponses.Resource server,
                               String serverToken, Map<String, Long> cursors, Tally tally) {
        String key = server.clientIdentifier() == null ? "unknown" : server.clientIdentifier();
        Long cursor = cursors.get(key);
        // Plex's filter is strictly "after", in whole seconds, and two
        // viewings can share a second. Asking from the second before re-reads
        // only the cursor's own second, whose duplicates the unique index
        // discards.
        Long after = cursor == null ? null : cursor - 1;

        for (URI address : addresses(server)) {
            try {
                Long newest = readFrom(account, address, serverToken, after, tally);
                if (newest != null && (cursor == null || newest > cursor)) {
                    cursors.put(key, newest);
                }
                return true;
            } catch (PlexException e) {
                // The next address may work: a direct connection blocked by a
                // router is exactly what the relay is for.
                log.debug("Plex server {} did not answer at {}: {}", key, address.getHost(), e.toString());
            }
        }
        return false;
    }

    /**
     * Reads one address, oldest first from the cursor, so a run that stops at
     * its page limit is continued by the next one rather than leaving a gap.
     *
     * @return the newest viewing read, in epoch seconds, or null when none
     */
    private Long readFrom(LinkedStreamingAccount account, URI address, String serverToken, Long after,
                          Tally tally) {
        Long newest = null;
        int start = 0;
        for (int page = 0; page < properties.maxPages(); page++) {
            PlexResponses.HistoryContainer container = plex.history(address, serverToken, after, start);
            List<PlexResponses.HistoryItem> items = container == null || container.items() == null
                    ? List.of() : container.items();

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
                    continue;
                }
                Optional<ImportRow> row = PlexHistory.asRow(item, account.getUser().zone());
                if (row.isEmpty()) {
                    tally.skipped++;
                    continue;
                }
                wanted.add(item);
                rows.add(row.get());
            }
            int stoppedAt = record(account, wanted, rows, tally);
            if (stoppedAt >= 0) {
                // Out of lookups: hold the cursor at the first title that could
                // not be looked up. The next run asks from the second before
                // it, so it is read again.
                return wanted.get(stoppedAt).viewedAt();
            }

            if (items.size() < properties.pageSize()) {
                break;
            }
            start += items.size();
        }
        return newest;
    }

    /**
     * Matches a page in one go, so a series watched ten times is looked up once.
     *
     * @return the index of the first row the lookup budget did not reach, or -1;
     *         rows from there on are left for the next run
     */
    private int record(LinkedStreamingAccount account, List<PlexResponses.HistoryItem> items,
                       List<ImportRow> rows, Tally tally) {
        if (rows.isEmpty()) {
            return -1;
        }
        ImportMatcher.Counted counted = matcher.matchCounting(rows, tally.lookupsLeft);
        tally.lookupsLeft -= counted.lookupsSpent();
        int end = counted.firstRefused() >= 0 ? counted.firstRefused() : rows.size();

        for (int i = 0; i < end; i++) {
            MatchedRow match = counted.rows().get(i);
            if (match.status() != MatchStatus.MATCHED || match.titleId() == null) {
                unmatched(rows.get(i), tally);
                continue;
            }
            try {
                boolean written = writer.write(account.getUser(), match,
                        account.getStreamingService().getId(), PlexHistory.watchedAt(items.get(i)));
                if (written) {
                    tally.imported++;
                } else {
                    unmatched(rows.get(i), tally);
                }
            } catch (DataIntegrityViolationException e) {
                // Already recorded -- by an earlier run, or by the Plex
                // webhook, which produces the same identity for the same
                // viewing.
                tally.skipped++;
            }
        }
        return counted.firstRefused();
    }

    private static void unmatched(ImportRow row, Tally tally) {
        tally.failed++;
        if (tally.problems.size() < 10) {
            tally.problems.add(row.titleText());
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

    private String write(Map<String, Long> cursors) {
        return json.writeValueAsString(cursors);
    }

    private void markBroken(LinkedStreamingAccount account, String message) {
        account.setStatus(LinkStatus.ERROR);
        account.setLastSyncError(message);
        account.setLastSyncAt(clock.instant());
        accounts.save(account);
    }
}

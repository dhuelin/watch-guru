package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.plex.PlexConnectionService;
import com.dhuelin.dev.watchguru.streaming.plex.PlexSyncService;
import com.dhuelin.dev.watchguru.streaming.plex.PlexWatchlistSync;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.List;
import java.util.Optional;

/**
 * Signing in with Plex, for anybody without Plex Pass.
 *
 * <p>The flow is: {@code authorize} starts a PIN at plex.tv and returns where
 * to approve it; the app opens that in a browser session; once approved, Plex
 * sends the browser to {@code /api/v1/streaming/plex/callback}, which hands it
 * back to the app; the app calls {@code complete} until it reports connected.
 * {@code complete} is safe to call early and often: until the user approves it
 * answers "not yet" and spends nothing.
 *
 * <p>From then on the server's history is read when the user opens the app
 * (at most every half hour) and once a night; {@code sync} reads what is new
 * now, and {@code full-sync} reads the whole history again (#187).
 */
@RestController
@RequestMapping("/api/v1/me/streaming-accounts/plex-account")
public class PlexAccountController {

    private final PlexConnectionService connections;
    private final PlexSyncService sync;
    private final SyncRunRepository syncRuns;
    private final CurrentUserService currentUser;
    private final ApiMapper mapper;
    private final PlexWatchlistSync watchlistSync;

    public PlexAccountController(PlexConnectionService connections,
                                 PlexSyncService sync,
                                 SyncRunRepository syncRuns,
                                 CurrentUserService currentUser,
                                 ApiMapper mapper,
                                 PlexWatchlistSync watchlistSync) {
        this.connections = connections;
        this.sync = sync;
        this.syncRuns = syncRuns;
        this.currentUser = currentUser;
        this.mapper = mapper;
        this.watchlistSync = watchlistSync;
    }

    @PostMapping("/authorize")
    @Operation(operationId = "authorizePlexAccount")
    public Responses.PlexAuthorizationResponse authorize() {
        PlexConnectionService.Authorization authorization = connections.authorize(
                currentUser.require(),
                ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString());
        return new Responses.PlexAuthorizationResponse(authorization.authorizeUrl(),
                authorization.state(), authorization.pinId(), authorization.code(),
                "Sign in to Plex in your browser and allow Watch Guru. You come straight back here.");
    }

    /**
     * Finishes the sign-in if the user has approved it.
     *
     * <p>Answers with {@code connected: false} while they have not, so the app
     * can ask again. Completed only for the account that started the sign-in.
     */
    @PostMapping("/complete")
    @Operation(operationId = "completePlexAccount")
    public Responses.PlexAccountStatusResponse complete(@Valid @RequestBody Requests.CompletePlex request) {
        Optional<LinkedStreamingAccount> connected = connections.complete(
                currentUser.require(), request.state(), request.pinId(), request.code());
        // The first sync now rather than at the next app open -- the reason
        // somebody connects is to see their history arrive -- but in the
        // background, so the sign-in answers at once whatever the server does.
        connected.ifPresent(account -> {
            try {
                sync.syncSoon(account.getId());
            } catch (RuntimeException e) {
                // The sign-in worked; the next app open or the nightly run syncs.
                LoggerFactory.getLogger(PlexAccountController.class)
                        .warn("Could not start the first Plex sync for link {}: {}", account.getId(), e.toString());
            }
        });
        return status();
    }

    @GetMapping
    @Operation(operationId = "getPlexAccountStatus")
    public Responses.PlexAccountStatusResponse status() {
        Optional<LinkedStreamingAccount> account = connections.find(currentUser.require());
        List<Responses.SyncRunResponse> runs = account
                .map(a -> syncRuns.findTop10ByLinkedAccountIdOrderByStartedAtDesc(a.getId()).stream()
                        .map(mapper::toSyncRun)
                        .toList())
                .orElseGet(List::of);
        return new Responses.PlexAccountStatusResponse(
                account.map(a -> a.getCredentialRef() != null).orElse(false),
                account.map(PlexSyncService::signInExpired).orElse(false),
                account.map(mapper::toLinkedAccount).orElse(null),
                runs,
                account.map(a -> Responses.WatchlistSyncResponse.of(watchlistSync.stateOf(a), sync.isRunning(a.getId())))
                        .orElse(Responses.WatchlistSyncResponse.OFF));
    }

    /**
     * Turns two-way Watchlist sync with the Plex account's Watchlist on or
     * off (#307).
     *
     * <p>Off until the person turns it on, because it writes to their Plex
     * account. Turning it on starts the first sync in the background (a union
     * that removes nothing on either side) and answers at once; the status
     * says {@code watchlistSync.running} until it ends.
     */
    @PutMapping("/watchlist-sync")
    @Operation(operationId = "setPlexWatchlistSync")
    public Responses.PlexAccountStatusResponse setWatchlistSync(
            @Valid @RequestBody Requests.SetWatchlistSync request) {
        LinkedStreamingAccount account = connections.find(currentUser.require())
                .filter(a -> a.getCredentialRef() != null)
                .orElseThrow(() -> new PlexConnectionService.NotAvailableException(
                        "Plex is not signed in."));

        WatchlistSync state = watchlistSync.setEnabled(account, request.enabled());
        // Safe to ask for twice: a run already going is followed by one more.
        if (state.isEnabled() && state.getSyncedAt() == null) {
            sync.syncSoonOrAfter(account.getId());
        }
        return status();
    }

    /**
     * Starts a sync and answers at once.
     *
     * <p>A first sync of years of viewing takes minutes, longer than a request
     * may wait. The app follows the newest of the status's recent runs, whose
     * progress is updated as it reads. Asking while a sync is under way joins
     * it rather than starting a second.
     */
    @PostMapping("/sync")
    @Operation(operationId = "syncPlexAccount")
    public Responses.SyncResultResponse syncNow() {
        LinkedStreamingAccount account = connections.find(currentUser.require())
                .filter(LinkedStreamingAccount::isSyncable)
                .orElseThrow(() -> new PlexConnectionService.NotAvailableException(
                        "Plex is not signed in."));
        if (watchlistSync.isEnabled(account)) {
            // The run going may have read the Watchlist before the edits the
            // person wants sent: one more follows it (#307).
            sync.syncSoonOrAfter(account.getId());
        } else {
            sync.syncSoon(account.getId());
        }
        return new Responses.SyncResultResponse(0, 0, 0, List.of(), true);
    }

    /**
     * Reads the whole Plex history again, from the first viewing, and answers
     * at once; followed like {@code sync}.
     *
     * <p>For filling in what an earlier sync missed. Only adds: an episode or
     * film already watched is left as it is, not counted again as a rewatch,
     * and nothing is ever unwatched (#187). Asking while a sync is under way
     * starts right after that one.
     */
    @PostMapping("/full-sync")
    @Operation(operationId = "fullSyncPlexAccount")
    public Responses.SyncResultResponse fullSync() {
        LinkedStreamingAccount account = connections.find(currentUser.require())
                .filter(LinkedStreamingAccount::isSyncable)
                .orElseThrow(() -> new PlexConnectionService.NotAvailableException(
                        "Plex is not signed in."));
        sync.syncSoon(account.getId(), true);
        return new Responses.SyncResultResponse(0, 0, 0, List.of(), true);
    }

    /** Signs out at plex.tv and forgets the token here. */
    @DeleteMapping
    @Operation(operationId = "disconnectPlexAccount")
    public ResponseEntity<Void> disconnect() {
        connections.disconnect(currentUser.require());
        return ResponseEntity.noContent().build();
    }
}

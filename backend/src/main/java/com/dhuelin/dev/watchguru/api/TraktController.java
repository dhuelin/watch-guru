package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktConnectionService;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktSyncService;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktWatchlistSync;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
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
 * Connecting Trakt (#39).
 *
 * <p>The opposite shape to Plex, and worth the contrast: there, the user's own
 * server calls us and we hold nothing of theirs; here they authorise us to read
 * their history, and this service holds an access token on their behalf. That
 * token is sealed with a key from the deployment's configuration and never
 * reaches either app, which is why the OAuth exchange happens on the server.
 * Sign-in uses PKCE (#556): the verifier stays on the server, so a code caught
 * on its way through the browser or the app's URL scheme cannot be exchanged.
 *
 * <p>The flow is: {@code authorize} returns a Trakt URL (on auth.trakt.tv);
 * the app opens it in a browser session; Trakt redirects to the callback,
 * which redirects to the app's own scheme; the app posts the code and state
 * to {@code complete}.
 * The last hop is what makes it safe -- see {@link #complete}.
 *
 * <p>Trakt is the integration worth having, because other people solved the
 * hard part: anybody scrobbling from Plex, Kodi or Infuse already has their
 * whole viewing there, so one connection picks up every source they use.
 */
@RestController
@RequestMapping("/api/v1/me/streaming-accounts/trakt")
public class TraktController {

    private final TraktConnectionService connections;
    private final TraktSyncService sync;
    private final TraktWatchlistSync watchlistSync;
    private final SyncRunRepository syncRuns;
    private final CurrentUserService currentUser;
    private final ApiMapper mapper;

    public TraktController(TraktConnectionService connections,
                           TraktSyncService sync,
                           TraktWatchlistSync watchlistSync,
                           SyncRunRepository syncRuns,
                           CurrentUserService currentUser,
                           ApiMapper mapper) {
        this.connections = connections;
        this.sync = sync;
        this.watchlistSync = watchlistSync;
        this.syncRuns = syncRuns;
        this.currentUser = currentUser;
        this.mapper = mapper;
    }

    /**
     * Starts an authorisation and returns where to send the user.
     *
     * <p>The app opens this URL in a browser rather than a web view, so the
     * user can see the address bar says trakt.tv before typing a password
     * there. Nothing is connected until they come back through the callback.
     */
    @PostMapping("/authorize")
    @Operation(operationId = "authorizeTrakt")
    public Responses.TraktAuthorizationResponse authorize() {
        String url = connections.authorizeUrl(currentUser.require(), requestBaseUrl());
        return new Responses.TraktAuthorizationResponse(url,
                "Open this in a browser and approve. Trakt sends you back to the app, which "
                        + "finishes connecting.");
    }

    /**
     * Finishes an authorisation with the code Trakt returned.
     *
     * <p>Called by the app once the browser hands it the callback, and
     * authenticated with the app's own session. That is the check the browser
     * callback could never make: the flow is completed only for the account
     * that started it, so an authorisation link forwarded to somebody else
     * connects nothing.
     */
    @PostMapping("/complete")
    @Operation(operationId = "completeTrakt")
    public Responses.TraktStatusResponse complete(@Valid @RequestBody Requests.CompleteTrakt request) {
        connections.complete(currentUser.require(), request.state(), request.code(), requestBaseUrl());
        return status();
    }

    /** Whether Trakt is connected, and what the last few syncs did. */
    @GetMapping
    @Operation(operationId = "getTraktStatus")
    public Responses.TraktStatusResponse status() {
        Optional<LinkedStreamingAccount> account = connections.find(currentUser.require());

        List<Responses.SyncRunResponse> runs = account
                .map(a -> syncRuns.findTop10ByLinkedAccountIdOrderByStartedAtDesc(a.getId()).stream()
                        .map(mapper::toSyncRun)
                        .toList())
                .orElseGet(List::of);

        return new Responses.TraktStatusResponse(
                account.map(a -> a.getCredentialRef() != null).orElse(false),
                account.map(mapper::toLinkedAccount).orElse(null),
                runs,
                watchlistSyncOf(account.orElse(null)));
    }

    /**
     * Turns two-way Watchlist sync on or off (#305).
     *
     * <p>Off until the person turns it on, because it writes to their Trakt
     * account. Turning it on starts the first sync in the background (a union
     * that removes nothing on either side) and answers at once; the status
     * says {@code watchlistSync.running} until it ends.
     */
    @PutMapping("/watchlist-sync")
    @Operation(operationId = "setTraktWatchlistSync")
    public Responses.TraktStatusResponse setWatchlistSync(@Valid @RequestBody Requests.SetWatchlistSync request) {
        LinkedStreamingAccount account = connections.find(currentUser.require())
                .filter(a -> a.getCredentialRef() != null)
                .orElseThrow(() -> new TraktConnectionService.NotAvailableException(
                        "Trakt is not connected."));

        WatchlistSync state = watchlistSync.setEnabled(account, request.enabled());
        // Safe to ask for twice: a run already going is followed by one more.
        if (state.isEnabled() && state.getSyncedAt() == null) {
            sync.syncInBackground(account.getId());
        }
        return status();
    }

    private Responses.WatchlistSyncResponse watchlistSyncOf(LinkedStreamingAccount account) {
        if (account == null) {
            return Responses.WatchlistSyncResponse.OFF;
        }
        return Responses.WatchlistSyncResponse.of(watchlistSync.stateOf(account), sync.isRunning(account.getId()));
    }

    /**
     * Reads everything watched since the last sync, now.
     *
     * <p>The scheduled job does this every couple of hours; this is the button
     * for somebody who has just watched something and wants to see it appear.
     * It is also how the apps start the first sync after connecting: that one
     * answers after its first round, with {@code running} set, and reads the
     * rest of the history in the background.
     */
    @PostMapping("/sync")
    @Operation(operationId = "syncTrakt")
    public Responses.SyncResultResponse syncNow() {
        LinkedStreamingAccount account = connections.find(currentUser.require())
                .orElseThrow(() -> new TraktConnectionService.NotAvailableException(
                        "Trakt is not connected."));

        TraktSyncService.NowResult now = sync.syncNow(account);
        if (now.queued()) {
            // A run of this link is going; one more is queued after it, so
            // edits made since that run read the Watchlist are sent too. Or
            // this one read its first round of a long history and the rest
            // is read in the background (#410). Either way the apps follow
            // it through the status, and reload the library when it ends.
            return new Responses.SyncResultResponse(0, 0, 0, List.of(), true);
        }
        return now.result()
                .map(result -> new Responses.SyncResultResponse(
                        result.imported(), result.skipped(), result.failed(), result.problems()))
                // Empty: the connection could not be used at all; the reason
                // is on the link.
                .orElseGet(() -> new Responses.SyncResultResponse(0, 0, 0, List.of(), false));
    }

    /** Revokes the token at Trakt and forgets it here. */
    @DeleteMapping
    @Operation(operationId = "disconnectTrakt")
    public ResponseEntity<Void> disconnect() {
        connections.disconnect(currentUser.require());
        return ResponseEntity.noContent().build();
    }

    private String requestBaseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
    }
}

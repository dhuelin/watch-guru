package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.config.PlexProperties;
import com.dhuelin.dev.watchguru.config.PublicUrlProperties;
import com.dhuelin.dev.watchguru.security.credentials.EncryptedCredentialStore;
import com.dhuelin.dev.watchguru.security.credentials.StoredCredentialRepository;
import com.dhuelin.dev.watchguru.security.oauth.OAuthStateService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistSyncEngine;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Signing in with Plex, so a server's history can be read without Plex Pass.
 *
 * <p>The webhook ({@code MediaServerLinkService}) is the better shape and stays
 * the first choice: the user's server calls us and we hold nothing of theirs.
 * But Plex only sends webhooks for Plex Pass subscribers, and most Plex users
 * are not. For them the only way in is to be allowed to ask, which means
 * holding a Plex token -- sealed like the Trakt token, never shown to either
 * app, and signed out at plex.tv on disconnect.
 *
 * <p>Plex's sign-in is a PIN the user approves on plex.tv. There is no code to
 * exchange and no client secret: once approved, the PIN itself carries the
 * token. That makes the binding between the PIN and the user who asked for it
 * the whole security of the flow, so the PIN's id is part of the state's
 * provider name and is checked against the signed-in caller every time.
 */
@Service
public class PlexConnectionService {

    private static final Logger log = LoggerFactory.getLogger(PlexConnectionService.class);

    public static final String SLUG = "plex-account";
    public static final String CALLBACK_PATH = "/api/v1/streaming/plex/callback";
    private static final String STATE_PREFIX = "plex:";

    private final LinkedStreamingAccountRepository accounts;
    private final StreamingServiceRepository services;
    private final OAuthStateService oauthStates;
    private final EncryptedCredentialStore credentials;
    private final PlexClient plex;
    private final PlexProperties properties;
    private final PublicUrlProperties urls;
    private final Clock clock;
    private final StoredCredentialRepository storedCredentials;
    private final WatchlistSyncEngine watchlistSync;

    public PlexConnectionService(LinkedStreamingAccountRepository accounts,
                                 StreamingServiceRepository services,
                                 OAuthStateService oauthStates,
                                 EncryptedCredentialStore credentials,
                                 PlexClient plex,
                                 PlexProperties properties,
                                 PublicUrlProperties urls,
                                 Clock clock,
                                 StoredCredentialRepository storedCredentials,
                                 WatchlistSyncEngine watchlistSync) {
        this.accounts = accounts;
        this.services = services;
        this.oauthStates = oauthStates;
        this.credentials = credentials;
        this.plex = plex;
        this.properties = properties;
        this.urls = urls;
        this.clock = clock;
        this.storedCredentials = storedCredentials;
        this.watchlistSync = watchlistSync;
    }

    /** Raised when a sign-in cannot start or cannot finish as asked. */
    public static class NotAvailableException extends RuntimeException {
        public NotAvailableException(String message) {
            super(message);
        }
    }

    /**
     * A sign-in in progress.
     *
     * @param authorizeUrl where the user approves, on plex.tv
     * @param state        proves to {@link #complete} that the caller started it
     * @param pinId        the PIN on plex.tv
     * @param code         the PIN's code, which plex.tv wants when asked about it
     */
    public record Authorization(String authorizeUrl, String state, long pinId, String code) {
    }

    @Transactional
    public Authorization authorize(AppUser user, String requestBaseUrl) {
        if (!credentials.isConfigured()) {
            throw new NotAvailableException(
                    "This server cannot store third-party credentials safely, so Plex cannot be "
                            + "connected here.");
        }
        PlexResponses.Pin pin = plex.createPin();
        String state = oauthStates.issue(user.getId(), STATE_PREFIX + pin.id(), properties.pinTtl());

        // The parameters go in the fragment, after "#?", because that is where
        // Plex's sign-in page reads them. The nested context key is literal.
        String url = properties.authAppUrl() + "#?"
                + "clientID=" + encode(properties.clientIdentifier())
                + "&code=" + encode(pin.code())
                + "&context%5Bdevice%5D%5Bproduct%5D=" + encode(properties.product())
                + forwardUrl(requestBaseUrl).map(forward -> "&forwardUrl=" + encode(forward)).orElse("");
        return new Authorization(url, state, pin.id(), pin.code());
    }

    /**
     * Finishes a sign-in once the user has approved it.
     *
     * @return the connected account, or empty while the user has not approved
     *         yet -- the app asks again
     * @throws NotAvailableException when the state does not name this caller
     *         and this PIN, or the PIN has expired. A state presented by
     *         another Watch Guru account is spent on the spot, so it cannot be
     *         finished by either of them. What this cannot stop is the PIN
     *         flow's own weakness, shared by every app that uses it: somebody
     *         who sends a victim their own plex.tv approval page and gets it
     *         approved reads the victim's history. Plex's page names the app
     *         asking, and the app shows which Plex account is signed in.
     */
    @Transactional(noRollbackFor = NotAvailableException.class)
    public Optional<LinkedStreamingAccount> complete(AppUser caller, String state, long pinId, String code) {
        String provider = STATE_PREFIX + pinId;
        Optional<Long> started = oauthStates.peek(state, provider);
        if (started.isEmpty()) {
            // Already finished by an earlier call -- an app that asked twice,
            // or was interrupted after the answer -- is not a failure: the
            // link it made is the answer.
            // Only a token stored within this sign-in's lifetime: an older one
            // is not what this state finished, and answering with it would
            // turn a failed sign-in to another Plex account into a false
            // success. The credential's own time, because the link's changes
            // with every sync and the token's only when a sign-in stores it.
            Instant since = clock.instant().minus(properties.pinTtl());
            Optional<LinkedStreamingAccount> existing = find(caller)
                    .filter(a -> a.getCredentialRef() != null && a.getStatus() != LinkStatus.DISCONNECTED)
                    .filter(a -> !PlexSyncService.signInExpired(a))
                    .filter(a -> storedCredentials.findByCredentialRef(a.getCredentialRef())
                            .map(c -> c.getUpdatedAt() != null && c.getUpdatedAt().isAfter(since))
                            .orElse(false));
            if (existing.isPresent()) {
                return existing;
            }
            throw restart();
        }
        Long userId = started.get();
        if (!userId.equals(caller.getId())) {
            oauthStates.redeem(state, provider);
            log.warn("A Plex sign-in started by user {} was presented by user {}", userId, caller.getId());
            throw restart();
        }

        PlexResponses.Pin pin = plex.checkPin(pinId, code).orElse(null);
        if (pin == null) {
            oauthStates.redeem(state, provider);
            throw restart();
        }
        if (pin.authToken() == null || pin.authToken().isBlank()) {
            return Optional.empty();
        }
        oauthStates.redeem(state, provider);

        String token = pin.authToken();
        PlexResponses.User plexUser = plex.user(token);
        String label = plexUser.username() != null ? plexUser.username() : plexUser.title();

        StreamingService service = services.findBySlug(SLUG)
                .orElseThrow(() -> NotFoundException.of("StreamingService", SLUG));
        LinkedStreamingAccount account = accounts
                .findByUserIdAndStreamingServiceId(caller.getId(), service.getId())
                .orElseGet(() -> new LinkedStreamingAccount(caller, service));

        if (account.getCredentialRef() == null) {
            account.setCredentialRef(credentials.store(token));
        } else {
            credentials.replace(account.getCredentialRef(), token);
        }
        if (!Objects.equals(account.getAccountLabel(), label)) {
            // A different Plex account is different servers and a different
            // history; the old cursor would skip the start of it.
            account.setLastSyncCursor(null);
        }
        account.setAccountLabel(label);
        account.setStatus(LinkStatus.CONNECTED);
        account.setSyncEnabled(true);
        account.setLastSyncError(null);
        return Optional.of(accounts.save(account));
    }

    /** Signs out at plex.tv while the token is still readable, then forgets it. */
    @Transactional
    public void disconnect(AppUser user) {
        accounts.findByUserIdAndStreamingServiceSlug(user.getId(), SLUG).ifPresent(account -> {
            tokenFor(account).ifPresent(plex::signOut);
            credentials.delete(account.getCredentialRef());
            account.setCredentialRef(null);
            account.setSyncEnabled(false);
            account.setStatus(LinkStatus.DISCONNECTED);
            accounts.save(account);
            // Off, and the snapshot forgotten: a later sign-in starts with the
            // switch off and, once on, with a union (#307).
            watchlistSync.setEnabled(account, false);
        });
    }

    @Transactional(readOnly = true)
    public Optional<LinkedStreamingAccount> find(AppUser user) {
        return accounts.findByUserIdAndStreamingServiceSlug(user.getId(), SLUG);
    }

    /** The account's Plex token, if this deployment can still open it. */
    public Optional<String> tokenFor(LinkedStreamingAccount account) {
        return credentials.read(account.getCredentialRef());
    }

    /**
     * Where the browser goes after approving: a page here that hands over to
     * the app. Without one Plex just stays on its own site, and the user has to
     * find their way back.
     */
    private Optional<String> forwardUrl(String requestBaseUrl) {
        String base = urls.trimmed() != null ? urls.trimmed() : requestBaseUrl;
        return Optional.ofNullable(base).map(b -> b + CALLBACK_PATH);
    }

    private static NotAvailableException restart() {
        return new NotAvailableException(
                "That Plex sign-in is not valid any more. Start again from the app.");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}

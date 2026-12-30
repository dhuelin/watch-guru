package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.config.PublicUrlProperties;
import com.dhuelin.dev.watchguru.config.TraktProperties;
import com.dhuelin.dev.watchguru.security.credentials.EncryptedCredentialStore;
import com.dhuelin.dev.watchguru.security.oauth.OAuthStateService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * Authorising Trakt, and keeping that authorisation usable.
 *
 * <p>The OAuth exchange happens here and not on the phone. Trakt signs users in
 * with PKCE (#556): the code verifier is made and kept here, and only its
 * challenge goes on the authorisation, so a code caught on its way through the
 * browser or the app's URL scheme cannot be exchanged by whoever caught it.
 * The tokens never reach the apps either: they only ever see a URL to open
 * and, later, whether it worked.
 */
@Service
public class TraktConnectionService {

    private static final Logger log = LoggerFactory.getLogger(TraktConnectionService.class);

    /** How often a renewed pair is written before giving up; see {@link #keep}. */
    private static final int STORE_ATTEMPTS = 3;

    public static final String TRAKT_SLUG = "trakt";
    public static final String CALLBACK_PATH = "/api/v1/streaming/trakt/callback";

    private final LinkedStreamingAccountRepository accounts;
    private final StreamingServiceRepository services;
    private final AppUserRepository users;
    private final OAuthStateService oauthStates;
    private final EncryptedCredentialStore credentials;
    private final TraktClient trakt;
    private final TraktProperties properties;
    private final PublicUrlProperties urls;
    private final JsonMapper json;
    private final Clock clock;
    private final TraktWatchlistSync watchlistSync;

    public TraktConnectionService(LinkedStreamingAccountRepository accounts,
                                  StreamingServiceRepository services,
                                  AppUserRepository users,
                                  OAuthStateService oauthStates,
                                  EncryptedCredentialStore credentials,
                                  TraktClient trakt,
                                  TraktProperties properties,
                                  PublicUrlProperties urls,
                                  JsonMapper json,
                                  Clock clock,
                                  TraktWatchlistSync watchlistSync) {
        this.watchlistSync = watchlistSync;
        this.accounts = accounts;
        this.services = services;
        this.users = users;
        this.oauthStates = oauthStates;
        this.credentials = credentials;
        this.trakt = trakt;
        this.properties = properties;
        this.urls = urls;
        this.json = json;
        this.clock = clock;
    }

    /** Raised before an authorisation starts, never after. */
    public static class NotAvailableException extends RuntimeException {
        public NotAvailableException(String message) {
            super(message);
        }
    }

    /**
     * Where to send the user to authorise.
     *
     * <p>Refuses up front when this deployment has no Trakt application or no
     * key to seal the token with. Discovering either after the user has
     * granted access means they authorised something that then threw the token
     * away, and the only visible symptom is a connection that never works.
     */
    @Transactional
    public String authorizeUrl(AppUser user, String requestBaseUrl) {
        if (!properties.isConfigured()) {
            throw new NotAvailableException(
                    "This server has no Trakt application configured, so Trakt cannot be connected here.");
        }
        if (!credentials.isConfigured()) {
            throw new NotAvailableException(
                    "This server cannot store third-party credentials safely, so Trakt cannot be "
                            + "connected here.");
        }

        String verifier = OAuthStateService.newCodeVerifier();
        String state = oauthStates.issue(user.getId(), TRAKT_SLUG, properties.stateTtl(), verifier);
        return UriComponentsBuilder.fromUriString(properties.authorizeUrl())
                .queryParam("response_type", "code")
                .queryParam("client_id", properties.clientId())
                .queryParam("redirect_uri", redirectUri(requestBaseUrl))
                .queryParam("state", state)
                .queryParam("code_challenge", OAuthStateService.codeChallenge(verifier))
                .queryParam("code_challenge_method", "S256")
                .build()
                .toUriString();
    }

    /**
     * Where the browser is sent after Trakt, to hand the result to the app.
     *
     * <p>The callback cannot finish the flow itself. The state says which user
     * <em>started</em> it, but nothing says the browser that came back belongs
     * to that user: somebody could start a flow on their own account, send the
     * authorisation link to somebody else, and -- once that person approved at
     * Trakt -- have that person's Trakt history connected to the sender's
     * library. Only the signed-in app knows who is holding the phone, so the
     * code goes to the app and the app finishes with its own session.
     */
    public String appCallbackUri(String code, String state) {
        return UriComponentsBuilder.fromUriString(properties.appCallbackUri())
                .queryParam("code", code)
                .queryParam("state", state)
                .encode()
                .build()
                .toUriString();
    }

    /**
     * Finishes a flow, for the signed-in user who started it.
     *
     * @return the connected account
     * @throws NotAvailableException when the state does not name this user --
     *         unknown, expired, replayed, forged, or started by somebody
     *         else's account, all of which are one answer to whoever is asking.
     *         The state is spent either way, so a link that reached the wrong
     *         person cannot be tried again by the right one
     */
    // noRollbackFor, or the refusal would roll back the state's deletion and
    // leave it redeemable: the "spent either way" above depends on it.
    @Transactional(noRollbackFor = NotAvailableException.class)
    public LinkedStreamingAccount complete(AppUser caller, String state, String code, String requestBaseUrl) {
        OAuthStateService.Redeemed flow = oauthStates.redeemFlow(state, TRAKT_SLUG)
                .orElseThrow(() -> new NotAvailableException(
                        "That authorisation link is not valid any more. Start again from the app."));
        Long userId = flow.userId();
        if (!userId.equals(caller.getId())) {
            log.warn("A Trakt authorisation started by user {} was presented by user {}",
                    userId, caller.getId());
            throw new NotAvailableException(
                    "That authorisation link is not valid any more. Start again from the app.");
        }

        AppUser user = users.findById(userId)
                .orElseThrow(() -> NotFoundException.of("User", userId));
        StreamingService service = services.findBySlug(TRAKT_SLUG)
                .orElseThrow(() -> NotFoundException.of("StreamingService", TRAKT_SLUG));

        TraktResponses.Token token = trakt.exchange(code, redirectUri(requestBaseUrl), flow.codeVerifier());
        String traktAccount = trakt.account(token.accessToken()).orElse(null);
        TraktTokens tokens = TraktTokens.from(token, traktAccount, clock.instant());

        LinkedStreamingAccount account = accounts
                .findByUserIdAndStreamingServiceId(user.getId(), service.getId())
                .orElseGet(() -> new LinkedStreamingAccount(user, service));

        // Stored anew and never over the old pair: by the reference a sync
        // under way tells that the link is no longer the connection it
        // started with, and keeps what it finds out about the old one to itself.
        String previousRef = account.getCredentialRef();
        TraktTokens previous = tokensFor(account).orElse(null);
        account.setCredentialRef(credentials.store(write(tokens)));
        if (previousRef != null) {
            credentials.delete(previousRef);
        }
        account.setStatus(LinkStatus.CONNECTED);
        account.setSyncEnabled(true);
        account.setLastSyncError(null);
        String before = previous == null ? null : previous.account();
        if (traktAccount != null && traktAccount.equals(before)) {
            // The same account: the cursor stays, so authorising again after
            // an expired token does not read the whole history once more.
            return accounts.save(account);
        }
        // Another Trakt account, or no telling: the older history of another
        // one would never be asked for from this cursor (#501). What is
        // recorded already is recognised by Trakt's ids.
        account.setLastSyncCursor(null);
        LinkedStreamingAccount saved = accounts.save(account);
        if (previousRef != null) {
            // Nor is another account's watchlist written to unasked; see disconnect.
            watchlistSync.setEnabled(saved, false);
        }
        if (traktAccount != null && before != null) {
            // Known to be somebody else's: nobody could end that access later.
            // Not when it may be the same account, whose new access could end with it.
            revokeOnceStored(previous.accessToken());
        }
        return saved;
    }

    /**
     * Only after the commit: a sync under way that is refused with the old
     * token until then writes that on the link, and this transaction would
     * fail on it, with the old access gone and the new one not kept.
     */
    private void revokeOnceStored(String accessToken) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                trakt.revoke(accessToken);
            }
        });
    }

    /**
     * Forgets the connection, telling Trakt first.
     *
     * <p>Order matters: the token is revoked at Trakt while it is still
     * readable, and only then deleted here. The other way round would leave a
     * live token at Trakt that nobody can revoke any more.
     */
    @Transactional
    public void disconnect(AppUser user) {
        accounts.findByUserIdAndStreamingServiceSlug(user.getId(), TRAKT_SLUG).ifPresent(account -> {
            tokensFor(account).ifPresent(tokens -> trakt.revoke(tokens.accessToken()));

            credentials.delete(account.getCredentialRef());
            account.setCredentialRef(null);
            account.setSyncEnabled(false);
            // The next connection may be another Trakt account, whose older
            // history would never be asked for (#501). The same account's is
            // read again, and recognised by Trakt's ids.
            account.setLastSyncCursor(null);
            account.setStatus(LinkStatus.DISCONNECTED);
            accounts.save(account);
            // A reconnect starts with the watchlist switch off (#305): it may
            // be a different Trakt account, which must not be written to unasked.
            // Turned off rather than deleted, so the row's version keeps rising
            // and a run still going cannot write its result over a new one.
            watchlistSync.setEnabled(account, false);
        });
    }

    @Transactional(readOnly = true)
    public Optional<LinkedStreamingAccount> find(AppUser user) {
        return accounts.findByUserIdAndStreamingServiceSlug(user.getId(), TRAKT_SLUG);
    }

    /**
     * A usable access token, renewing it when it is close to expiry.
     *
     * <p>Renewal writes the new pair back before the caller uses it: Trakt
     * issues a new refresh token each time, and a refresh whose result was not
     * stored leaves the connection holding a refresh token that has already
     * been spent.
     *
     * <p>Not in a transaction of its own, on purpose. The read and the write
     * each have theirs in the credential store, and the call to Trakt sits
     * between them: inside one transaction it held a database connection for
     * as long as Trakt took to answer, and a commit that failed afterwards
     * lost a pair Trakt had already issued. What is left of that risk is the
     * write itself failing, which {@link #keep} tries more than once.
     *
     * <p>Renewal starts hours before the token ends, so a renewal Trakt
     * cannot serve just now costs nothing: the token in hand is used for as
     * long as it is valid, and the next run asks again.
     *
     * @throws TraktException when Trakt did not renew it and the token in
     *                        hand is no use any more; whether to reconnect or
     *                        to try later is in
     *                        {@link TraktException#isAuthFailure()}
     */
    public Optional<String> accessTokenFor(LinkedStreamingAccount account) {
        Optional<TraktTokens> stored = tokensFor(account);
        if (stored.isEmpty()) {
            return Optional.empty();
        }
        TraktTokens tokens = stored.get();
        Instant now = clock.instant();
        if (!tokens.needsRenewal(now)) {
            return Optional.of(tokens.accessToken());
        }
        boolean stillValid = tokens.accessToken() != null && !tokens.isExpired(now);
        if (tokens.refreshToken() == null) {
            return stillValid ? Optional.of(tokens.accessToken()) : Optional.empty();
        }

        TraktTokens renewed;
        try {
            renewed = TraktTokens.from(
                    trakt.refresh(tokens.refreshToken(), redirectUri(null)), tokens.account(), clock.instant());
        } catch (TraktException e) {
            if (stillValid && !e.isAuthFailure()) {
                log.info("Trakt did not renew the access of link {} just now ({}); "
                        + "using the token it has, valid until {}",
                        account.getId(), e.getMessage(), tokens.expiresAt());
                return Optional.of(tokens.accessToken());
            }
            throw e;
        }
        keep(account, renewed);
        return Optional.of(renewed.accessToken());
    }

    /**
     * Stores a renewed pair, trying again when the write fails.
     *
     * <p>By now Trakt has spent the old refresh token, so this pair is the
     * only one that works. A database that hiccups once must not cost the
     * user their connection; one that stays down does, and that is said
     * loudly, because the next renewal will be refused and the user asked to
     * connect again.
     */
    private void keep(LinkedStreamingAccount account, TraktTokens renewed) {
        String sealed = write(renewed);
        for (int attempt = 1; ; attempt++) {
            try {
                credentials.replace(account.getCredentialRef(), sealed);
                return;
            } catch (RuntimeException e) {
                if (attempt == STORE_ATTEMPTS) {
                    log.error("Trakt renewed the access of link {}, but the new tokens could not be "
                            + "stored after {} attempts. Its old refresh token is spent, so this link "
                            + "will need connecting again.", account.getId(), attempt, e);
                    throw e;
                }
                log.warn("Could not store the renewed Trakt tokens of link {} (attempt {}): {}",
                        account.getId(), attempt, e.toString());
            }
        }
    }

    private Optional<TraktTokens> tokensFor(LinkedStreamingAccount account) {
        return credentials.read(account.getCredentialRef()).flatMap(this::read);
    }

    /**
     * Where Trakt sends the user back.
     *
     * <p>The configured value wins, because it has to match the application
     * registration character for character; only then the public base URL, and
     * only then the request's own. An exchange sent with a different redirect
     * than the authorisation is refused by Trakt, so this must produce the same
     * answer in both halves of the flow -- which is why the request is the last
     * resort rather than the first.
     */
    private String redirectUri(String requestBaseUrl) {
        if (properties.redirectUri() != null && !properties.redirectUri().isBlank()) {
            return properties.redirectUri().trim();
        }
        String base = urls.trimmed() != null ? urls.trimmed() : requestBaseUrl;
        if (base == null) {
            throw new NotAvailableException(
                    "This server does not know its own public address, so Trakt cannot send anybody "
                            + "back to it. Set WATCH_GURU_PUBLIC_BASE_URL.");
        }
        return base + CALLBACK_PATH;
    }

    private String write(TraktTokens tokens) {
        return json.writeValueAsString(tokens);
    }

    private Optional<TraktTokens> read(String value) {
        try {
            return Optional.of(json.readValue(value, TraktTokens.class));
        } catch (JacksonException e) {
            // Sealed by an older shape of this record, or corrupt. Either way
            // the connection is finished; the user reconnects.
            log.warn("Stored Trakt tokens could not be read: {}", e.getMessage());
            return Optional.empty();
        }
    }
}

package com.dhuelin.dev.watchguru.security.apple;

import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * Ends an account's Sign in with Apple when the account is deleted, which
 * Apple requires of every app that offers both (#419).
 *
 * <p>Ending it takes a token of Apple's, and Apple gives one out only for the
 * authorisation code of a sign-in, within five minutes of it. So the token is
 * fetched when somebody signs in and kept, sealed, for the day they leave.
 *
 * <p>Nothing here may cost anybody a sign-in or a deletion. Apple being slow
 * or saying no is a line in the log.
 */
@Service
public class AppleAuthorizationService {

    private static final Logger log = LoggerFactory.getLogger(AppleAuthorizationService.class);

    static final String ISSUER = "https://appleid.apple.com";

    /** Far above what Apple sends. A longer one is left out rather than refused with the sign-in. */
    private static final int MAX_CODE_LENGTH = 4096;

    private final AppleTokenClient apple;
    private final AppleAuthorizationStore store;
    private final TrustedIssuers trustedIssuers;
    private final AppUserRepository users;

    public AppleAuthorizationService(AppleTokenClient apple, AppleAuthorizationStore store,
                                     TrustedIssuers trustedIssuers, AppUserRepository users) {
        this.apple = apple;
        this.store = store;
        this.trustedIssuers = trustedIssuers;
        this.users = users;
        if (apple.isConfigured() && !store.isConfigured()) {
            log.error("Sign in with Apple: a key is set, but watch-guru.credentials.secret is not, so no token can "
                    + "be kept. Until then deleting an account does not end its authorisation at Apple.");
        }
    }

    /**
     * Fetches and keeps the token of a sign-in that has just succeeded.
     *
     * <p>Part of the sign-in request rather than work for later: the app gets
     * its session only once this is done, so it cannot ask for the account to
     * be deleted while the token is still on its way.
     *
     * @param providerToken the identity token the session was made from
     * @param code          the code that came with it, or null from an app
     *                      that does not send one
     */
    public void remember(String providerToken, String code) {
        if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH
                || !apple.isConfigured() || !store.isConfigured()) {
            return;
        }
        try {
            Jwt signIn = trustedIssuers.verify(providerToken);
            if (signIn.getIssuer() == null || !ISSUER.equals(signIn.getIssuer().toString())) {
                return;
            }
            Optional<AppUser> user = users.findByAuthSubject(CurrentUserService.namespacedSubject(signIn));
            if (user.isEmpty()) {
                return;
            }
            // The verified audience, so always one of our own clients.
            String clientId = signIn.getAudience().getFirst();
            AppleTokenClient.Tokens tokens = apple.exchange(code, clientId);
            if (tokens == null || tokens.refreshToken() == null || tokens.idToken() == null) {
                log.warn("Apple's answer for account {} held no refresh token", user.get().getId());
                return;
            }
            // The code is whatever the caller sent. Only the token that comes
            // back says whose it is.
            Jwt answer = trustedIssuers.verify(tokens.idToken());
            if (!signIn.getSubject().equals(answer.getSubject())) {
                log.warn("The Apple code sent for account {} belongs to another Apple account; not kept",
                        user.get().getId());
                return;
            }
            if (!store.save(user.get().getId(), clientId, tokens.refreshToken())) {
                // Deleted from another device meanwhile: end this one as well.
                apple.revoke(tokens.refreshToken(), clientId);
            }
        } catch (RuntimeException e) {
            log.warn("Could not keep Apple's token for a sign-in, so deleting that account will not end it at "
                    + "Apple until its next Apple sign-in: {}", e.toString());
        }
    }

    /**
     * Deletes the account and then ends every Sign in with Apple it had. In
     * that order, so that nothing Apple does or fails to do can keep the
     * account; the tokens are out of the database by then and are forgotten
     * whatever Apple answers.
     *
     * @param deleteAccount removes the account's row, within the transaction
     *                      that takes its tokens
     */
    public void deleteAndRevoke(AppUser user, Runnable deleteAccount) {
        List<AppleAuthorizationStore.Authorization> held = store.takeAndDelete(user.getId(), deleteAccount);
        for (AppleAuthorizationStore.Authorization authorization : held) {
            if (authorization.refreshToken() == null || !apple.isConfigured()) {
                log.warn("Account {} is deleted without ending its Sign in with Apple through {}: {}",
                        user.getId(), authorization.clientId(),
                        apple.isConfigured() ? "its token could not be opened" : "no Apple key is configured");
                continue;
            }
            try {
                apple.revoke(authorization.refreshToken(), authorization.clientId());
            } catch (RuntimeException e) {
                log.warn("Apple did not end the Sign in with Apple of account {} through {}: {}",
                        user.getId(), authorization.clientId(), e.toString());
            }
        }
    }
}

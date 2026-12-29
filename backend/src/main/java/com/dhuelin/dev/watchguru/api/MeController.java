package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.security.apple.AppleAuthorizationService;
import com.dhuelin.dev.watchguru.streaming.plex.PlexConnectionService;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktConnectionService;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import io.swagger.v3.oas.annotations.Operation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;

/**
 * The signed-in user's own profile.
 *
 * <p>There is no endpoint for creating a user: an account comes into existence
 * the first time a valid token arrives, so there is nothing for a client to
 * call. Nor is there a way to read another user's profile.
 */
@RestController
@RequestMapping("/api/v1/me")
public class MeController {

    private static final Logger log = LoggerFactory.getLogger(MeController.class);

    private final CurrentUserService currentUser;
    private final AppUserRepository users;
    private final ApiMapper mapper;
    private final TraktConnectionService trakt;
    private final PlexConnectionService plex;
    private final AppleAuthorizationService apple;

    public MeController(CurrentUserService currentUser,
                        AppUserRepository users,
                        ApiMapper mapper,
                        TraktConnectionService trakt,
                        PlexConnectionService plex,
                        AppleAuthorizationService apple) {
        this.currentUser = currentUser;
        this.users = users;
        this.mapper = mapper;
        this.trakt = trakt;
        this.plex = plex;
        this.apple = apple;
    }

    @GetMapping
    @Operation(operationId = "getProfile")
    public Responses.UserResponse me() {
        return mapper.toUser(currentUser.require());
    }

    /**
     * Updates the profile fields a user controls.
     *
     * <p>Region is not cosmetic: it decides which streaming offers are shown.
     * Language is stored and returned but decides nothing yet. The catalogue's
     * text follows the language each request asks for in Accept-Language,
     * which is the app's own and so changes with the phone's settings; a
     * stored preference would lag behind it. The stored value is kept for
     * what has no request to read from, such as push notification text.
     *
     * <p>Display name matters more than it looks. Sign in with Apple returns a
     * name only in the first authorisation response and never in the token, so
     * for most Apple users the name is a placeholder until the app sends the
     * one it captured at sign-in.
     */
    @PatchMapping
    @Operation(operationId = "updateProfile")
    public Responses.UserResponse update(@Valid @RequestBody Requests.UpdateProfile request) {
        AppUser user = currentUser.require();
        // Trimmed, and a blank one ignored: the column is NOT NULL and the
        // profile has to show something. The apps refuse a blank name before
        // it gets here, so this only guards against a client that does not.
        if (request.displayName() != null && !request.displayName().isBlank()) {
            user.setDisplayName(request.displayName().strip());
        }
        if (request.region() != null) {
            user.setRegion(request.region().toUpperCase(Locale.ROOT));
        }
        if (request.language() != null) {
            user.setLanguage(request.language());
        }
        if (request.timeZone() != null) {
            user.setTimeZone(request.timeZone());
        }
        return mapper.toUser(users.save(user));
    }

    /**
     * Deletes the account and everything in it, irreversibly.
     *
     * <p>Required by both app stores for any app that lets a user create an
     * account, and it has to be a real delete: watchlist, episode progress,
     * watch history and linked accounts all go with it, by database cascade.
     *
     * <p>A cascade is not enough on its own. A Trakt token is a credential of
     * somebody else's held at Trakt as well as here, and deleting our copy
     * would strand a live one there that nobody can revoke any more -- the
     * same failure
     * {@link TraktConnectionService#disconnect(AppUser) disconnect} orders
     * itself to avoid. So it is revoked first, and only then is the row it
     * lives in deleted.
     */
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteAccount")
    public void deleteAccount() {
        AppUser user = currentUser.require();
        revokeThirdPartyTokens(user);
        currentUser.deleteCurrentUser();
    }

    /**
     * Revokes what this account holds elsewhere, without letting that stand in
     * the way of the delete.
     *
     * <p>Trakt being unreachable must not leave somebody unable to delete
     * their account; an unrevoked token expires on Trakt's own schedule, which
     * is a far smaller harm than a delete that refuses to happen. The failure
     * is logged rather than swallowed silently, because it is the one case
     * where a token outlives the account that owned it.
     */
    private void revokeThirdPartyTokens(AppUser user) {
        try {
            trakt.disconnect(user);
        } catch (RuntimeException e) {
            log.warn("Could not revoke the Trakt token for account {} before deleting it. "
                    + "Deleting anyway; the token will expire on Trakt's schedule.",
                    user.getId(), e);
        }
        try {
            plex.disconnect(user);
        } catch (RuntimeException e) {
            log.warn("Could not sign out the Plex token for account {} before deleting it. "
                    + "Deleting anyway; it can be removed under Authorized Devices at plex.tv.",
                    user.getId(), e);
        }
        try {
            apple.revokeAll(user);
        } catch (RuntimeException e) {
            log.warn("Could not end the Sign in with Apple of account {} before deleting it. "
                    + "Deleting anyway; it can be removed under Sign in with Apple in the "
                    + "person's Apple Account settings.",
                    user.getId(), e);
        }
    }
}

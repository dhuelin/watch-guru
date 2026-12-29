package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.security.apple.AppleAuthorizationService;
import com.dhuelin.dev.watchguru.security.password.PasswordAuthService;
import com.dhuelin.dev.watchguru.security.session.SessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;

/**
 * Turning a provider sign-in into a session, and keeping it alive.
 *
 * <p>These are the only routes that do not require a bearer token, because they
 * are how a bearer token is obtained. Each verifies its own credential from the
 * request body.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Exchanging a provider sign-in for a session")
public class AuthController {

    private final SessionService sessions;
    private final PasswordAuthService passwords;
    private final ContentLanguage language;
    private final AppleAuthorizationService apple;

    public AuthController(SessionService sessions, PasswordAuthService passwords, ContentLanguage language,
                          AppleAuthorizationService apple) {
        this.sessions = sessions;
        this.passwords = passwords;
        this.language = language;
        this.apple = apple;
    }

    /**
     * Starts signing up with an email address and a password (#213).
     *
     * <p>Only mails a six-digit code; the account exists once the code comes
     * back to {@code /password/verify}. The same answer whether or not the
     * address has an account: that is the owner's to learn, by mail.
     */
    @PostMapping("/password/sign-up")
    @Operation(operationId = "signUpWithPassword",
            summary = "Mail a code to finish signing up with email and password",
            description = "Checks the password (8 or more characters) and mails a six-digit code to the "
                    + "address, in the language of Accept-Language. Answers 202 whether or not the "
                    + "address already has an account. The code belongs to the app that asked: send "
                    + "the SHA-256 of a random value as the challenge, and the value itself with the "
                    + "code. An address is sent a limited number of codes in an hour and in a day; "
                    + "past that the answer is 429 (code too_many_codes).")
    public ResponseEntity<Void> signUp(@Valid @RequestBody Requests.PasswordSignUp request) {
        passwords.signUp(request.email(), request.password(), request.challenge(), mailLanguage());
        return ResponseEntity.accepted().build();
    }

    /** Finishes signing up with the mailed code, and signs in. */
    @PostMapping("/password/verify")
    @Operation(operationId = "verifyEmail",
            summary = "Finish signing up with the mailed code",
            description = "Creates the account and returns a session. Send the password the sign-up "
                    + "was started with and the verifier its challenge was made from: the code is "
                    + "checked together with both. The code works for 15 minutes and 3 tries. An "
                    + "address that has an account by now answers 409 (code account_conflict).")
    public ResponseEntity<Responses.SessionResponse> verify(@Valid @RequestBody Requests.VerifyEmail request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(
                passwords.verify(request.email(), request.code(), request.password(), request.verifier())));
    }

    /** Signs in with an email address and a password. */
    @PostMapping("/password/session")
    @Operation(operationId = "signInWithPassword",
            summary = "Sign in with email and password",
            description = "Returns a session. A wrong password and an unknown address are the same 401 "
                    + "(code invalid_credentials). Failures are counted per address and client, and "
                    + "per address; past the limit the answer is 429 (code too_many_attempts) with "
                    + "Retry-After.")
    public ResponseEntity<Responses.SessionResponse> signIn(
            @Valid @RequestBody Requests.PasswordCredentials request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(toResponse(passwords.signIn(request.email(), request.password())));
    }

    /** Mails a code to set a new password. The same answer for every address. */
    @PostMapping("/password/reset")
    @Operation(operationId = "requestPasswordReset",
            summary = "Mail a code to set a new password",
            description = "Mails a six-digit code if the address has an account. Answers 202 either way. "
                    + "The challenge and the limit on codes are those of signing up.")
    public ResponseEntity<Void> requestReset(@Valid @RequestBody Requests.PasswordResetRequest request) {
        passwords.requestReset(request.email(), request.challenge(), mailLanguage());
        return ResponseEntity.accepted().build();
    }

    /** Sets a new password with the mailed code, ends every other session, and signs in. */
    @PostMapping("/password/reset/confirm")
    @Operation(operationId = "resetPassword",
            summary = "Set a new password with the mailed code",
            description = "Sets the password, signs out every other session of the account, tells the "
                    + "owner of the address by mail, and returns a new session. Send the verifier the "
                    + "request's challenge was made from. Also how an Apple or Google account adds a "
                    + "password.")
    public ResponseEntity<Responses.SessionResponse> reset(@Valid @RequestBody Requests.PasswordReset request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(passwords.reset(
                request.email(), request.code(), request.password(), request.verifier(), mailLanguage())));
    }

    private String mailLanguage() {
        return language.ofCurrentRequest().orElse("en");
    }

    /**
     * Exchanges an Apple or Google ID token for a session.
     *
     * <p>Also the account-creation route: a token from a trusted issuer that
     * has never been seen before provisions a user. There is no separate
     * sign-up call and never was.
     *
     * <p>Apple's authorisation code is looked at only once the session exists,
     * and nothing about it can take the session away again.
     */
    @PostMapping("/session")
    @Operation(operationId = "createSession",
            summary = "Exchange a provider ID token for a session",
            description = "Verifies the provider's ID token and returns an access token and a "
                    + "refresh token issued by this service. Provisions the account on first use. "
                    + "The token must carry the SHA-256 (lowercase hex) of the nonce sent "
                    + "alongside it, and each token can be exchanged only once. After Sign in with "
                    + "Apple, send the authorization code as well: it is what lets deleting the "
                    + "account end the sign-in at Apple. The session does not depend on it.")
    public ResponseEntity<Responses.SessionResponse> create(
            @Valid @RequestBody Requests.ExchangeToken request) {
        SessionService.Session session = sessions.exchange(request.providerToken(), request.nonce());
        apple.remember(request.providerToken(), request.authorizationCode());
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(session));
    }

    /**
     * Rotates a refresh token.
     *
     * <p>The previous refresh token is spent the moment this succeeds, so a
     * client must store the new one before making its next call. A repeat
     * within the grace window is answered again (the first answer may have
     * been lost); any other use of a spent token ends the whole session -- see
     * {@link SessionService#refresh}.
     */
    @PostMapping("/refresh")
    @Operation(operationId = "refreshSession",
            summary = "Exchange a refresh token for a new session",
            description = "Rotates the refresh token. The presented token is invalidated. "
                    + "Presenting it again within a short time, for an answer that was lost, "
                    + "returns a new pair; presenting it later, or after the session has moved "
                    + "on, revokes the entire session. Only a 401 means the session has ended.")
    public Responses.SessionResponse refresh(@Valid @RequestBody Requests.RefreshSession request) {
        return toResponse(sessions.refresh(request.refreshToken()));
    }

    /**
     * Ends a session.
     *
     * <p>Returns 204 whether or not the token was live. Sign-out is not a place
     * to tell a caller whether a token exists.
     */
    @PostMapping("/logout")
    @Operation(operationId = "endSession",
            summary = "Revoke a session",
            description = "Revokes the refresh token and every token descended from the same "
                    + "sign-in. Succeeds even if the token was already invalid.")
    public ResponseEntity<Void> logout(@Valid @RequestBody Requests.RefreshSession request) {
        sessions.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    private static Responses.SessionResponse toResponse(SessionService.Session session) {
        long expiresIn = Math.max(0, Duration.between(Instant.now(), session.accessTokenExpiresAt()).toSeconds());
        return new Responses.SessionResponse(
                session.accessToken(),
                "Bearer",
                expiresIn,
                session.refreshToken(),
                session.refreshTokenExpiresAt(),
                session.newAccount());
    }
}

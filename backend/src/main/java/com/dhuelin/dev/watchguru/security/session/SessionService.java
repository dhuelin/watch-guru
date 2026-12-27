package com.dhuelin.dev.watchguru.security.session;

import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Exchanges a provider ID token for a session this service controls, and keeps
 * that session alive.
 *
 * <p>The reason this exists at all: Apple's and Google's tokens expire in about
 * an hour and a mobile app cannot renew one without putting a sheet in front of
 * the user. It is also the only way to revoke anything -- nobody can revoke
 * Google's token but Google.
 */
@Service
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    /**
     * 256 bits from the system CSPRNG. Long enough that guessing is not a
     * threat model, which is also why the stored hash is a plain SHA-256 rather
     * than a slow password hash: there is no low-entropy secret to protect.
     */
    private static final int TOKEN_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    /**
     * How long a nonce is remembered when its token states no expiry. Apple's
     * and Google's always do; this is only so a token without one is not
     * remembered for ever, nor forgotten at once.
     */
    private static final java.time.Duration NONCE_FALLBACK_TTL = java.time.Duration.ofDays(1);

    /** Why a token nobody exchanged was retired; see {@link #refresh}. */
    static final String SUPERSEDED = "superseded";

    static final String REUSE_DETECTED = "reuse_detected";

    /** First key of the advisory lock that puts one family's refreshes in a row. */
    private static final int FAMILY_LOCK = 9602;

    /**
     * How often a spent token is answered again inside the grace window. The
     * apps send a token up to twice per renewal (the refresh and one repeat),
     * so this is room for two renewals that got no answer; a third inside the
     * window ends the session.
     */
    static final int MAX_REPEATS = 3;

    private static final String NO_LONGER_VALID = "That session is no longer valid. Please sign in again.";

    private final TrustedIssuers trustedIssuers;
    private final CurrentUserService users;
    private final RefreshTokenRepository refreshTokens;
    private final AccessTokenIssuer accessTokens;
    private final AuthNonceRepository nonces;
    private final JdbcTemplate jdbc;

    public SessionService(TrustedIssuers trustedIssuers,
                          CurrentUserService users,
                          RefreshTokenRepository refreshTokens,
                          AccessTokenIssuer accessTokens,
                          AuthNonceRepository nonces,
                          JdbcTemplate jdbc) {
        this.trustedIssuers = trustedIssuers;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.accessTokens = accessTokens;
        this.nonces = nonces;
        this.jdbc = jdbc;
    }

    /**
     * Turns a provider ID token into a session.
     *
     * <p>The provider token is verified by the same decoders the resource
     * server uses -- signature, issuer, expiry and audience -- and then never
     * stored. Provisioning a first-time user is the same code path as before,
     * so nothing about account creation or linking changes here.
     */
    @Transactional
    public Session exchange(String providerToken, String nonce) {
        Jwt jwt = trustedIssuers.verify(providerToken);
        Instant now = Instant.now();
        claimNonce(jwt, nonce, now);
        AppUser user = users.resolve(jwt);
        // Made by this exchange, not found or linked: its row was written after
        // the exchange began. Lets the app report a sign-up rather than a
        // sign-in (docs/ANALYTICS.md); nothing on the server depends on it.
        boolean newAccount = user.getCreatedAt() != null && !user.getCreatedAt().isBefore(now);
        return issue(user, UUID.randomUUID(), now, newAccount);
    }

    /**
     * Makes the provider token single-use, and usable only by whoever asked
     * for it.
     *
     * <p>The app makes up a random nonce, hands its SHA-256 to Apple or Google,
     * and gets back a token carrying that hash. It then presents the token with
     * the nonce itself. Two things follow. A token lifted from somewhere --
     * a log, a proxy, a crash report -- is useless without the nonce, which
     * never left the device until this call. And because the hash is recorded
     * here on first use, a token exchanged once cannot be exchanged again for
     * as long as it remains valid, even by somebody holding both halves.
     *
     * <p>Failures are reported as a bad token, through the same flat 401 as
     * every other verification failure: which check failed is not something to
     * tell a caller probing this endpoint.
     */
    private void claimNonce(Jwt jwt, String nonce, Instant now) {
        String claimed = jwt.getClaimAsString("nonce");
        if (claimed == null || nonce == null
                || !MessageDigest.isEqual(hash(nonce).getBytes(StandardCharsets.US_ASCII),
                        claimed.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII))) {
            throw new BadJwtException("The token's nonce does not match the one presented");
        }
        Instant expiresAt = jwt.getExpiresAt() != null ? jwt.getExpiresAt() : now.plus(NONCE_FALLBACK_TTL);
        if (nonces.claim(hash(claimed), now, expiresAt) == 0) {
            log.warn("A provider token was presented for a second time (subject {})", jwt.getSubject());
            throw new BadJwtException("That token has already been used");
        }
    }

    /** Clears out nonces whose tokens have expired, and so can no longer be replayed. */
    @Transactional
    public int purgeUsedNonces() {
        return nonces.deleteExpiredBefore(Instant.now());
    }

    /** Issues the first token pair of a new session family. */
    @Transactional
    public Session start(AppUser user, Instant now) {
        return issue(user, UUID.randomUUID(), now, false);
    }

    /** As {@link #start}, for the sign-in that made the account (docs/ANALYTICS.md, sign_up). */
    @Transactional
    public Session startNew(AppUser user, Instant now) {
        return issue(user, UUID.randomUUID(), now, true);
    }

    /**
     * Rotates a refresh token.
     *
     * <p>Every successful refresh burns the presented token and issues a
     * successor. Presenting a token that has already been exchanged means two
     * parties hold it, and there is no way to tell which is the legitimate one,
     * so the entire family is revoked and both are signed out. That is the
     * intended outcome: a stolen token is worth at most one refresh, and its
     * use is what reveals the theft.
     *
     * <p>One case is not theft and is common on a phone: the refresh arrived
     * here, but its answer never reached the app (connection lost, app closed
     * before the answer landed). The app then still holds the spent token and
     * presents it again. For {@code refresh-grace} after the first exchange,
     * up to {@link #MAX_REPEATS} times, and only while nothing issued since
     * has been exchanged, such a repeat is answered with a new pair instead of
     * ending the session (#406).
     *
     * <p>That leaves more than one unspent token in the family: the one whose
     * answer was lost and the one just issued. Only one of them can go on. The
     * first to be exchanged retires the others as {@link #SUPERSEDED}, and a
     * superseded token that is presented later is reuse like any other: the
     * family is revoked. So a copy used inside the grace window is found out
     * when the holder who did not go on refreshes again. If that holder never
     * does, the copy was worth one access token and nothing ends the session;
     * the server logs each answered repeat. That is the price of the window,
     * and why it is short.
     *
     * <p>Refreshes of one family run one after another (an advisory lock on
     * the family, held to the end of the transaction), and so do sign-out and
     * {@link #revokeAllFor}. The rules above read and change several rows of a
     * family; without that order two of them could each decide on what the
     * other is about to change.
     *
     * <p>{@code noRollbackFor} is load-bearing, not tidiness. Reuse detection
     * revokes the family and then throws, and a rollback would undo the
     * revocation on its way out -- leaving the detection silently doing nothing
     * while every test that only checks for the exception still passed. Caught
     * by {@code SessionRotationTest.reuseRevokesTheFamily}, which asserts the
     * sibling token dies too.
     */
    @Transactional(noRollbackFor = InvalidSessionException.class)
    public Session refresh(String presented) {
        String tokenHash = hash(presented);
        Optional<UUID> family = refreshTokens.findFamilyIdByTokenHash(tokenHash);
        if (family.isEmpty()) {
            // Unknown token. Nothing to revoke, and nothing to say beyond no.
            throw new InvalidSessionException(NO_LONGER_VALID);
        }
        lockFamily(family.get());

        // Read only now, under the family's lock, so it is the state the
        // refresh before this one left behind.
        RefreshToken token = refreshTokens.findByTokenHashForUpdate(tokenHash)
                .orElseThrow(() -> new InvalidSessionException(NO_LONGER_VALID));
        Instant now = Instant.now();

        if (token.getUsedAt() != null) {
            if (isLostAnswer(token, now)) {
                log.info("Refresh repeated {} s after the first for user {}; answered again (family {})",
                        java.time.Duration.between(token.getUsedAt(), now).toSeconds(),
                        token.getUser().getId(), token.getFamilyId());
                return issue(token.getUser(), token.getFamilyId(), now, false);
            }
            throw reuse(token, now);
        }
        if (SUPERSEDED.equals(token.getRevokedReason())) {
            // Issued, never exchanged, and the session went on with another
            // token. Nobody honest still holds this one.
            throw reuse(token, now);
        }
        if (token.getRevokedAt() != null || !token.getExpiresAt().isAfter(now)) {
            throw new InvalidSessionException(NO_LONGER_VALID);
        }

        token.setUsedAt(now);
        refreshTokens.save(token);
        refreshTokens.supersedeUnused(token.getFamilyId(), token.getId(), now, SUPERSEDED);

        return issue(token.getUser(), token.getFamilyId(), now, false);
    }

    /**
     * Whether a spent token presented again reads as an answer that was lost:
     * soon after the first exchange, in a session that is still alive, with
     * nothing issued since having been exchanged, and not for the fourth
     * time. Once the session has moved on, somebody did get an answer, and a
     * repeat is reuse.
     */
    private boolean isLostAnswer(RefreshToken token, Instant now) {
        return token.getRevokedAt() == null
                && token.getExpiresAt().isAfter(now)
                && now.isBefore(token.getUsedAt().plus(accessTokens.refreshGrace()))
                && !refreshTokens.existsByFamilyIdAndIdGreaterThanAndUsedAtIsNotNull(
                        token.getFamilyId(), token.getId())
                // Issued since: the first answer and one for each repeat (and,
                // rarely, an earlier repeat of the token before this one, which
                // only makes this stricter).
                && refreshTokens.countByFamilyIdAndIdGreaterThan(token.getFamilyId(), token.getId())
                        <= MAX_REPEATS;
    }

    private InvalidSessionException reuse(RefreshToken token, Instant now) {
        int revoked = refreshTokens.revokeFamily(token.getFamilyId(), now, REUSE_DETECTED);
        log.warn("Refresh token reuse detected for user {}; revoked {} token(s) in family {}",
                token.getUser().getId(), revoked, token.getFamilyId());
        return new InvalidSessionException(NO_LONGER_VALID);
    }

    /**
     * Waits for any other refresh of this family and holds the others off
     * until this transaction ends. Two families that share a key only wait
     * for each other, which costs nothing but the wait.
     */
    private void lockFamily(UUID familyId) {
        lockFamilyKey(familyId.hashCode());
    }

    private void lockFamilyKey(int key) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(?, ?)", FAMILY_LOCK, key);
    }

    /**
     * Ends a session.
     *
     * <p>Revokes the whole family rather than the presented token alone:
     * signing out should end the session, not just invalidate the one token the
     * client happened to be holding.
     *
     * <p>Deliberately silent about an unknown token. Sign-out is not a place to
     * tell a caller whether a token exists, and a client whose token has
     * already expired should still see a clean sign-out.
     */
    @Transactional
    public void logout(String presented) {
        refreshTokens.findFamilyIdByTokenHash(hash(presented)).ifPresent(family -> {
            // In line with the family's refreshes, so a renewal on its way
            // cannot issue a token after this has revoked the rest.
            lockFamily(family);
            refreshTokens.revokeFamily(family, Instant.now(), "signed_out");
        });
    }

    /**
     * Revokes every session a user has. Called when a password is reset or
     * replaced.
     *
     * <p>Takes the lock of each of the user's families first, always in the
     * same order, so it runs in line with their refreshes: a refresh on its
     * way has either finished, and its new token is revoked here, or waits
     * and finds its token revoked. Going by rows alone, a refresh could slip
     * a new token past this, or the two could block each other.
     */
    @Transactional
    public void revokeAllFor(Long userId, String reason) {
        refreshTokens.findLiveFamilyIdsByUser(userId).stream()
                .map(UUID::hashCode)
                .distinct()
                .sorted()
                .forEach(this::lockFamilyKey);
        int revoked = refreshTokens.revokeAllForUser(userId, Instant.now(), reason);
        if (revoked > 0) {
            log.info("Revoked {} session(s) for user {}: {}", revoked, userId, reason);
        }
    }

    private Session issue(AppUser user, UUID familyId, Instant now, boolean newAccount) {
        AccessTokenIssuer.Issued access = accessTokens.issue(user, now);

        String refresh = ENCODER.encodeToString(randomBytes());
        Instant refreshExpiresAt = now.plus(accessTokens.refreshTtl());
        refreshTokens.save(new RefreshToken(hash(refresh), user, familyId, now, refreshExpiresAt));

        return new Session(access.token(), access.expiresAt(), refresh, refreshExpiresAt, newAccount);
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static String hash(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // Required of every Java platform implementation.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * A freshly issued token pair.
     *
     * @param newAccount true only for the sign-in that created the account
     */
    public record Session(String accessToken,
                          Instant accessTokenExpiresAt,
                          String refreshToken,
                          Instant refreshTokenExpiresAt,
                          boolean newAccount) {
    }

    /** A refresh or logout that cannot be honoured. Surfaces as 401. */
    public static class InvalidSessionException extends RuntimeException {
        public InvalidSessionException(String message) {
            super(message);
        }
    }
}

package com.dhuelin.dev.watchguru.security.oauth;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Issues and redeems the {@code state} of an OAuth authorisation.
 *
 * <p>Three properties, each of which matters: it is unguessable, it is
 * single-use, and it expires. Unguessable stops somebody forging a callback
 * for a user they have never met; single-use stops a captured redirect being
 * replayed; and an expiry means a flow abandoned in a browser tab does not
 * stay redeemable for ever.
 */
@Service
public class OAuthStateService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int STATE_BYTES = 32;

    private final OAuthStateRepository states;
    private final Clock clock;

    public OAuthStateService(OAuthStateRepository states, Clock clock) {
        this.states = states;
        this.clock = clock;
    }

    /** A flow that was redeemed: who started it, and its PKCE verifier if it had one. */
    public record Redeemed(Long userId, String codeVerifier) {

        /** Never the verifier: a record prints every field, and records end up in logs. */
        @Override
        public String toString() {
            return "Redeemed[userId=" + userId + "]";
        }
    }

    /** @return the state to send to the provider; only its hash is kept */
    @Transactional
    public String issue(Long userId, String provider, Duration ttl) {
        return issue(userId, provider, ttl, null);
    }

    /**
     * As {@link #issue(Long, String, Duration)}, keeping a PKCE code verifier
     * with the flow until it is redeemed (#556).
     */
    @Transactional
    public String issue(Long userId, String provider, Duration ttl, String codeVerifier) {
        String state = random();
        states.save(new OAuthState(hash(state), userId, provider,
                clock.instant(), clock.instant().plus(ttl), codeVerifier));
        return state;
    }

    /**
     * A new PKCE code verifier: 32 random bytes as base64url without padding,
     * 43 characters from the alphabet RFC 7636 allows.
     */
    public static String newCodeVerifier() {
        return random();
    }

    /** The S256 challenge of a verifier: base64url, without padding, of its SHA-256. */
    public static String codeChallenge(String codeVerifier) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(codeVerifier));
    }

    private static String random() {
        byte[] material = new byte[STATE_BYTES];
        RANDOM.nextBytes(material);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(material);
    }

    /**
     * @return the user who started this flow, or empty when the state is
     *         unknown, expired, already used, or was issued for a different
     *         provider
     */
    @Transactional
    public Optional<Long> redeem(String state, String provider) {
        return redeemFlow(state, provider).map(Redeemed::userId);
    }

    /**
     * As {@link #redeem}, with the PKCE verifier the flow was issued with.
     */
    @Transactional
    public Optional<Redeemed> redeemFlow(String state, String provider) {
        if (state == null || state.isBlank()) {
            return Optional.empty();
        }
        Optional<OAuthState> found = states.findById(hash(state));
        // Deleted whatever happens next: a state presented once is spent, and
        // leaving an expired or mismatched row behind would let it be tried
        // again with a different provider name.
        found.ifPresent(states::delete);

        return found
                .filter(row -> row.getProvider().equals(provider))
                .filter(row -> row.getExpiresAt().isAfter(clock.instant()))
                .map(row -> new Redeemed(row.getUserId(), row.getCodeVerifier()));
    }

    /**
     * Who started this flow, without spending it.
     *
     * <p>For a flow that is finished by polling rather than by a single
     * callback -- signing in with Plex, where the app asks "has the user
     * approved yet?" until they have. Spending the state on the first "not
     * yet" would end the flow before it could succeed, so the caller looks
     * here while waiting and {@link #redeem}s once it is done.
     *
     * @return the user who started it, or empty when it is unknown, expired,
     *         or for a different provider
     */
    @Transactional(readOnly = true)
    public Optional<Long> peek(String state, String provider) {
        if (state == null || state.isBlank()) {
            return Optional.empty();
        }
        return states.findById(hash(state))
                .filter(row -> row.getProvider().equals(provider))
                .filter(row -> row.getExpiresAt().isAfter(clock.instant()))
                .map(OAuthState::getUserId);
    }

    /** Clears out flows nobody finished. */
    @Transactional
    public int purgeExpired() {
        return states.deleteExpired(clock.instant());
    }

    private static String hash(String state) {
        return HexFormat.of().formatHex(sha256(state));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}

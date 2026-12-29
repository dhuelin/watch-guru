package com.dhuelin.dev.watchguru.security.session;

import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Refresh-token rotation, and what happens when a token is used twice.
 *
 * <p>The reuse case is the one that matters. A refresh token is a long-lived
 * credential sitting in an app's storage; the design assumption is not that it
 * can never be stolen, but that using a stolen one is detectable and costs the
 * attacker the session. These tests are what make that true rather than
 * intended.
 *
 * <p>The other half is the case that is not theft: a refresh whose answer
 * never reached the app, repeated a moment later (#406). That one keeps the
 * session, for the grace window and no longer.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class SessionRotationTest {

    @Autowired private SessionService sessions;
    @Autowired private RefreshTokenRepository refreshTokens;
    @Autowired private AppUserRepository users;
    @Autowired private RefreshTokenCleanupJob cleanup;

    private AppUser user;

    @BeforeEach
    void setUp() {
        refreshTokens.deleteAll();
        // A fresh identity per test: the email and auth subject are both unique
        // columns, and these tests share one database rather than rolling back.
        user = users.save(newUser("rotation-" + UUID.randomUUID() + "@example.test"));
    }

    private static AppUser newUser(String email) {
        AppUser user = new AppUser(email, "Rotation Test");
        user.setAuthSubject("https://accounts.google.com|" + email);
        user.setAuthIssuer("https://accounts.google.com");
        user.setEmailVerified(true);
        return user;
    }

    @Test
    @DisplayName("a refresh returns a new pair and burns the old token")
    void refreshRotates() {
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session second = sessions.refresh(first.refreshToken());

        assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
        assertThat(second.accessToken()).isNotBlank();

        // The old one is spent, not merely superseded.
        assertThat(stored(first).getUsedAt()).isNotNull();
        assertThat(stored(second).isUsable(Instant.now())).isTrue();
    }

    @Test
    @DisplayName("reusing a spent refresh token revokes the whole family")
    void reuseRevokesTheFamily() {
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session second = sessions.refresh(first.refreshToken());
        usedLongAgo(first);

        // An attacker replays the token they stole before the legitimate client
        // rotated it.
        assertRefused(first);

        // The legitimate client's current token dies with it. That is the
        // intended trade: both parties are signed out, because there is no way
        // to tell which of them is the thief.
        assertRefused(second);

        List<RefreshToken> family = refreshTokens.findAll();
        assertThat(family).isNotEmpty();
        assertThat(family).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
        assertThat(family).anySatisfy(token ->
                assertThat(token.getRevokedReason()).isEqualTo("reuse_detected"));
    }

    @Test
    @DisplayName("a refresh repeated right away, because its answer was lost, gets a new pair")
    void aLostAnswerDoesNotEndTheSession() {
        SessionService.Session first = sessions.start(user, Instant.now());
        // Rotated here, but this answer never reaches the app.
        SessionService.Session lost = sessions.refresh(first.refreshToken());

        // The app still holds the first token and tries again.
        SessionService.Session again = sessions.refresh(first.refreshToken());

        assertThat(again.refreshToken()).isNotEqualTo(lost.refreshToken());
        assertThat(again.accessToken()).isNotBlank();
        assertThat(again.newAccount()).isFalse();
        // And the session simply goes on from the answer that did arrive.
        SessionService.Session next = sessions.refresh(again.refreshToken());
        assertThat(sessions.refresh(next.refreshToken())).isNotNull();
        assertThat(refreshTokens.findAll()).noneSatisfy(token ->
                assertThat(token.getRevokedReason()).isEqualTo("reuse_detected"));
    }

    @Test
    @DisplayName("a repeat is answered each time while the session has not moved on")
    void aRepeatIsAnsweredMoreThanOnce() {
        SessionService.Session first = sessions.start(user, Instant.now());
        sessions.refresh(first.refreshToken());
        sessions.refresh(first.refreshToken());

        SessionService.Session third = sessions.refresh(first.refreshToken());

        assertThat(sessions.refresh(third.refreshToken())).isNotNull();
    }

    @Test
    @DisplayName("a spent token is answered three more times, and the next repeat ends the session")
    void repeatsAreCounted() {
        SessionService.Session first = sessions.start(user, Instant.now());
        sessions.refresh(first.refreshToken());
        SessionService.Session last = null;
        for (int repeat = 1; repeat <= SessionService.MAX_REPEATS; repeat++) {
            last = sessions.refresh(first.refreshToken());
        }

        // Two renewals that got no answer use these up. One more is
        // something else.
        assertRefused(first);
        assertRefused(last);
        assertThat(refreshTokens.findAll()).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
    }

    @Test
    @DisplayName("the grace window is counted from the first exchange, not from the last repeat")
    void repeatsDoNotStretchTheWindow() {
        SessionService.Session first = sessions.start(user, Instant.now());
        sessions.refresh(first.refreshToken());
        sessions.refresh(first.refreshToken());

        // Still the time of the first exchange: a repeat did not move it.
        // Fifty seconds on, a repeat is answered; twenty more, it is reuse.
        RefreshToken spent = stored(first);
        spent.setUsedAt(spent.getUsedAt().minus(50, ChronoUnit.SECONDS));
        refreshTokens.save(spent);
        assertThat(sessions.refresh(first.refreshToken())).isNotNull();

        spent = stored(first);
        spent.setUsedAt(spent.getUsedAt().minus(20, ChronoUnit.SECONDS));
        refreshTokens.save(spent);
        assertRefused(first);
    }

    @Test
    @DisplayName("the token of the lost answer ends the session if it turns up later")
    void theLostAnswerIsDeadOnceTheSessionWentOn() {
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session lost = sessions.refresh(first.refreshToken());
        SessionService.Session again = sessions.refresh(first.refreshToken());

        // Both are good until one is used; the app only ever had `again`.
        assertThat(stored(lost).isUsable(Instant.now())).isTrue();
        SessionService.Session next = sessions.refresh(again.refreshToken());

        // Going on with one retires the other...
        assertThat(stored(lost).getRevokedReason()).isEqualTo("superseded");
        // ...and whoever presents it now is not the app.
        assertRefused(lost);
        assertRefused(next);
        assertThat(refreshTokens.findAll()).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
        assertThat(stored(next).getRevokedReason()).isEqualTo("reuse_detected");
    }

    @Test
    @DisplayName("an answer to a repeat that is never used is retired when the session goes on")
    void aCopyThatNeverComesBackIsNotFoundOut() {
        // The price of the window, stated rather than hidden: before it, this
        // second use ended the session at once.
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session apps = sessions.refresh(first.refreshToken());
        SessionService.Session copys = sessions.refresh(first.refreshToken());

        SessionService.Session appsNext = sessions.refresh(apps.refreshToken());

        // The copy got one access token. Its refresh token is dead, and the
        // app's session goes on.
        assertThat(stored(copys).getRevokedReason()).isEqualTo("superseded");
        assertThat(sessions.refresh(appsNext.refreshToken())).isNotNull();
    }

    @Test
    @DisplayName("of the two answers to a repeated refresh, only the first one used goes on")
    void aCopyUsedInsideTheWindowIsFoundOutWhenItComesBack() {
        SessionService.Session first = sessions.start(user, Instant.now());
        // The app refreshes and gets its answer; a copy of the same token is
        // presented a moment later by somebody else.
        SessionService.Session apps = sessions.refresh(first.refreshToken());
        SessionService.Session copys = sessions.refresh(first.refreshToken());

        // Whoever refreshes next goes on...
        SessionService.Session appsNext = sessions.refresh(apps.refreshToken());

        // ...and the other one's next refresh gives the copy away: both out.
        assertRefused(copys);
        assertRefused(appsNext);
        assertThat(refreshTokens.findAll()).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
    }

    @Test
    @DisplayName("a repeat after the session has moved on is reuse, even inside the window")
    void aRepeatAfterTheNextRefreshIsReuse() {
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session second = sessions.refresh(first.refreshToken());
        // The app got its answer and has already used it.
        SessionService.Session third = sessions.refresh(second.refreshToken());

        assertRefused(first);

        assertRefused(third);
        assertThat(refreshTokens.findAll()).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
    }

    @Test
    @DisplayName("a repeat does not bring back a session that was signed out")
    void aRepeatAfterSignOutIsRefused() {
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session second = sessions.refresh(first.refreshToken());
        sessions.logout(second.refreshToken());

        assertRefused(first);
        assertThat(refreshTokens.findAll()).noneSatisfy(token ->
                assertThat(token.isUsable(Instant.now())).isTrue());
    }

    @Test
    @DisplayName("a spent token past its own expiry is not answered again")
    void aRepeatOfAnExpiredTokenIsRefused() {
        SessionService.Session first = sessions.start(user, Instant.now());
        sessions.refresh(first.refreshToken());
        expire(first, Instant.now().minus(1, ChronoUnit.SECONDS));

        assertRefused(first);
    }

    @Test
    @DisplayName("an unknown refresh token is rejected without touching anything")
    void unknownTokenIsRejected() {
        SessionService.Session live = sessions.start(user, Instant.now());

        assertThatThrownBy(() -> sessions.refresh("not-a-token-anyone-issued"))
                .isInstanceOf(SessionService.InvalidSessionException.class);

        // A guess must not cost the real session anything, or guessing becomes
        // a denial-of-service against a user whose token id an attacker cannot
        // even produce.
        assertThat(sessions.refresh(live.refreshToken())).isNotNull();
    }

    @Test
    @DisplayName("an expired refresh token is rejected")
    void expiredTokenIsRejected() {
        SessionService.Session session = sessions.start(user, Instant.now());

        RefreshToken stored = refreshTokens.findByTokenHash(SessionService.hash(session.refreshToken()))
                .orElseThrow();
        stored.setExpiresAt(Instant.now().minus(1, ChronoUnit.MINUTES));
        refreshTokens.save(stored);

        assertThatThrownBy(() -> sessions.refresh(session.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
    }

    @Test
    @DisplayName("signing out revokes the family, not just the presented token")
    void logoutRevokesTheFamily() {
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session second = sessions.refresh(first.refreshToken());

        sessions.logout(second.refreshToken());

        assertRefused(second);
        assertThat(refreshTokens.findAll()).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
    }

    @Test
    @DisplayName("signing out with an unknown token is not an error")
    void logoutIsSilentAboutUnknownTokens() {
        // A client whose token already expired should still see a clean sign
        // out, and sign-out is not a place to reveal whether a token exists.
        sessions.logout("never-issued");
    }

    @Test
    @DisplayName("the stored token is a hash, not the token")
    void tokensAreStoredHashed() {
        SessionService.Session session = sessions.start(user, Instant.now());

        assertThat(refreshTokens.findAll()).allSatisfy(stored -> {
            assertThat(stored.getTokenHash()).doesNotContain(session.refreshToken());
            assertThat(stored.getTokenHash()).hasSize(64);
        });
        // Nothing in the row can be turned back into the credential.
        assertThat(refreshTokens.findByTokenHash(session.refreshToken())).isEmpty();
    }

    @Test
    @DisplayName("two sessions for one user are independent")
    void sessionsAreIndependent() {
        // Signing out on the phone must not sign the user out on the tablet.
        SessionService.Session phone = sessions.start(user, Instant.now());
        SessionService.Session tablet = sessions.start(user, Instant.now());

        sessions.logout(phone.refreshToken());

        assertThatThrownBy(() -> sessions.refresh(phone.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
        assertThat(sessions.refresh(tablet.refreshToken())).isNotNull();
    }

    @Test
    @DisplayName("deleting an account revokes every session it had")
    void accountDeletionRevokesSessions() {
        SessionService.Session session = sessions.start(user, Instant.now());

        sessions.revokeAllFor(user.getId(), "account_deleted");

        assertThatThrownBy(() -> sessions.refresh(session.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
    }

    @Test
    @DisplayName("two refreshes racing with one token both get an answer, and only one answer goes on")
    void concurrentRefreshIsSerialised() throws Exception {
        SessionService.Session first = sessions.start(user, Instant.now());

        // One is the refresh, the other its repeat inside the grace window:
        // which is which does not matter, and neither ends the session.
        List<SessionService.Session> answers = race(first.refreshToken(), first.refreshToken());
        assertThat(answers).hasSize(2);
        assertThat(answers.get(0).refreshToken()).isNotEqualTo(answers.get(1).refreshToken());

        // Two holders of one token end up with one answer each. The first to
        // refresh again goes on; the other's next refresh ends the session.
        SessionService.Session next = sessions.refresh(answers.get(0).refreshToken());
        assertRefused(answers.get(1));
        assertRefused(next);
        assertThat(refreshTokens.findAll()).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
    }

    @Test
    @DisplayName("the two answers of a repeated refresh, raced against each other, never both go on")
    void concurrentAnswersOfOneRefreshAreSerialised() throws Exception {
        SessionService.Session first = sessions.start(user, Instant.now());
        SessionService.Session one = sessions.refresh(first.refreshToken());
        SessionService.Session two = sessions.refresh(first.refreshToken());

        // Without one refresh at a time per family, both would read the other
        // as unused and both would go on: two live sessions from one sign-in.
        List<SessionService.Session> answers = race(one.refreshToken(), two.refreshToken());

        assertThat(answers).hasSize(1);
        // The loser's attempt is reuse, so the winner's new token goes too.
        assertThat(refreshTokens.findAll()).allSatisfy(token ->
                assertThat(token.getRevokedAt()).isNotNull());
    }

    @Test
    @DisplayName("a refresh racing a sign-out never leaves a usable token behind")
    void refreshRacingSignOut() throws Exception {
        for (int round = 0; round < 5; round++) {
            SessionService.Session session = sessions.start(user, Instant.now());
            CountDownLatch go = new CountDownLatch(1);

            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                CompletableFuture<Void> refresh = CompletableFuture.runAsync(() -> {
                    await(go);
                    try {
                        sessions.refresh(session.refreshToken());
                    } catch (SessionService.InvalidSessionException signedOutFirst) {
                        // Fine: the sign-out won.
                    }
                }, pool);
                CompletableFuture<Void> signOut = CompletableFuture.runAsync(() -> {
                    await(go);
                    sessions.logout(session.refreshToken());
                }, pool);
                go.countDown();
                CompletableFuture.allOf(refresh, signOut).join();
            }

            assertThat(refreshTokens.findAll()).noneSatisfy(token ->
                    assertThat(token.isUsable(Instant.now())).isTrue());
        }
    }

    @Test
    @DisplayName("revoking all of a user's sessions during a refresh leaves no usable token, and neither fails")
    void refreshRacingRevokeAll() throws Exception {
        for (int round = 0; round < 40; round++) {
            SessionService.Session first = sessions.start(user, Instant.now());
            // An answer that was lost and its repeat: the family now has an
            // unused sibling, which the refresh below retires. Going by rows
            // alone, that and the revocation took the rows in opposite order.
            sessions.refresh(first.refreshToken());
            SessionService.Session kept = sessions.refresh(first.refreshToken());
            CountDownLatch go = new CountDownLatch(1);

            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                CompletableFuture<Void> refresh = CompletableFuture.runAsync(() -> {
                    await(go);
                    try {
                        sessions.refresh(kept.refreshToken());
                    } catch (SessionService.InvalidSessionException revokedFirst) {
                        // Fine: the revocation won.
                    }
                }, pool);
                CompletableFuture<Void> revokeAll = CompletableFuture.runAsync(() -> {
                    await(go);
                    sessions.revokeAllFor(user.getId(), "password reset");
                }, pool);
                go.countDown();
                // Either of them failing (a deadlock, say) fails here.
                CompletableFuture.allOf(refresh, revokeAll).join();
            }

            assertThat(refreshTokens.findAll()).noneSatisfy(token ->
                    assertThat(token.isUsable(Instant.now())).isTrue());
        }
    }

    /** Presents the tokens at the same moment and returns the answers of those that got one. */
    private List<SessionService.Session> race(String... presented) {
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(presented.length)) {
            List<CompletableFuture<SessionService.Session>> attempts = List.of(presented).stream()
                    .map(token -> CompletableFuture.supplyAsync(() -> {
                        await(go);
                        try {
                            return sessions.refresh(token);
                        } catch (SessionService.InvalidSessionException e) {
                            return null;
                        }
                    }, pool))
                    .toList();
            go.countDown();
            return attempts.stream().map(CompletableFuture::join).filter(java.util.Objects::nonNull).toList();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("the cleanup job drops tokens a week past expiry and keeps the rest")
    void cleanupDropsLongExpiredTokens() {
        SessionService.Session old = sessions.start(user, Instant.now());
        SessionService.Session recent = sessions.start(user, Instant.now());
        SessionService.Session live = sessions.start(user, Instant.now());

        expire(old, Instant.now().minus(8, ChronoUnit.DAYS));
        expire(recent, Instant.now().minus(1, ChronoUnit.DAYS));

        assertThat(cleanup.run()).isEqualTo(1);
        assertThat(refreshTokens.findByTokenHash(SessionService.hash(old.refreshToken()))).isEmpty();
        assertThat(refreshTokens.findByTokenHash(SessionService.hash(recent.refreshToken()))).isPresent();
        assertThat(sessions.refresh(live.refreshToken())).isNotNull();
    }

    private void expire(SessionService.Session session, Instant at) {
        RefreshToken stored = stored(session);
        stored.setExpiresAt(at);
        refreshTokens.save(stored);
    }

    private RefreshToken stored(SessionService.Session session) {
        return refreshTokens.findByTokenHash(SessionService.hash(session.refreshToken())).orElseThrow();
    }

    /** Moves the token's exchange out of the grace window, as if time had passed. */
    private void usedLongAgo(SessionService.Session session) {
        RefreshToken stored = stored(session);
        stored.setUsedAt(Instant.now().minus(5, ChronoUnit.MINUTES));
        refreshTokens.save(stored);
    }

    private void assertRefused(SessionService.Session session) {
        assertThatThrownBy(() -> sessions.refresh(session.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
    }
}

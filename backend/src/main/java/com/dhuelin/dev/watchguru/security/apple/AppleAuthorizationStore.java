package com.dhuelin.dev.watchguru.security.apple;

import com.dhuelin.dev.watchguru.security.credentials.EncryptedCredentialStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Which Apple refresh token belongs to which account and client. The tokens
 * are sealed in the {@link EncryptedCredentialStore}; this keeps their refs.
 *
 * <p>A class of its own so that the transactions here end before anything is
 * said to Apple: no database connection waits on somebody else's server.
 */
@Component
public class AppleAuthorizationStore {

    private final JdbcTemplate jdbc;
    private final EncryptedCredentialStore credentials;

    public AppleAuthorizationStore(JdbcTemplate jdbc, EncryptedCredentialStore credentials) {
        this.jdbc = jdbc;
        this.credentials = credentials;
    }

    /** Whether a token could be sealed at all. */
    public boolean isConfigured() {
        return credentials.isConfigured();
    }

    /**
     * Keeps the newest token of an account's sign-in through one client. The
     * one it replaces is dropped and not revoked: revoking any of them ends
     * the whole authorisation, the new token's included.
     *
     * @return false when the account no longer exists, so nothing was kept
     */
    @Transactional
    public boolean save(long userId, String clientId, String refreshToken) {
        // The lock puts two sign-ins of one account in a row; without it both
        // could find no row and the slower one would strand a sealed token.
        if (jdbc.queryForList("SELECT id FROM app_user WHERE id = ? FOR UPDATE", Long.class, userId).isEmpty()) {
            return false;
        }
        Timestamp now = Timestamp.from(Instant.now());
        List<String> kept = jdbc.queryForList(
                "SELECT credential_ref FROM apple_authorization WHERE user_id = ? AND client_id = ?",
                String.class, userId, clientId);
        if (kept.isEmpty()) {
            jdbc.update("INSERT INTO apple_authorization (user_id, client_id, credential_ref, updated_at) "
                    + "VALUES (?, ?, ?, ?)", userId, clientId, credentials.store(refreshToken), now);
        } else {
            credentials.replace(kept.getFirst(), refreshToken);
            jdbc.update("UPDATE apple_authorization SET updated_at = ? WHERE user_id = ? AND client_id = ?",
                    now, userId, clientId);
        }
        return true;
    }

    /**
     * Deletes an account and hands out every token it held; once this
     * returns, nothing of either is left here.
     *
     * <p>One transaction, and the same lock as {@link #save}: a sign-in on
     * another device either comes first, and its token is among those handed
     * out, or finds no account and learns that from {@code save}. Apart from
     * each other, the two steps would leave a gap in which a token could be
     * sealed that nobody ever takes out again.
     */
    @Transactional
    public List<Authorization> takeAndDelete(long userId, Runnable deleteAccount) {
        jdbc.queryForList("SELECT id FROM app_user WHERE id = ? FOR UPDATE", Long.class, userId);
        List<Authorization> held = take(userId);
        deleteAccount.run();
        return held;
    }

    private List<Authorization> take(long userId) {
        List<Row> rows = jdbc.query(
                "DELETE FROM apple_authorization WHERE user_id = ? RETURNING client_id, credential_ref",
                (rs, n) -> new Row(rs.getString(1), rs.getString(2)), userId);
        return rows.stream().map(row -> {
            // Null when the key that sealed it is no longer configured.
            String token = credentials.read(row.credentialRef()).orElse(null);
            credentials.delete(row.credentialRef());
            return new Authorization(row.clientId(), token);
        }).toList();
    }

    private record Row(String clientId, String credentialRef) {
    }

    /** A client the person signed in through, and its token if it could be opened. */
    public record Authorization(String clientId, String refreshToken) {
        /** Leaves the token out of any log line. */
        @Override
        public String toString() {
            return "Authorization[clientId=" + clientId + "]";
        }
    }
}

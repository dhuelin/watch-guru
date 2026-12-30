package com.dhuelin.dev.watchguru.common;

import java.sql.SQLException;
import java.util.Set;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.NonTransientDataAccessResourceException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.UnexpectedRollbackException;

/**
 * Tells a database that is not there right now from an item it will never take.
 */
public final class DatabaseTrouble {

    /**
     * SQLSTATE classes that are about the server and not about the row: the
     * connection, a rollback by the server, resources, an operator (a
     * restart), the machine.
     */
    private static final Set<String> SERVER_CLASSES = Set.of("08", "40", "53", "57", "58");

    /** A lock not won in time. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    /** A lock not won in time, a server that takes no writes for now, and a transaction it cut off. */
    private static final Set<String> SERVER_STATES = Set.of(LOCK_NOT_AVAILABLE, "25006", "25P03", "25P04");

    private static final String VIEWING_KEY = "uq_watch_event_origin";

    private DatabaseTrouble() {
    }

    /**
     * Whether the same work may go through later: no connection, a lock not
     * won, a query cut off, a server that is restarting. Whoever reads a
     * history stops there and reads it again. Anything else is about the item
     * in hand, comes back every time, and must not hold up the items after it
     * (#448).
     */
    public static boolean passes(RuntimeException e) {
        // Spring has no class of its own for a restart or a full disk, so the
        // server's own word is asked for as well.
        String state = sqlState(e);
        if (state != null && (SERVER_STATES.contains(state)
                || SERVER_CLASSES.contains(state.substring(0, Math.min(2, state.length()))))) {
            return true;
        }
        if (e instanceof UnexpectedRollbackException) {
            // Something inside failed and was swallowed: about the item.
            return false;
        }
        return e instanceof TransientDataAccessException
                || e instanceof RecoverableDataAccessException
                || e instanceof NonTransientDataAccessResourceException
                || e instanceof TransactionException;
    }

    /** Whether a lock was not won within {@code lock_timeout}. */
    public static boolean isLockTimeout(RuntimeException e) {
        return LOCK_NOT_AVAILABLE.equals(sqlState(e));
    }

    /** Whether the row, or something it shares a key with, is there already: often somebody else, a moment ago. */
    public static boolean isDuplicate(RuntimeException e) {
        return "23505".equals(sqlState(e));
    }

    /**
     * Whether a viewing is recorded already: the unique index on (user,
     * origin, origin_ref), which is what makes reading a history twice
     * harmless. Any other key that is taken says nothing about the viewing,
     * and reading it as "already recorded" loses it (#499).
     */
    public static boolean isRecordedViewing(RuntimeException e) {
        Throwable cause = e;
        for (int depth = 0; cause != null && depth < 20; depth++, cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException taken
                    && VIEWING_KEY.equalsIgnoreCase(taken.getConstraintName())) {
                return true;
            }
        }
        return false;
    }

    private static String sqlState(RuntimeException e) {
        Throwable cause = e;
        for (int depth = 0; cause != null && depth < 20; depth++, cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}

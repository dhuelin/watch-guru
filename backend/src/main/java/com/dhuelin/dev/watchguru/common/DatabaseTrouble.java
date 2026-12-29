package com.dhuelin.dev.watchguru.common;

import org.springframework.dao.NonTransientDataAccessResourceException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.TransactionException;

/**
 * Tells a database that is not there right now from an item it will never take.
 */
public final class DatabaseTrouble {

    private DatabaseTrouble() {
    }

    /**
     * Whether the same work may go through later: no connection, a lock not
     * won, a query cut off. Whoever reads a history stops there and reads it
     * again. Anything else is about the item in hand, comes back every time,
     * and must not hold up the items after it (#448).
     */
    public static boolean passes(RuntimeException e) {
        return e instanceof TransientDataAccessException
                || e instanceof RecoverableDataAccessException
                || e instanceof NonTransientDataAccessResourceException
                || e instanceof TransactionException;
    }
}

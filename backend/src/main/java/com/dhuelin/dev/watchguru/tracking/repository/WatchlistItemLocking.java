package com.dhuelin.dev.watchguru.tracking.repository;

import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;

/**
 * Taking a library entry's row lock, as part of {@link WatchlistItemRepository}.
 *
 * <p>Its own fragment because it needs the entity manager. A locking query,
 * {@code find} or {@code lock} for an entry that is already loaded checks its
 * version and fails if the row has changed, and what the lock is for is
 * deciding on the entry as it is now: {@code refresh} reads it again under
 * the lock.
 */
public interface WatchlistItemLocking {

    /**
     * Takes the entry's row lock for the rest of the transaction and reads the
     * entry again under it.
     *
     * <p>Waits while another transaction holds the lock, as long as
     * {@code lock_timeout} allows (application.yaml).
     * Whatever follows then sees what that transaction committed, which
     * relies on Read Committed: under Repeatable Read the lock would have to
     * come before the transaction's first query.
     *
     * <p>Changes this transaction has not written yet are written first;
     * reading the entry again would otherwise drop them. A change made to an
     * entry that somebody else has changed since it was loaded fails on the
     * version there, as it would have at commit.
     *
     * @param item a saved entry loaded in this persistence context, by this
     *             transaction or an earlier one of the same request
     * @return false if the entry is gone, removed while this waited. It is
     *         then no longer managed, and the transaction can go on.
     */
    boolean lockAndRefresh(WatchlistItem item);

    /**
     * Makes everybody who records something about this title for this person
     * wait for each other, for the rest of the transaction (#499).
     *
     * <p>Works while there is no entry yet, which a row lock cannot: without
     * it a tap and a sync of a new series both found no entry and both made
     * one, and the loser took its viewing with it.
     *
     * <p>The first lock a writer takes, before it reads or writes what this
     * person has of the title, and before the entry's row lock. Only adding a
     * title comes after something else: the title itself may have been brought
     * up to date in the same transaction. Taking it again in one transaction
     * waits for nobody, but it writes what is pending first, like any query.
     */
    void lockPlace(Long userId, Long titleId);
}

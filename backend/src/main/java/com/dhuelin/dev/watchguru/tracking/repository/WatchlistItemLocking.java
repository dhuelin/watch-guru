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
     * <p>Waits, without a limit, while another transaction holds the lock.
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
}

package com.dhuelin.dev.watchguru.tracking.repository;

import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;

/**
 * Taking a library entry's row lock, as part of {@link WatchlistItemRepository}.
 *
 * <p>Its own fragment because it needs the entity manager: a locking query
 * for an entry that is already loaded takes the lock but keeps the loaded
 * state, and what the lock is for is deciding on the entry as it is now.
 */
public interface WatchlistItemLocking {

    /**
     * Takes the entry's row lock for the rest of the transaction and reads the
     * entry again under it.
     *
     * <p>Waits while another transaction holds the lock, so whatever follows
     * sees what that transaction committed. Changes this transaction has not
     * written yet are written first; reading the entry again would otherwise
     * drop them. Does nothing when this transaction holds the lock already.
     *
     * @param item a saved entry that this transaction loaded
     */
    void lockAndRefresh(WatchlistItem item);
}

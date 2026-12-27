package com.dhuelin.dev.watchguru.tracking.repository;

import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;

/** Found by Spring Data by its name, and called through the repository. */
class WatchlistItemLockingImpl implements WatchlistItemLocking {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public void lockAndRefresh(WatchlistItem item) {
        if (entityManager.getLockMode(item) == LockModeType.PESSIMISTIC_WRITE) {
            return;
        }
        entityManager.flush();
        entityManager.refresh(item, LockModeType.PESSIMISTIC_WRITE);
    }
}

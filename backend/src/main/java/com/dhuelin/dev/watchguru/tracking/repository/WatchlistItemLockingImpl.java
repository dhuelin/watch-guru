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
    public void lockPlace(Long userId, Long titleId) {
        // Two pairs that share a hash only wait for each other needlessly.
        entityManager
                .createNativeQuery("select 1 from (select pg_advisory_xact_lock("
                        + "hashtextextended('library entry ' || ?1 || ' ' || ?2, 499))) as locked")
                .setParameter(1, String.valueOf(userId))
                .setParameter(2, String.valueOf(titleId))
                .getResultList();
    }

    @Override
    public boolean lockAndRefresh(WatchlistItem item) {
        if (entityManager.getLockMode(item) == LockModeType.PESSIMISTIC_WRITE) {
            // Taken here earlier in this transaction; the mode is reset when
            // a transaction ends.
            return true;
        }
        entityManager.flush();
        // A statement that can say "gone". Refreshing a row that was removed
        // meanwhile throws, after which the transaction can only roll back
        // and would take the caller's own work (a mark) with it.
        boolean there = !entityManager
                .createNativeQuery("select 1 from watchlist_item where id = ?1 for no key update")
                .setParameter(1, item.getId())
                .getResultList()
                .isEmpty();
        if (!there) {
            entityManager.detach(item);
            return false;
        }
        entityManager.refresh(item, LockModeType.PESSIMISTIC_WRITE);
        return true;
    }
}

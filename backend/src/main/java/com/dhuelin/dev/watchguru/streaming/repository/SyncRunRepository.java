package com.dhuelin.dev.watchguru.streaming.repository;

import com.dhuelin.dev.watchguru.streaming.domain.SyncRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface SyncRunRepository extends JpaRepository<SyncRun, Long> {

    List<SyncRun> findTop10ByLinkedAccountIdOrderByStartedAtDesc(Long linkedAccountId);

    /**
     * Closes every run still marked as running.
     *
     * <p>Only for start-up: a run lives in the memory of the process that
     * began it, so whatever is still "running" when a process starts was cut
     * off by the last one stopping, and would otherwise say "in progress" for
     * ever.
     *
     * @param message what to say on them, in English
     * @param note    the same, kept to be said in any language
     */
    @Modifying
    @Transactional
    @Query("update SyncRun r set r.status = com.dhuelin.dev.watchguru.streaming.domain.SyncStatus.FAILED, "
            + "r.finishedAt = :now, r.errorMessage = :message, r.errorNote = :note "
            + "where r.status = com.dhuelin.dev.watchguru.streaming.domain.SyncStatus.RUNNING")
    int closeInterrupted(@Param("now") Instant now, @Param("message") String message,
                         @Param("note") String note);

    /**
     * Deletes runs that began before {@code before}, except the newest
     * {@code keep} of each link and any still running.
     */
    @Modifying
    @Transactional
    @Query(value = """
            delete from sync_run where id in (
                select id from (
                    select id, started_at, status,
                           row_number() over (partition by linked_account_id
                                              order by started_at desc, id desc) as place
                    from sync_run) placed
                where place > :keep and started_at < :before and status <> 'RUNNING')
            """, nativeQuery = true)
    int deleteOld(@Param("before") Instant before, @Param("keep") int keep);
}

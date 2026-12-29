package com.dhuelin.dev.watchguru.tracking.repository;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WatchlistItemRepository extends JpaRepository<WatchlistItem, Long>, WatchlistItemLocking {

    Optional<WatchlistItem> findByUserIdAndTitleId(Long userId, Long titleId);

    @EntityGraph(attributePaths = "title")
    Page<WatchlistItem> findByUserId(Long userId, Pageable pageable);

    @EntityGraph(attributePaths = "title")
    Page<WatchlistItem> findByUserIdAndStatus(Long userId, WatchStatus status, Pageable pageable);

    /**
     * Unpaged variant for Up Next.
     *
     * <p>Unbounded on purpose: it is the set of series a person is currently
     * part-way through, which is a handful even for heavy users, and paging it
     * would mean the "what do I watch now" screen could miss the answer.
     */
    List<WatchlistItem> findByUserIdAndStatus(Long userId, WatchStatus status);

    /**
     * The caller's entries among a page of provider results.
     *
     * <p>By TMDB id alone; a film and a series can share one, so callers still
     * match on the title type.
     */
    @EntityGraph(attributePaths = "title")
    @Query("select w from WatchlistItem w where w.user.id = :userId and w.title.tmdbId in :tmdbIds")
    List<WatchlistItem> findByUserIdAndTmdbIds(@Param("userId") Long userId,
                                               @Param("tmdbIds") Collection<Long> tmdbIds);

    @Query("select w.status as status, count(w) as count from WatchlistItem w where w.user.id = :userId group by w.status")
    List<StatusCount> countByStatus(@Param("userId") Long userId);

    /**
     * Every library entry as a watchlist sync sees it (#305): type, TMDB id,
     * status and when it was added. A projection, because a sync compares
     * hundreds of these and needs none of the rest.
     */
    @Query("select w.title.titleType as titleType, w.title.tmdbId as tmdbId, w.status as status, "
            + "w.addedAt as addedAt from WatchlistItem w where w.user.id = :userId")
    List<LibraryKey> libraryKeys(@Param("userId") Long userId);

    /**
     * The series a person has under any of these statuses, as rows: what the
     * new-episode scan needs of a library that can hold thousands of films.
     */
    @Query("""
            select w.title.id as titleId, w.status as status,
                   w.completedAt as completedAt, w.addedAt as addedAt
            from WatchlistItem w
            where w.user.id = :userId
              and w.status in :statuses
              and w.title.titleType = com.dhuelin.dev.watchguru.catalog.domain.TitleType.TV_SERIES
            """)
    List<FollowedSeries> findSeriesByStatusIn(@Param("userId") Long userId,
                                              @Param("statuses") Collection<WatchStatus> statuses);

    /** Projection for {@link #findSeriesByStatusIn}. */
    interface FollowedSeries {
        Long getTitleId();

        WatchStatus getStatus();

        Instant getCompletedAt();

        Instant getAddedAt();
    }

    /** Projection for {@link #libraryKeys}. */
    interface LibraryKey {
        TitleType getTitleType();

        Long getTmdbId();

        WatchStatus getStatus();

        Instant getAddedAt();
    }

    /** Projection for the status breakdown on the stats endpoint. */
    interface StatusCount {
        WatchStatus getStatus();

        long getCount();
    }
}

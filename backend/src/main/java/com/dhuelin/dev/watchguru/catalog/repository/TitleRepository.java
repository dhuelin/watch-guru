package com.dhuelin.dev.watchguru.catalog.repository;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TitleRepository extends JpaRepository<Title, Long> {

    Optional<Title> findByTmdbIdAndTitleType(Long tmdbId, TitleType titleType);

    Optional<Title> findByImdbId(String imdbId);

    /**
     * Series still being made that somebody follows, least recently refreshed
     * first, as ids.
     *
     * <p>Feeds the nightly refresh behind Coming up and new-episode alerts.
     * Ended and cancelled series are left out: their episode list will not
     * change, and they are most of a long-standing library.
     */
    @Query("""
            select t.id from Title t
            where t.titleType = com.dhuelin.dev.watchguru.catalog.domain.TitleType.TV_SERIES
              and (t.productionStatus is null or t.productionStatus not in ('Ended', 'Canceled'))
              and (t.detailFetchedAt is null or t.detailFetchedAt < :before)
              and exists (
                    select 1 from WatchlistItem w
                    where w.title = t
                      and w.status <> com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.DROPPED)
            order by t.detailFetchedAt asc nulls first, t.id asc
            """)
    List<Long> findFollowedRunningSeriesFetchedBefore(@Param("before") java.time.Instant before,
                                                      org.springframework.data.domain.Limit limit);

    @Query("""
            select t from Title t
            where lower(t.primaryTitle) like lower(concat('%', :term, '%'))
               or lower(t.originalTitle) like lower(concat('%', :term, '%'))
            """)
    Page<Title> searchCached(@Param("term") String term, Pageable pageable);
}

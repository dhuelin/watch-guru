package com.dhuelin.dev.watchguru.catalog.repository;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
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
     * <p>Feeds the refresh twice a day behind Coming up and new-episode alerts.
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

    /**
     * Those of {@link #findFollowedRunningSeriesFetchedBefore} with an episode
     * between two days: the ones on the air now, or about to be.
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
              and exists (
                    select 1 from Episode e
                    where e.title = t and e.airDate between :from and :to)
            order by t.detailFetchedAt asc nulls first, t.id asc
            """)
    List<Long> findFollowedSeriesOnAirFetchedBefore(@Param("before") java.time.Instant before,
                                                    @Param("from") java.time.LocalDate from,
                                                    @Param("to") java.time.LocalDate to,
                                                    org.springframework.data.domain.Limit limit);

    /** How many {@link #findFollowedRunningSeriesFetchedBefore} finds without a limit. */
    @Query("""
            select count(t) from Title t
            where t.titleType = com.dhuelin.dev.watchguru.catalog.domain.TitleType.TV_SERIES
              and (t.productionStatus is null or t.productionStatus not in ('Ended', 'Canceled'))
              and (t.detailFetchedAt is null or t.detailFetchedAt < :before)
              and exists (
                    select 1 from WatchlistItem w
                    where w.title = t
                      and w.status <> com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.DROPPED)
            """)
    long countFollowedRunningSeriesFetchedBefore(@Param("before") java.time.Instant before);

    /**
     * Every title called exactly this, in either language (#447).
     *
     * @param name in lower case; both columns are indexed that way
     */
    @Query("""
            select t from Title t
            where lower(t.primaryTitle) = :name or lower(t.originalTitle) = :name
            """)
    List<Title> findByName(@Param("name") String name);
}

package com.dhuelin.dev.watchguru.catalog.repository;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dhuelin.dev.watchguru.tracking.service.SeriesProgressCounts;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EpisodeRepository extends JpaRepository<Episode, Long> {

    List<Episode> findBySeasonIdAndEpisodeNumberIn(Long seasonId, Collection<Integer> episodeNumbers);

    Optional<Episode> findBySeasonIdAndEpisodeNumber(Long seasonId, Integer episodeNumber);

    List<Episode> findByTitleIdOrderBySeasonNumberAscEpisodeNumberAsc(Long titleId);

    long countBySeasonIdAndAirDateIsNotNull(Long seasonId);

    /**
     * The episodes of a season other than these numbers, locked: a watch
     * being written for one of them is waited for, and one that comes later
     * waits. Without the lock, {@link #deleteUnused} could take away a viewing
     * saved between its question and its answer.
     *
     * @param numbers the episode numbers to leave out, never empty
     */
    @Query(value = """
            select id from episode
            where season_id = :seasonId and episode_number not in (:numbers)
            order by id
            for update
            """, nativeQuery = true)
    List<Long> lockOthersOfSeason(@Param("seasonId") Long seasonId,
                                  @Param("numbers") Collection<Integer> numbers);

    /**
     * Deletes those of these episodes that nobody has a viewing or an unwatched
     * mark on. Everything that hangs on an episode goes with it, so the
     * others must stay: see {@link #clearAirDates}.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            delete from episode e
            where e.id in (:ids)
              and not exists (select 1 from episode_watch w where w.episode_id = e.id)
              and not exists (select 1 from watch_event v where v.episode_id = e.id)
              and not exists (select 1 from unwatched_mark u where u.episode_id = e.id)
            """, nativeQuery = true)
    int deleteUnused(@Param("ids") Collection<Long> ids);

    /**
     * Takes the date off these episodes. Without one an episode has not aired
     * as far as progress, Up Next, Coming up and alerts are concerned, while
     * the viewings people have of it stay.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update versioned Episode e set e.airDate = null, e.updatedAt = instant
            where e.id in :ids and e.airDate is not null
            """)
    int clearAirDates(@Param("ids") Collection<Long> ids);

    /**
     * Episodes that have already aired. Unaired episodes must not count towards
     * "seasons remaining" or completion percentages.
     */
    @Query("""
            select e from Episode e
            where e.title.id = :titleId
              and e.airDate is not null
              and e.airDate <= current_date
            order by e.seasonNumber asc, e.episodeNumber asc
            """)
    List<Episode> findAiredByTitleId(@Param("titleId") Long titleId);

    /**
     * {@link #findAiredByTitleId} for several series in one query, grouped by
     * series and in broadcast order within each. Backs the library rows' next
     * episode (#289), which would otherwise cost a query per row. Only the
     * columns the rule needs: a page of long series is thousands of episodes.
     */
    @Query("""
            select new com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository$AiredEpisode(
                       e.id, e.title.id, e.seasonNumber, e.episodeNumber)
            from Episode e
            where e.title.id in :titleIds
              and e.airDate is not null
              and e.airDate <= current_date
            order by e.title.id asc, e.seasonNumber asc, e.episodeNumber asc
            """)
    List<AiredEpisode> findAiredByTitleIds(@Param("titleIds") Collection<Long> titleIds);

    /** An aired episode's place in its series, for {@link #findAiredByTitleIds}. */
    record AiredEpisode(Long id, Long titleId, Integer seasonNumber, Integer episodeNumber) {
    }

    /**
     * The new episode of each series somebody has as Watched (#401): per
     * series, the first main-run episode in broadcast order that aired after
     * it was finished and that they have not watched.
     *
     * <p>Watched means "finished everything aired", so it stops being the
     * whole truth the day another episode airs: a weekly series somebody is
     * caught up on, or the new season of one they finished last year. Those
     * episodes are what to watch next, although the entry is not Watching.
     *
     * <p>"After it was finished" rather than "any unwatched episode": a
     * series set to Watched years after it was seen must not be offered
     * whatever the catalogue learns about later. When it was added stands in
     * for a missing finished date, as it does for syncs. The date is cut in
     * UTC, the way {@code WatchlistService} compares it.
     *
     * <p>Only series somebody has ticked an episode of. An entry added
     * straight as Watched (a taste swipe) says "I have seen this" about a
     * series they never tracked here; it stays where they put it, and on
     * Coming up, until they pick it up themselves.
     *
     * <p>Native, because the cut-off is a column of each row and JPQL cannot
     * turn an instant into a date in a zone of its choosing.
     */
    @Query(value = """
            select distinct on (wi.title_id)
                   wi.title_id as titleId, wi.id as itemId, e.id as episodeId,
                   e.season_number as seasonNumber, e.episode_number as episodeNumber
            from watchlist_item wi
            join title t on t.id = wi.title_id
            join episode e on e.title_id = wi.title_id
            where wi.user_id = :userId
              and wi.status = 'COMPLETED'
              and t.title_type = 'TV_SERIES'
              and e.season_number > 0
              and e.air_date is not null
              and e.air_date <= current_date
              and e.air_date > cast((coalesce(wi.completed_at, wi.added_at) at time zone 'UTC') as date)
              and exists (select 1 from episode_watch tracked
                          where tracked.user_id = wi.user_id and tracked.title_id = wi.title_id)
              and not exists (select 1 from episode_watch ew
                              where ew.user_id = wi.user_id and ew.episode_id = e.id)
            order by wi.title_id, e.season_number, e.episode_number
            """, nativeQuery = true)
    List<NewEpisode> findNewEpisodesOfWatchedSeries(@Param("userId") Long userId);

    /** Episodes by id with their series loaded, for {@link #findNewEpisodesOfWatchedSeries}. */
    @Query("select e from Episode e join fetch e.title where e.id in :ids")
    List<Episode> findWithTitleByIdIn(@Param("ids") Collection<Long> ids);

    /** One row of {@link #findNewEpisodesOfWatchedSeries}. */
    interface NewEpisode {
        Long getTitleId();

        /** The library entry of the series. */
        Long getItemId();

        Long getEpisodeId();

        Integer getSeasonNumber();

        Integer getEpisodeNumber();
    }

    /**
     * Aired and watched counts for several series in one query.
     *
     * <p>This exists so a page of library rows costs one query rather than one
     * per row. Season 0 is excluded from both counts: specials are optional
     * viewing, and counting them would leave someone who has seen every real
     * episode looking permanently unfinished.
     *
     * <p>The left join is deliberate -- a series with nothing watched must
     * still come back with a zero rather than be missing from the result, or
     * the caller has to distinguish "no row" from "zero" for every title.
     */
    @Query("""
            select new com.dhuelin.dev.watchguru.tracking.service.SeriesProgressCounts(
                       e.title.id,
                       count(e.id),
                       count(ew.id))
            from Episode e
            left join EpisodeWatch ew
                   on ew.episode.id = e.id
                  and ew.user.id = :userId
            where e.title.id in :titleIds
              and e.seasonNumber > 0
              and e.airDate is not null
              and e.airDate <= current_date
            group by e.title.id
            """)
    List<SeriesProgressCounts> progressForTitles(@Param("userId") Long userId,
                                                 @Param("titleIds") Collection<Long> titleIds);

    /**
     * Aired episodes up to and including a given one, in broadcast order.
     *
     * <p>Backs "mark all up to here". Ordering by (season, episode) rather than
     * air date is correct: air dates are frequently missing or wrong in the
     * catalogue, and users think in season and episode numbers.
     */
    @Query("""
            select e from Episode e
            where e.title.id = :titleId
              and e.seasonNumber > 0
              and e.airDate is not null
              and e.airDate <= current_date
              and (e.seasonNumber < :seasonNumber
                   or (e.seasonNumber = :seasonNumber and e.episodeNumber <= :episodeNumber))
            order by e.seasonNumber asc, e.episodeNumber asc
            """)
    List<Episode> findAiredUpTo(@Param("titleId") Long titleId,
                                @Param("seasonNumber") Integer seasonNumber,
                                @Param("episodeNumber") Integer episodeNumber);

    /**
     * The aired episodes of one season, in order.
     *
     * <p>Backs "mark season watched". Any season, specials included: unlike
     * "everything up to here", the user named this season themselves.
     */
    @Query("""
            select e from Episode e
            where e.title.id = :titleId
              and e.seasonNumber = :seasonNumber
              and e.airDate is not null
              and e.airDate <= current_date
            order by e.episodeNumber asc
            """)
    List<Episode> findAiredInSeason(@Param("titleId") Long titleId,
                                    @Param("seasonNumber") Integer seasonNumber);

    /**
     * Episodes of these series that aired within a window, in broadcast order.
     *
     * <p>Backs the new-episode scan. The window has a floor rather than being
     * "since yesterday" so that a scan which did not run -- a deploy, an
     * outage, a user who was asleep through their whole quiet-hours window --
     * still catches what it missed, and the delivery log rather than the query
     * is what stops a repeat.
     *
     * <p>Season 0 is excluded: a special appearing in the catalogue is not the
     * event somebody asked to be told about.
     *
     * <p>Ordered by air date first. The caller announces one series at a time
     * and stops at the daily cap, so ordering by title id would mean the cap
     * is spent on whichever series has the lowest id rather than on whatever
     * actually aired first.
     */
    @Query("""
            select e from Episode e
            where e.title.id in :titleIds
              and e.seasonNumber > 0
              and e.airDate is not null
              and e.airDate >= :from
              and e.airDate <= :to
            order by e.airDate asc, e.title.id asc, e.seasonNumber asc, e.episodeNumber asc
            """)
    List<Episode> findAiredBetween(@Param("titleIds") Collection<Long> titleIds,
                                   @Param("from") LocalDate from,
                                   @Param("to") LocalDate to);

    /**
     * Episodes airing within a window for every series in a user's library,
     * with their series loaded, in calendar order.
     *
     * <p>Backs Coming up. Every status but DROPPED counts: a series someone
     * has finished is exactly the one whose new season they want to see
     * coming, and one on hold is still theirs. Season 0 is left out, as
     * everywhere else: a special is not the release people plan around.
     */
    @Query("""
            select e from Episode e
            join fetch e.title t
            where t.id in (
                    select w.title.id from WatchlistItem w
                    where w.user.id = :userId
                      and w.status <> com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.DROPPED
                      and w.title.titleType = com.dhuelin.dev.watchguru.catalog.domain.TitleType.TV_SERIES)
              and e.seasonNumber > 0
              and e.airDate is not null
              and e.airDate >= :from
              and e.airDate <= :to
            order by e.airDate asc, t.primaryTitle asc, t.id asc, e.seasonNumber asc, e.episodeNumber asc
            """)
    List<Episode> findInLibraryAiringBetween(@Param("userId") Long userId,
                                             @Param("from") LocalDate from,
                                             @Param("to") LocalDate to,
                                             org.springframework.data.domain.Limit limit);

    /**
     * An episode of a season, found by the name the user's export gave.
     *
     * <p>Netflix identifies an episode by its name and nothing else -- there is
     * no number anywhere in their export -- so an import has this or it has
     * nothing. Case-insensitive because export capitalisation is its own
     * dialect.
     */
    @Query("""
            select e from Episode e
            where e.title.id = :titleId
              and e.seasonNumber = :seasonNumber
              and lower(e.name) = lower(:name)
            """)
    List<Episode> findBySeasonAndName(@Param("titleId") Long titleId,
                                      @Param("seasonNumber") Integer seasonNumber,
                                      @Param("name") String name);

    @Query("""
            select e from Episode e
            where e.title.id = :titleId
              and e.seasonNumber = :seasonNumber
              and e.episodeNumber = :episodeNumber
            """)
    Optional<Episode> findByTitleSeasonAndNumber(@Param("titleId") Long titleId,
                                                 @Param("seasonNumber") Integer seasonNumber,
                                                 @Param("episodeNumber") Integer episodeNumber);
}

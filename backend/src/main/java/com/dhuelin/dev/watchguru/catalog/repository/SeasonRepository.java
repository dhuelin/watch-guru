package com.dhuelin.dev.watchguru.catalog.repository;

import com.dhuelin.dev.watchguru.catalog.domain.Season;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SeasonRepository extends JpaRepository<Season, Long> {

    Optional<Season> findByTitleIdAndSeasonNumber(Long titleId, Integer seasonNumber);

    List<Season> findByTitleIdOrderBySeasonNumberAsc(Long titleId);

    /** Deletes a season that holds no episode. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            delete from season s
            where s.id = :id and not exists (select 1 from episode e where e.season_id = s.id)
            """, nativeQuery = true)
    int deleteIfEmpty(@Param("id") Long id);
}

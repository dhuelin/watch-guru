package com.dhuelin.dev.watchguru.streaming.repository;

import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface StreamingServiceRepository extends JpaRepository<StreamingService, Long> {

    Optional<StreamingService> findByTmdbProviderId(Long tmdbProviderId);

    Optional<StreamingService> findBySlug(String slug);

    List<StreamingService> findBySupportsSyncTrue();

    /**
     * The services TMDB lists in a country, most prominent there first (#537).
     * A tie, and a service TMDB gave no priority, goes by name.
     */
    @Query(value = """
            SELECT s.*
            FROM streaming_service s
            JOIN streaming_service_region r ON r.streaming_service_id = s.id
            WHERE r.region = :region
            ORDER BY r.display_priority ASC NULLS LAST, s.name
            """, nativeQuery = true)
    List<StreamingService> findListedIn(@Param("region") String region);

    /** Whether any refresh has recorded services for the country yet. */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM streaming_service_region WHERE region = :region)",
            nativeQuery = true)
    boolean hasRegion(@Param("region") String region);

    List<StreamingService> findBySlugIn(java.util.Collection<String> slugs);

    /** The services one person's own viewings were recorded under, by name. */
    @Query(value = """
            SELECT s.*
            FROM streaming_service s
            WHERE s.id IN (SELECT e.streaming_service_id FROM watch_event e WHERE e.user_id = :userId)
            ORDER BY s.name
            """, nativeQuery = true)
    List<StreamingService> findUsedBy(@Param("userId") long userId);

    /**
     * Records that TMDB lists a service in a country. An upsert, so two
     * refreshes of one country at once cannot trip over each other's rows.
     */
    @Modifying
    @Query(value = """
            INSERT INTO streaming_service_region (streaming_service_id, region, display_priority, refreshed_at)
            VALUES (:serviceId, :region, CAST(:priority AS INTEGER), :refreshedAt)
            ON CONFLICT (streaming_service_id, region)
            DO UPDATE SET display_priority = EXCLUDED.display_priority,
                          refreshed_at = EXCLUDED.refreshed_at
            """, nativeQuery = true)
    void recordRegion(@Param("serviceId") long serviceId,
                      @Param("region") String region,
                      @Param("priority") Integer priority,
                      @Param("refreshedAt") Instant refreshedAt);

    /**
     * Takes the lock every refresh of the table writes under, until the
     * transaction ends. One for all countries, because two countries can
     * bring the same new service.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(537001)) AS locked", nativeQuery = true)
    Integer lockForReconcile();

    /**
     * Every service, most prominent anywhere first: the order for a country
     * whose own list could not be fetched, so the head of the picker is still
     * the big names rather than whatever starts with A.
     */
    @Query(value = """
            SELECT s.*
            FROM streaming_service s
            LEFT JOIN (SELECT streaming_service_id, MIN(display_priority) AS best
                       FROM streaming_service_region
                       GROUP BY streaming_service_id) r ON r.streaming_service_id = s.id
            ORDER BY r.best ASC NULLS LAST, s.name
            """, nativeQuery = true)
    List<StreamingService> findAllRanked();

    /** Drops what a country's latest refresh no longer lists. */
    @Modifying
    @Query(value = "DELETE FROM streaming_service_region WHERE region = :region AND refreshed_at < :before",
            nativeQuery = true)
    int forgetRegionRowsBefore(@Param("region") String region, @Param("before") Instant before);
}

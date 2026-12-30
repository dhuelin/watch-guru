package com.dhuelin.dev.watchguru.notifications.repository;

import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DeviceTokenRepository extends JpaRepository<DeviceToken, Long> {

    Optional<DeviceToken> findByToken(String token);

    List<DeviceToken> findByUserId(Long userId);

    void deleteByToken(String token);

    void deleteByUserIdAndToken(Long userId, String token);

    /** Forgets a user's devices past the {@code keep} seen last. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            delete from device_token
            where user_id = :userId and id not in (
                select id from device_token where user_id = :userId
                order by last_seen_at desc, id desc limit :keep)
            """, nativeQuery = true)
    int deleteAllButNewest(@Param("userId") Long userId, @Param("keep") int keep);

    @Modifying
    @Query("delete from DeviceToken d where d.lastSeenAt < :before")
    int deleteNotSeenSince(@Param("before") Instant before);

    /**
     * Everybody the scan could possibly notify.
     *
     * <p>Driving the scan off registered devices rather than off users means a
     * user who has never opened the app on a phone costs nothing at all, which
     * is most of the table on any given hour.
     */
    @Query("select distinct d.user.id from DeviceToken d")
    List<Long> findUserIdsWithDevices();
}

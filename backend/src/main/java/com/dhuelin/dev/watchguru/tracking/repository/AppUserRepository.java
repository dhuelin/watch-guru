package com.dhuelin.dev.watchguru.tracking.repository;

import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByEmail(String email);

    /** Every country a user has set, for the weekly streaming-service refresh (#537). */
    @Query("select distinct upper(u.region) from AppUser u where u.region is not null")
    List<String> findDistinctRegions();

    Optional<AppUser> findByAuthSubject(String authSubject);

    /**
     * Hard-deletes the user with a single statement, letting the database
     * cascade through watchlist items, episode watches, watch events and linked
     * accounts.
     *
     * <p>Deliberately not {@code JpaRepository.deleteById}: that loads the
     * entity and then deletes only what JPA knows about, which here is the user
     * row alone. Every child table declares {@code ON DELETE CASCADE} in
     * {@code V1__initial_schema.sql}, so a direct delete is both correct and one
     * round trip rather than several. Account deletion has to actually remove
     * the data -- both app stores require it, and a half-deleted account is
     * worse than none.
     */
    @Modifying
    @Query("delete from AppUser u where u.id = :id")
    int deleteAppUserById(@Param("id") Long id);

    /**
     * The user, with their row locked for the duration of the transaction.
     *
     * <p>Used by the new-episode scan so two workers cannot both read "two
     * notifications left today" and then send two each. The lock is per user
     * and the scan is hourly, so contention is between a scan and a retry of
     * itself rather than between users.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AppUser u where u.id = :id")
    Optional<AppUser> findByIdForUpdate(@Param("id") Long id);
}

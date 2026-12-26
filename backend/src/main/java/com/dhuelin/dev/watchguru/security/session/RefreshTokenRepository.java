package com.dhuelin.dev.watchguru.security.session;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /**
     * The family a token belongs to, without loading the token: rotation
     * takes the family's lock first and reads the token only after that.
     */
    @Query("select t.familyId from RefreshToken t where t.tokenHash = :tokenHash")
    Optional<UUID> findFamilyIdByTokenHash(@Param("tokenHash") String tokenHash);

    /**
     * The same lookup, holding the row until the transaction ends, so a
     * sign-out or an account deletion that touches the row waits for a
     * rotation in progress.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from RefreshToken t where t.tokenHash = :tokenHash")
    Optional<RefreshToken> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    /**
     * Whether a token issued after this one has been exchanged. Tokens of a
     * family are issued one after another, so for a spent token this asks
     * whether the session has moved on past it.
     */
    boolean existsByFamilyIdAndIdGreaterThanAndUsedAtIsNotNull(UUID familyId, Long id);

    /**
     * Retires the family's other tokens that were issued and never exchanged:
     * the answers of a repeated refresh that did not arrive, or were not kept.
     * One of them turning up later is treated as reuse.
     *
     * <p>Does not clear the persistence context: the caller goes on with the
     * token it holds, and the rows changed here are never loaded by it.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update RefreshToken t
               set t.revokedAt = :now, t.revokedReason = :reason
             where t.familyId = :familyId
               and t.id <> :keep
               and t.usedAt is null
               and t.revokedAt is null
            """)
    int supersedeUnused(@Param("familyId") UUID familyId,
                        @Param("keep") Long keep,
                        @Param("now") Instant now,
                        @Param("reason") String reason);

    /**
     * Revokes every unrevoked token in a family.
     *
     * <p>A bulk update rather than a load-and-save loop: this runs on the reuse
     * path, where the goal is to close the window as fast as possible, and the
     * number of rows is unbounded in principle.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update RefreshToken t
               set t.revokedAt = :now, t.revokedReason = :reason
             where t.familyId = :familyId
               and t.revokedAt is null
            """)
    int revokeFamily(@Param("familyId") UUID familyId,
                     @Param("now") Instant now,
                     @Param("reason") String reason);

    /** Revokes every session a user has, used on account deletion. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update RefreshToken t
               set t.revokedAt = :now, t.revokedReason = :reason
             where t.user.id = :userId
               and t.revokedAt is null
            """)
    int revokeAllForUser(@Param("userId") Long userId,
                         @Param("now") Instant now,
                         @Param("reason") String reason);

    /**
     * Drops rows that can no longer authenticate anything.
     *
     * <p>Expired and revoked tokens are kept for a grace period rather than
     * deleted on the spot: reuse detection needs to still find a token that was
     * revoked a moment ago, otherwise a replayed token looks merely unknown and
     * the family is never closed.
     */
    @Modifying
    @Query("delete from RefreshToken t where t.expiresAt < :before")
    int deleteExpiredBefore(@Param("before") Instant before);
}

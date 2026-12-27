package com.dhuelin.dev.watchguru.security.session;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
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
     * The same lookup, holding the row until the transaction ends. Rotation
     * is put in order by the family's lock, not by this one; the row lock
     * only makes a writer that goes by rows (the cleanup) wait.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from RefreshToken t where t.tokenHash = :tokenHash")
    Optional<RefreshToken> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    /**
     * Whether a token issued after this one has been exchanged, which for a
     * spent token means the session has moved on past it.
     *
     * <p>Ids stand for the order of issue here: every token of a family is
     * issued under the family's lock, from an identity column that hands out
     * one id at a time. A sequence that hands out ids in blocks would break
     * that.
     */
    boolean existsByFamilyIdAndIdGreaterThanAndUsedAtIsNotNull(UUID familyId, Long id);

    /** How many tokens of the family were issued after this one. */
    long countByFamilyIdAndIdGreaterThan(UUID familyId, Long id);

    /** The families in which a user still has a token that is not revoked. */
    @Query("select distinct t.familyId from RefreshToken t where t.user.id = :userId and t.revokedAt is null")
    List<UUID> findLiveFamilyIdsByUser(@Param("userId") Long userId);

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

    /** Revokes every session a user has; see {@code SessionService.revokeAllFor}, which holds the families' locks. */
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

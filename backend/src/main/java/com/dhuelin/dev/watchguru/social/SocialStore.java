package com.dhuelin.dev.watchguru.social;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Reads and writes the tables from V13.
 *
 * <p>Plain SQL, like the translation store: most of what happens here is one
 * row appearing or disappearing, and two taps on Follow from two phones must
 * both succeed rather than race on a primary key.
 *
 * <p>The visibility rules live in the queries that list people, not in Java
 * after the fact, so a page of results is a page of people the viewer may
 * see rather than a page with holes in it.
 */
@Repository
public class SocialStore {

    /**
     * A profile as stored. {@code hiddenAt} comes from {@code social_sanction}
     * and is set when a moderator has hidden the user.
     */
    public record Profile(long userId, String handle, String name, Visibility visibility,
                          int guidelinesVersion, Instant hiddenAt, boolean shareWatching, boolean webProfile) {

        public boolean hidden() {
            return hiddenAt != null;
        }

        /** Whether anybody other than its owner may find or see it. */
        public boolean discoverable() {
            return !hidden() && visibility != Visibility.ONLY_ME;
        }
    }

    private static final String PROFILE_COLUMNS =
            "p.user_id, p.handle, p.name, p.visibility, p.guidelines_version, s.hidden_at, p.share_watching,"
                    + " p.web_profile";

    /** Joined wherever a profile is read, so a sanction travels with it. */
    private static final String SANCTION = " LEFT JOIN social_sanction s ON s.user_id = p.user_id ";

    private static final RowMapper<Profile> PROFILE = (rs, row) -> {
        Timestamp hidden = rs.getTimestamp(6);
        return new Profile(rs.getLong(1), rs.getString(2), rs.getString(3),
                Visibility.valueOf(rs.getString(4)), rs.getInt(5), hidden == null ? null : hidden.toInstant(),
                rs.getBoolean(7), rs.getBoolean(8));
    };

    /**
     * Neither person has blocked the other. {@code p} is the profile being
     * listed, {@code ?} the viewer.
     */
    private static final String NOT_BLOCKED = " NOT EXISTS (SELECT 1 FROM user_block b"
            + " WHERE (b.blocker_id = ? AND b.blocked_id = p.user_id)"
            + " OR (b.blocker_id = p.user_id AND b.blocked_id = ?)) ";

    /**
     * What makes a viewing {@code e} of {@code p}'s shareable, for every query
     * that shows or acts on shared viewings, so they cannot drift apart: the
     * owner turned sharing on before it was both watched and logged; it is
     * not a file import nor part of a catch-up mark ("watched up to here"),
     * which writes many episodes at one instant; the title {@code t} is not
     * adult; and the owner is not hidden by a moderator ({@code s}).
     */
    private static final String SHAREABLE = """
             p.share_watching
              AND e.created_at >= p.share_watching_since
              AND e.watched_at >= p.share_watching_since
              AND NOT EXISTS (SELECT 1 FROM watch_event o
                              WHERE o.user_id = e.user_id AND o.title_id = e.title_id
                                AND o.watched_at = e.watched_at AND o.id <> e.id)
              AND e.origin <> 'FILE_IMPORT'
              AND NOT t.adult
              AND s.hidden_at IS NULL
            """;

    private final JdbcTemplate jdbc;

    public SocialStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- profiles ---------------------------------------------------------

    public Optional<Profile> profile(long userId) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS + " FROM social_profile p" + SANCTION + "WHERE p.user_id = ?",
                PROFILE, userId).stream().findFirst();
    }

    public Optional<Profile> byHandle(String handle) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS + " FROM social_profile p" + SANCTION + "WHERE p.handle = ?",
                PROFILE, handle).stream().findFirst();
    }

    /**
     * Creates or replaces the caller's profile. A handle somebody else holds
     * fails with {@code DuplicateKeyException} from the unique index, which is
     * the only check that cannot race.
     */
    public void saveProfile(long userId, String handle, String name, Visibility visibility,
                            int guidelinesVersion, boolean shareWatching, boolean webProfile, Instant now) {
        jdbc.update("""
                        INSERT INTO social_profile (user_id, handle, name, visibility, guidelines_version,
                                                    guidelines_accepted_at, created_at, updated_at,
                                                    share_watching, share_watching_since, web_profile)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN CAST(? AS timestamptz) END, ?)
                        ON CONFLICT (user_id) DO UPDATE SET
                            handle = EXCLUDED.handle,
                            name = EXCLUDED.name,
                            visibility = EXCLUDED.visibility,
                            -- Turning sharing on starts it from now; leaving it
                            -- on keeps the moment it started.
                            share_watching_since = CASE
                                WHEN NOT EXCLUDED.share_watching THEN NULL
                                WHEN social_profile.share_watching THEN social_profile.share_watching_since
                                ELSE EXCLUDED.share_watching_since END,
                            share_watching = EXCLUDED.share_watching,
                            web_profile = EXCLUDED.web_profile,
                            guidelines_accepted_at = CASE
                                WHEN social_profile.guidelines_version = EXCLUDED.guidelines_version
                                THEN social_profile.guidelines_accepted_at
                                ELSE EXCLUDED.guidelines_accepted_at END,
                            guidelines_version = EXCLUDED.guidelines_version,
                            updated_at = EXCLUDED.updated_at""",
                userId, handle, name, visibility.name(), guidelinesVersion,
                Timestamp.from(now), Timestamp.from(now), Timestamp.from(now),
                shareWatching, shareWatching, Timestamp.from(now), webProfile);
    }

    /**
     * Leaves the social side altogether: the profile and every follow in
     * either direction. Blocks stay, so leaving and coming back is not a way
     * round one.
     */
    public void deleteProfile(long userId) {
        jdbc.update("DELETE FROM follow WHERE follower_id = ? OR followee_id = ?", userId, userId);
        jdbc.update("DELETE FROM recommendation WHERE sender_id = ? OR recipient_id = ?", userId, userId);
        jdbc.update("DELETE FROM quiz WHERE author_id = ?", userId);
        jdbc.update("""
                        DELETE FROM viewing_like WHERE user_id = ?
                           OR watch_event_id IN (SELECT id FROM watch_event WHERE user_id = ?)""", userId, userId);
        // Whoever blocked this person keeps the handle and name it had, so
        // the block stays visible and can be undone (docs/PRIVACY.md).
        jdbc.update("""
                        UPDATE user_block b SET blocked_handle = p.handle, blocked_name = p.name
                        FROM social_profile p WHERE p.user_id = b.blocked_id AND b.blocked_id = ?""", userId);
        jdbc.update("DELETE FROM social_profile WHERE user_id = ?", userId);
    }

    /**
     * Profiles whose handle or name starts with {@code prefix}, that the
     * viewer may see: discoverable, not the viewer, no block either way.
     * Exact handle matches first, then shortest handle, so typing a whole
     * handle puts that person at the top.
     */
    public List<Profile> search(long viewerId, String prefix, int limit) {
        Match match = Match.of(prefix);
        if (match == null) {
            return List.of();
        }
        List<Object> args = new java.util.ArrayList<>(match.args());
        args.addAll(List.of(viewerId, viewerId, viewerId, match.handle(), match.handle(), match.handle() + "{", limit));
        return jdbc.query("SELECT " + PROFILE_COLUMNS + " FROM social_profile p" + SANCTION
                        + " WHERE " + Match.SQL
                        + " AND p.user_id <> ?"
                        + " AND s.hidden_at IS NULL"
                        + " AND p.visibility <> 'ONLY_ME'"
                        + " AND" + NOT_BLOCKED
                        + " ORDER BY (p.handle = ?) DESC, (p.handle COLLATE \"C\" >= ? AND p.handle COLLATE \"C\" < ?) DESC,"
                        + " length(p.handle), p.handle"
                        + " LIMIT ?",
                PROFILE, args.toArray());
    }

    /**
     * What somebody typed to find a person, as SQL over {@code p}: a handle
     * that starts with it, or a name in which every typed word starts a word
     * ("jo smi" finds "John Smith"). People search and the follower and
     * following lists match the same way.
     */
    record Match(boolean handleLike, String handle, String words) {

        static final String SQL = "((CAST(? AS boolean) AND p.handle COLLATE \"C\" >= ? AND p.handle COLLATE \"C\" < ?)"
                + " OR (CAST(? AS text) IS NOT NULL"
                + "     AND to_tsvector('simple', p.name) @@ to_tsquery('simple', CAST(? AS text))))";

        /** Null when nothing typed could match anybody. */
        static Match of(String prefix) {
            // A handle holds [a-z0-9_] only: anything else typed cannot start one.
            String handle = prefix.toLowerCase(java.util.Locale.ROOT);
            boolean handleLike = HANDLE_CHARS.matcher(handle).matches();
            // Letters and digits only, so the query is well formed whatever
            // was typed; Postgres lower-cases them its own way.
            String words = WORD.matcher(java.text.Normalizer.normalize(prefix, java.text.Normalizer.Form.NFC)).results()
                    .map(m -> m.group() + ":*")
                    .reduce((a, b) -> a + " & " + b)
                    .orElse(null);
            return handleLike || words != null ? new Match(handleLike, handle, words) : null;
        }

        List<Object> args() {
            return java.util.Arrays.asList(handleLike, handle, handle + "{", words, words);
        }
    }

    private static final java.util.regex.Pattern HANDLE_CHARS = java.util.regex.Pattern.compile("[a-z0-9_]+");
    // Marks too: Indic vowel signs, Arabic shadda and decomposed accents are
    // inside a word for Postgres, so they must not split one here.
    private static final java.util.regex.Pattern WORD = java.util.regex.Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");

    /** Which of {@code titleIds} are in {@code userId}'s library, whatever the status. */
    public java.util.Set<Long> inLibrary(long userId, java.util.Collection<Long> titleIds) {
        if (titleIds.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<Long> out = new java.util.HashSet<>();
        jdbc.query(con -> {
            var statement = con.prepareStatement(
                    "SELECT title_id FROM watchlist_item WHERE user_id = ? AND title_id = ANY (?)");
            statement.setLong(1, userId);
            statement.setArray(2, con.createArrayOf("bigint", titleIds.toArray()));
            return statement;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> out.add(rs.getLong("title_id")));
        return out;
    }

    // ---- follows ----------------------------------------------------------

    /** The follow row from one to the other, if any: "PENDING" or "ACCEPTED". */
    public Optional<String> followStatus(long followerId, long followeeId) {
        return jdbc.queryForList("SELECT status FROM follow WHERE follower_id = ? AND followee_id = ?",
                String.class, followerId, followeeId).stream().findFirst();
    }

    /**
     * Records a follow. An existing row is upgraded from pending to accepted
     * when {@code accepted}, and otherwise left alone, so following somebody
     * twice never turns an accepted follow back into a request.
     */
    public void follow(long followerId, long followeeId, boolean accepted, Instant now) {
        jdbc.update("""
                        INSERT INTO follow (follower_id, followee_id, status, created_at, accepted_at)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (follower_id, followee_id) DO UPDATE SET
                            status = 'ACCEPTED',
                            accepted_at = EXCLUDED.accepted_at
                        WHERE EXCLUDED.status = 'ACCEPTED' AND follow.status = 'PENDING'""",
                followerId, followeeId, accepted ? "ACCEPTED" : "PENDING", Timestamp.from(now),
                accepted ? Timestamp.from(now) : null);
    }

    /** Turns a pending request into a follow. False when there was no request. */
    public boolean accept(long followerId, long followeeId, Instant now) {
        return jdbc.update("""
                        UPDATE follow SET status = 'ACCEPTED', accepted_at = ?
                        WHERE follower_id = ? AND followee_id = ? AND status = 'PENDING'""",
                Timestamp.from(now), followerId, followeeId) > 0;
    }

    /** Accepts every waiting request, for an account that has just opened up to everyone. */
    public void acceptAll(long followeeId, Instant now) {
        jdbc.update("UPDATE follow SET status = 'ACCEPTED', accepted_at = ? WHERE followee_id = ? AND status = 'PENDING'",
                Timestamp.from(now), followeeId);
    }

    /** Removes a follow or a request, whichever there is. */
    public boolean unfollow(long followerId, long followeeId) {
        return jdbc.update("DELETE FROM follow WHERE follower_id = ? AND followee_id = ?", followerId, followeeId) > 0;
    }

    /**
     * Accepted followers of {@code userId}, newest first, as the viewer may
     * see them. The owner sees all of them; anybody else sees only the ones
     * who are themselves discoverable, so being in somebody's follower list
     * does not expose a profile its owner set to only me.
     */
    public List<Profile> followers(long userId, long viewerId, String query, int limit, int offset) {
        return connections("f.follower_id", "f.followee_id", userId, viewerId, query, limit, offset);
    }

    /** Whom {@code userId} follows, with the same rules as {@link #followers}. */
    public List<Profile> following(long userId, long viewerId, String query, int limit, int offset) {
        return connections("f.followee_id", "f.follower_id", userId, viewerId, query, limit, offset);
    }

    /** {@code query} null for everybody; otherwise only those it matches, as {@link Match}. */
    private List<Profile> connections(String other, String owner, long userId, long viewerId, String query,
                                      int limit, int offset) {
        Match match = query == null ? null : Match.of(query);
        if (query != null && match == null) {
            return List.of();
        }
        List<Object> args = new java.util.ArrayList<>(List.of(userId, userId == viewerId, viewerId, viewerId, viewerId));
        if (match != null) {
            args.addAll(match.args());
        }
        args.addAll(List.of(limit, offset));
        return jdbc.query("SELECT " + PROFILE_COLUMNS
                        + " FROM follow f JOIN social_profile p ON p.user_id = " + other + SANCTION
                        + " WHERE " + owner + " = ? AND f.status = 'ACCEPTED'"
                        + " AND s.hidden_at IS NULL"
                        + " AND (? OR p.visibility <> 'ONLY_ME' OR p.user_id = ?)"
                        + " AND " + NOT_BLOCKED
                        + (match != null ? " AND " + Match.SQL : "")
                        + " ORDER BY f.accepted_at DESC, p.handle LIMIT ? OFFSET ?",
                PROFILE, args.toArray());
    }

    /** How many entries {@link #followers} and {@link #following} would list in all. */
    public Counts counts(long userId, long viewerId) {
        String sql = "SELECT count(*) FROM follow f JOIN social_profile p ON p.user_id = %s" + SANCTION
                + " WHERE %s = ? AND f.status = 'ACCEPTED' AND s.hidden_at IS NULL"
                + " AND (? OR p.visibility <> 'ONLY_ME' OR p.user_id = ?)"
                + " AND" + NOT_BLOCKED;
        boolean owner = userId == viewerId;
        Integer followers = jdbc.queryForObject(sql.formatted("f.follower_id", "f.followee_id"), Integer.class,
                userId, owner, viewerId, viewerId, viewerId);
        Integer following = jdbc.queryForObject(sql.formatted("f.followee_id", "f.follower_id"), Integer.class,
                userId, owner, viewerId, viewerId, viewerId);
        return new Counts(followers == null ? 0 : followers, following == null ? 0 : following);
    }

    public record Counts(int followers, int following) {
    }

    private static final String REQUESTS = " FROM follow f JOIN social_profile p ON p.user_id = f.follower_id"
            + SANCTION
            + " WHERE f.followee_id = ? AND f.status = 'PENDING' AND s.hidden_at IS NULL"
            + " AND" + NOT_BLOCKED;

    /** Waiting requests to follow {@code userId}, newest first, from people not hidden or blocked. */
    public List<Profile> requests(long userId, int limit, int offset) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS + REQUESTS
                        + " ORDER BY f.created_at DESC, p.handle LIMIT ? OFFSET ?",
                PROFILE, userId, userId, userId, limit, offset);
    }

    public int requestCount(long userId) {
        Integer count = jdbc.queryForObject("SELECT count(*)" + REQUESTS,
                Integer.class, userId, userId, userId);
        return count == null ? 0 : count;
    }

    // ---- blocks -----------------------------------------------------------

    /**
     * Blocks, and ends every follow and request between the two in either
     * direction: a block that left the blocked person following would leave
     * them reading the feed it was meant to keep them out of.
     */
    public void block(long blockerId, long blockedId, Instant now) {
        jdbc.update("""
                        INSERT INTO user_block (blocker_id, blocked_id, created_at) VALUES (?, ?, ?)
                        ON CONFLICT DO NOTHING""",
                blockerId, blockedId, Timestamp.from(now));
        jdbc.update("""
                        DELETE FROM follow
                        WHERE (follower_id = ? AND followee_id = ?) OR (follower_id = ? AND followee_id = ?)""",
                blockerId, blockedId, blockedId, blockerId);
        jdbc.update("""
                        DELETE FROM recommendation
                        WHERE (sender_id = ? AND recipient_id = ?) OR (sender_id = ? AND recipient_id = ?)""",
                blockerId, blockedId, blockedId, blockerId);
        jdbc.update("""
                        DELETE FROM viewing_like l USING watch_event e
                        WHERE e.id = l.watch_event_id
                          AND ((l.user_id = ? AND e.user_id = ?) OR (l.user_id = ? AND e.user_id = ?))""",
                blockerId, blockedId, blockedId, blockerId);
    }

    public void unblock(long blockerId, long blockedId) {
        jdbc.update("DELETE FROM user_block WHERE blocker_id = ? AND blocked_id = ?", blockerId, blockedId);
    }

    /**
     * Unblocks somebody who has left Friends, known only by the handle they
     * had when they left: the one way to undo such a block.
     */
    public void unblockLeft(long blockerId, String handle) {
        jdbc.update("""
                        DELETE FROM user_block b
                        WHERE b.blocker_id = ? AND b.blocked_handle = ?
                          AND NOT EXISTS (SELECT 1 FROM social_profile p WHERE p.user_id = b.blocked_id)""",
                blockerId, handle);
    }

    public boolean blocks(long blockerId, long blockedId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM user_block WHERE blocker_id = ? AND blocked_id = ?)",
                Boolean.class, blockerId, blockedId));
    }

    /**
     * People the user has blocked, newest first: their profile as it is now,
     * or for somebody who has left Friends, the handle and name they had when
     * they left, so the block can still be seen and undone.
     */
    public List<Profile> blocked(long blockerId, int limit, int offset) {
        return jdbc.query("""
                        SELECT b.blocked_id, COALESCE(p.handle, b.blocked_handle), COALESCE(p.name, b.blocked_name),
                               COALESCE(p.visibility, 'ONLY_ME'), COALESCE(p.guidelines_version, 0), s.hidden_at,
                               COALESCE(p.share_watching, false), COALESCE(p.web_profile, false)
                        FROM user_block b
                        LEFT JOIN social_profile p ON p.user_id = b.blocked_id
                        LEFT JOIN social_sanction s ON s.user_id = b.blocked_id
                        WHERE b.blocker_id = ? AND COALESCE(p.handle, b.blocked_handle) IS NOT NULL
                        ORDER BY b.created_at DESC, b.blocked_id LIMIT ? OFFSET ?""",
                PROFILE, blockerId, limit, offset);
    }

    // ---- reports ----------------------------------------------------------

    /**
     * Files a report. A second report from the same person about the same
     * profile while the first is still open adds nothing, and is dropped
     * without telling them: the moderators already have it.
     *
     * @return whether a new report was filed
     */
    public boolean report(long reporterId, Profile reported, ReportReason reason, String note, Instant now) {
        return report(reporterId, reported, reason, note, "PROFILE", null, now);
    }

    /**
     * Files a report about a profile ("PROFILE") or something it sent
     * ("RECOMMENDATION"), keeping {@code content}, what that said. False when
     * the same reporter already has one open about the same person and kind.
     */
    public boolean report(long reporterId, Profile reported, ReportReason reason, String note,
                          String subject, String content, Instant now) {
        return jdbc.update("""
                        INSERT INTO user_report (reporter_id, reported_id, reason, note,
                                                 reported_handle, reported_name, created_at, subject, content)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING""",
                reporterId, reported.userId(), reason.name(), note, reported.handle(), reported.name(),
                Timestamp.from(now), subject, content) > 0;
    }

    /** Reports filed by one user in the last {@code since}, to stop one person flooding the queue. */
    public int reportsSince(long reporterId, Instant since) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM user_report WHERE reporter_id = ? AND created_at >= ?",
                Integer.class, reporterId, Timestamp.from(since));
        return count == null ? 0 : count;
    }

    // ---- likes ------------------------------------------------------------

    /** Likes on one feed card: how many people, and whether the viewer is one of them. */
    public record Likes(int count, boolean liked) {
        public static final Likes NONE = new Likes(0, false);

        /** Likes on a card from who likes each of its viewings. */
        public static Likes of(long viewerId, java.util.Collection<Long> eventIds,
                               java.util.Map<Long, java.util.Set<Long>> likers) {
            java.util.Set<Long> people = new java.util.HashSet<>();
            eventIds.forEach(id -> people.addAll(likers.getOrDefault(id, java.util.Set.of())));
            return new Likes(people.size(), people.contains(viewerId));
        }
    }

    /**
     * Whether the viewer may like a viewing: it is someone else's, and the
     * feed would show it to them, by the same rules as {@link #sharedViewings}
     * (as a viewing; whether it is the newest of its card does not matter).
     */
    public boolean likeable(long viewerId, long eventId, Instant since, Instant now) {
        Boolean found = jdbc.queryForObject("""
                        SELECT EXISTS (
                            SELECT 1 FROM watch_event e
                            JOIN social_profile p ON p.user_id = e.user_id
                            LEFT JOIN social_sanction s ON s.user_id = p.user_id
                            JOIN title t ON t.id = e.title_id
                            WHERE e.id = ?
                              AND e.user_id <> ?
                              AND e.watched_at >= ? AND e.watched_at <= ?
                              AND""" + SHAREABLE + """
                              AND p.visibility <> 'ONLY_ME'
                              AND""" + NOT_BLOCKED + """
                              AND EXISTS (SELECT 1 FROM follow f WHERE f.follower_id = ?
                                          AND f.followee_id = e.user_id AND f.status = 'ACCEPTED'))""",
                Boolean.class, eventId, viewerId, Timestamp.from(since), Timestamp.from(now),
                viewerId, viewerId, viewerId);
        return Boolean.TRUE.equals(found);
    }

    public void like(long userId, long eventId, Instant now) {
        jdbc.update("""
                        INSERT INTO viewing_like (watch_event_id, user_id, created_at) VALUES (?, ?, ?)
                        ON CONFLICT DO NOTHING""", eventId, userId, Timestamp.from(now));
    }

    /**
     * Who likes each of the viewings, by viewing. Likes from people a
     * moderator has hidden are left out.
     */
    public java.util.Map<Long, java.util.Set<Long>> likers(java.util.Collection<Long> eventIds) {
        if (eventIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Long, java.util.Set<Long>> out = new java.util.HashMap<>();
        jdbc.query(con -> {
            var statement = con.prepareStatement("""
                    SELECT l.watch_event_id, l.user_id
                    FROM viewing_like l
                    LEFT JOIN social_sanction s ON s.user_id = l.user_id
                    WHERE l.watch_event_id = ANY (?) AND s.hidden_at IS NULL""");
            statement.setArray(1, con.createArrayOf("bigint", eventIds.toArray()));
            return statement;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> out
                .computeIfAbsent(rs.getLong("watch_event_id"), k -> new java.util.HashSet<>())
                .add(rs.getLong("user_id")));
        return out;
    }

    public void unlike(long userId, java.util.Collection<Long> eventIds) {
        jdbc.update(con -> {
            var statement = con.prepareStatement(
                    "DELETE FROM viewing_like WHERE user_id = ? AND watch_event_id = ANY (?)");
            statement.setLong(1, userId);
            statement.setArray(2, con.createArrayOf("bigint", eventIds.toArray()));
            return statement;
        });
    }

    /** A like on one of the owner's viewings (#186): who, on which viewing, when. */
    public record ReceivedLike(Profile person, long eventId, Instant likedAt) {
    }

    /**
     * Likes on the owner's viewings that the owner may be shown: not from
     * somebody a moderator hid or who left Friends (no profile), and not
     * across a block either way.
     */
    private static final String LIKES_RECEIVED = " FROM viewing_like l"
            + " JOIN watch_event e ON e.id = l.watch_event_id"
            + " JOIN social_profile p ON p.user_id = l.user_id" + SANCTION
            + " WHERE e.user_id = ? AND l.user_id <> e.user_id AND s.hidden_at IS NULL AND" + NOT_BLOCKED;

    /** Likes on the owner's viewings, newest first. */
    public List<ReceivedLike> likesReceived(long ownerId, int limit, int offset) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS + ", l.watch_event_id, l.created_at" + LIKES_RECEIVED
                        + " ORDER BY l.created_at DESC, l.watch_event_id DESC, l.user_id DESC LIMIT ? OFFSET ?",
                (rs, row) -> new ReceivedLike(PROFILE.mapRow(rs, row), rs.getLong("watch_event_id"),
                        rs.getTimestamp("created_at").toInstant()),
                ownerId, ownerId, ownerId, limit, offset);
    }

    /** Likes made since the owner last looked, for the badge. */
    public int unseenLikes(long ownerId) {
        Integer count = jdbc.queryForObject("SELECT count(*)" + LIKES_RECEIVED
                        + " AND l.created_at > (SELECT likes_seen_at FROM social_profile WHERE user_id = ?)",
                Integer.class, ownerId, ownerId, ownerId, ownerId);
        return count == null ? 0 : count;
    }

    /** Marks likes up to {@code through} as seen; never moves the mark back. */
    public void markLikesSeen(long ownerId, Instant through) {
        jdbc.update("UPDATE social_profile SET likes_seen_at = GREATEST(likes_seen_at, ?) WHERE user_id = ?",
                Timestamp.from(through), ownerId);
    }

    /** Whose viewing this is, if anybody's. */
    public Optional<Long> viewingOwner(long eventId) {
        return jdbc.query("SELECT user_id FROM watch_event WHERE id = ?",
                (rs, row) -> rs.getLong(1), eventId).stream().findFirst();
    }

    /**
     * The people who like any of these viewings of the owner's, by the same
     * rules as {@link #likesReceived}, most recent like first.
     */
    public List<Profile> likersOf(long ownerId, java.util.Collection<Long> eventIds) {
        return jdbc.query(con -> {
            var statement = con.prepareStatement("SELECT " + PROFILE_COLUMNS + ", MAX(l.created_at) AS liked"
                    + LIKES_RECEIVED + " AND l.watch_event_id = ANY (?)"
                    + " GROUP BY " + PROFILE_COLUMNS + " ORDER BY liked DESC, p.user_id DESC");
            statement.setLong(1, ownerId);
            statement.setLong(2, ownerId);
            statement.setLong(3, ownerId);
            statement.setArray(4, con.createArrayOf("bigint", eventIds.toArray()));
            return statement;
        }, PROFILE);
    }

    /** A viewing's time, for walking back through a binge. */
    public record Moment(long id, Instant watchedAt) {
    }

    /**
     * The episodes of the same series the same person watched at or before
     * this viewing and no earlier than {@code since}, newest first, without
     * imports, catch-up marks and anything from before sharing started: what the feed would put on one card with
     * it, before the binge gap is applied. Just the viewing itself for a film.
     */
    public List<Moment> before(long eventId, Instant since) {
        return jdbc.query("""
                        SELECT o.id, o.watched_at FROM watch_event e
                        JOIN watch_event o ON o.user_id = e.user_id AND o.title_id = e.title_id
                        JOIN social_profile p ON p.user_id = e.user_id
                        WHERE e.id = ?
                          AND (o.id = e.id OR (e.episode_id IS NOT NULL AND o.episode_id IS NOT NULL
                               AND o.watched_at <= e.watched_at AND o.watched_at >= ?
                               AND o.created_at >= p.share_watching_since
                               AND o.watched_at >= p.share_watching_since
                               AND o.origin <> 'FILE_IMPORT'
                               AND NOT EXISTS (SELECT 1 FROM watch_event d
                                               WHERE d.user_id = o.user_id AND d.title_id = o.title_id
                                                 AND d.watched_at = o.watched_at AND d.id <> o.id)))
                        ORDER BY o.watched_at DESC, o.id DESC""",
                (rs, n) -> new Moment(rs.getLong("id"), rs.getTimestamp("watched_at").toInstant()),
                eventId, Timestamp.from(since));
    }

    // ---- watching ---------------------------------------------------------

    /**
     * One person the viewer follows who has watched a title, as the title
     * screen lists them.
     *
     * @param total how many such people there are in all, beyond the limit
     */
    public record TitleWatcher(long userId, Instant lastWatchedAt, int episodes, int total) {
    }

    /**
     * People the viewer follows who have watched a title, most recent first,
     * on the feed's terms (see {@link #sharedViewings}): sharing was on before
     * the viewing was watched and logged, it is not in the future, not a file
     * import and not a catch-up mark, the title is not adult, the person is
     * not hidden or only me, and neither has blocked the other. Without the
     * feed's 30-day window: a series someone finished last year is still
     * worth knowing about.
     */
    public List<TitleWatcher> titleWatchers(long viewerId, long titleId, Instant now, int limit) {
        return jdbc.query("""
                        SELECT e.user_id, MAX(e.watched_at) AS last_watched,
                               COUNT(DISTINCT e.episode_id) AS episodes, COUNT(*) OVER () AS total
                        FROM watch_event e
                        JOIN social_profile p ON p.user_id = e.user_id
                        LEFT JOIN social_sanction s ON s.user_id = p.user_id
                        JOIN title t ON t.id = e.title_id
                        WHERE e.title_id = ?
                          AND p.share_watching
                          AND e.created_at >= p.share_watching_since
                          AND e.watched_at >= p.share_watching_since
                          AND e.watched_at <= ?
                          AND NOT EXISTS (SELECT 1 FROM watch_event o
                                          WHERE o.user_id = e.user_id AND o.title_id = e.title_id
                                            AND o.watched_at = e.watched_at AND o.id <> e.id)
                          AND e.origin <> 'FILE_IMPORT'
                          AND NOT t.adult
                          AND s.hidden_at IS NULL
                          AND p.visibility <> 'ONLY_ME'
                          AND""" + NOT_BLOCKED + """
                          AND EXISTS (SELECT 1 FROM follow f WHERE f.follower_id = ?
                                      AND f.followee_id = e.user_id AND f.status = 'ACCEPTED')
                        GROUP BY e.user_id
                        ORDER BY last_watched DESC, e.user_id
                        LIMIT ?""",
                (rs, n) -> new TitleWatcher(rs.getLong("user_id"),
                        rs.getTimestamp("last_watched").toInstant(), rs.getInt("episodes"), rs.getInt("total")),
                titleId, Timestamp.from(now), viewerId, viewerId, viewerId, limit);
    }

    /**
     * The newest viewings a public web page may show (#258): what the owner
     * shares with followers, under the same {@link #SHAREABLE} rules, and only
     * while anybody may follow them, since a page anyone can open goes no
     * further than a follow anyone could make. Nothing older than
     * {@code since}, nothing in the future.
     */
    public List<Long> publicViewings(long userId, Instant since, Instant now, int limit) {
        String sql = """
                SELECT e.id FROM watch_event e
                JOIN social_profile p ON p.user_id = e.user_id
                LEFT JOIN social_sanction s ON s.user_id = p.user_id
                JOIN title t ON t.id = e.title_id
                WHERE e.user_id = ? AND e.watched_at >= ? AND e.watched_at <= ?
                  AND p.visibility = 'EVERYONE' AND p.web_profile AND
                """ + SHAREABLE + " ORDER BY e.watched_at DESC, e.id DESC LIMIT ?";
        return jdbc.queryForList(sql, Long.class, userId, Timestamp.from(since), Timestamp.from(now), limit);
    }

    /**
     * Shared viewings the viewer may see, newest first: from people they
     * follow (accepted), or from {@code onlyUserId} alone when given, which
     * may be the viewer themselves.
     *
     * <p>Everything that decides what is shared is here, in one query, so no
     * caller can forget a rule: the owner turned sharing on before it was
     * both watched and logged, so neither a first sync from Trakt nor a date
     * typed in the past can publish older viewing; it was watched in the
     * window and is not in the future; it did not come from a bulk file
     * import, nor from a catch-up mark ("watched up to here"), which writes
     * many episodes at one instant and is bookkeeping rather than viewing;
     * the title is not adult; the owner is not hidden, not only me (unless it
     * is the viewer), and neither has blocked the other.
     *
     * @param before only viewings strictly older than this position
     */
    public List<Long> sharedViewings(long viewerId, Long onlyUserId, Instant since, Instant now,
                                     Position before, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT e.id FROM watch_event e
                JOIN social_profile p ON p.user_id = e.user_id
                LEFT JOIN social_sanction s ON s.user_id = p.user_id
                JOIN title t ON t.id = e.title_id
                WHERE e.watched_at >= ? AND e.watched_at <= ? AND
                """).append(SHAREABLE);
        List<Object> args = new java.util.ArrayList<>(List.of(Timestamp.from(since), Timestamp.from(now)));
        if (onlyUserId != null && onlyUserId == viewerId) {
            sql.append(" AND e.user_id = ?");
            args.add(viewerId);
        } else {
            sql.append(" AND p.visibility <> 'ONLY_ME' AND").append(NOT_BLOCKED)
                    .append(" AND EXISTS (SELECT 1 FROM follow f WHERE f.follower_id = ?"
                            + " AND f.followee_id = e.user_id AND f.status = 'ACCEPTED')");
            args.add(viewerId);
            args.add(viewerId);
            args.add(viewerId);
            if (onlyUserId != null) {
                sql.append(" AND e.user_id = ?");
                args.add(onlyUserId);
            }
        }
        if (before != null) {
            sql.append(" AND (e.watched_at, e.id) < (?, ?)");
            args.add(Timestamp.from(before.watchedAt()));
            args.add(before.id());
        }
        sql.append(" ORDER BY e.watched_at DESC, e.id DESC LIMIT ?");
        args.add(limit);
        return jdbc.queryForList(sql.toString(), Long.class, args.toArray());
    }

    /**
     * Whether the user has another episode of the series watched after
     * {@code watchedAt} and no more than {@code gap} later, at or above
     * {@code from}: a run the page before {@code from} has already shown.
     */
    public boolean episodeAbove(long userId, long titleId, Instant watchedAt, java.time.Duration gap, Position from) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM watch_event e
                                       JOIN social_profile p ON p.user_id = e.user_id
                                       WHERE e.user_id = ? AND e.title_id = ? AND e.episode_id IS NOT NULL
                                         AND e.watched_at > ? AND e.watched_at <= ? AND e.watched_at <= now()
                                         AND (e.watched_at, e.id) >= (?, ?)
                                         AND NOT EXISTS (SELECT 1 FROM watch_event o
                                                         WHERE o.user_id = e.user_id AND o.title_id = e.title_id
                                                           AND o.watched_at = e.watched_at AND o.id <> e.id)
                                         AND e.created_at >= p.share_watching_since
                                         AND e.watched_at >= p.share_watching_since
                                         AND e.origin <> 'FILE_IMPORT')""",
                Boolean.class, userId, titleId, Timestamp.from(watchedAt), Timestamp.from(watchedAt.plus(gap)),
                Timestamp.from(from.watchedAt()), from.id()));
    }

    /** Profiles by user id, for naming the people on a page in one query. */
    public java.util.Map<Long, Profile> profiles(java.util.Collection<Long> userIds) {
        if (userIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Long, Profile> out = new java.util.HashMap<>();
        jdbc.query(con -> {
            var statement = con.prepareStatement(
                    "SELECT " + PROFILE_COLUMNS + " FROM social_profile p" + SANCTION + "WHERE p.user_id = ANY (?)");
            statement.setArray(1, con.createArrayOf("bigint", userIds.toArray()));
            return statement;
        }, PROFILE).forEach(p -> out.put(p.userId(), p));
        return out;
    }

    // ---- recommendations --------------------------------------------------

    /** A recommendation as its recipient sees it, with the sender's profile. */
    public record Recommendation(long id, Profile sender, long titleId, String note, Instant createdAt,
                                 boolean seen) {
    }

    private static final RowMapper<Recommendation> RECOMMENDATION = (rs, row) -> {
        // After the eight profile columns.
        Timestamp seen = rs.getTimestamp(13);
        return new Recommendation(rs.getLong(9), PROFILE.mapRow(rs, row), rs.getLong(10), rs.getString(11),
                rs.getTimestamp(12).toInstant(), seen != null);
    };

    /**
     * What the recipient may see: from a sender who is not hidden by a
     * moderator and with no block either way. A sender's later sanction or
     * block hides what they sent without deleting the evidence.
     */
    private static final String RECEIVED = " FROM recommendation r"
            + " JOIN social_profile p ON p.user_id = r.sender_id" + SANCTION
            + " WHERE r.recipient_id = ? AND r.dismissed_at IS NULL AND s.hidden_at IS NULL AND" + NOT_BLOCKED;

    /** Sends one; false when this sender already sent the recipient this title, dismissed or not. */
    public boolean recommend(long senderId, long recipientId, long titleId, String note, Instant now) {
        return jdbc.update("""
                        INSERT INTO recommendation (sender_id, recipient_id, title_id, note, created_at)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING""",
                senderId, recipientId, titleId, note, Timestamp.from(now)) > 0;
    }

    /** How many the sender has sent since {@code since}, dismissed or not. */
    public int recommendationsSince(long senderId, Instant since) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM recommendation WHERE sender_id = ? AND created_at >= ?",
                Integer.class, senderId, Timestamp.from(since));
        return count == null ? 0 : count;
    }

    /** The recipient's recommendations, newest first. */
    public List<Recommendation> received(long recipientId, int limit, int offset) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS + ", r.id, r.title_id, r.note, r.created_at, r.seen_at"
                        + RECEIVED + " ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?",
                RECOMMENDATION, recipientId, recipientId, recipientId, limit, offset);
    }

    public Optional<Recommendation> received(long recipientId, long id) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS + ", r.id, r.title_id, r.note, r.created_at, r.seen_at"
                        + RECEIVED + " AND r.id = ?",
                RECOMMENDATION, recipientId, recipientId, recipientId, id).stream().findFirst();
    }

    /** Recommendations the recipient has not looked at yet, for the badge. */
    public int unseenRecommendations(long recipientId) {
        Integer count = jdbc.queryForObject("SELECT count(*)" + RECEIVED + " AND r.seen_at IS NULL",
                Integer.class, recipientId, recipientId, recipientId);
        return count == null ? 0 : count;
    }

    /**
     * Marks as seen what the recipient has been shown: everything up to
     * {@code throughId}, so one that arrived after the list was read keeps
     * its badge. Null marks everything.
     */
    public void markRecommendationsSeen(long recipientId, Long throughId, Instant now) {
        jdbc.update("UPDATE recommendation SET seen_at = ? WHERE recipient_id = ? AND seen_at IS NULL"
                        + " AND (CAST(? AS bigint) IS NULL OR id <= ?)",
                Timestamp.from(now), recipientId, throughId, throughId);
    }

    /** Takes one out of the recipient's list; anybody else's id does nothing. */
    public void dismiss(long recipientId, long id, Instant now) {
        jdbc.update("UPDATE recommendation SET dismissed_at = ? WHERE recipient_id = ? AND id = ? AND dismissed_at IS NULL",
                Timestamp.from(now), recipientId, id);
    }

    /** Serialises one sender's sends within the transaction, so two at once cannot both pass the daily cap. */
    public void lockSender(long senderId) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(?)", senderId);
    }

    /** Where a page of viewings ends, so the next can start after it. */
    public record Position(Instant watchedAt, long id) {
    }

    // ---- sanctions and limits ---------------------------------------------

    /** Whether a moderator has barred the user from having a profile at all. */
    public boolean banned(long userId) {
        // Either a ban on this account, or one kept from an earlier account
        // with the same sign-in that was deleted while banned (V26).
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM social_sanction WHERE user_id = ? AND banned_at IS NOT NULL)
                            OR EXISTS (SELECT 1 FROM app_user u
                                       JOIN social_ban b
                                         ON b.subject_hash = encode(sha256(convert_to(u.auth_subject, 'UTF8')), 'hex')
                                       WHERE u.id = ? AND b.banned_at > now() - INTERVAL '2 years')""",
                Boolean.class, userId, userId));
    }

    /**
     * Whether {@code handle} was let go of by somebody else less than 14 days
     * ago (V26). Its former owner may take it back.
     */
    public boolean handleHeld(String handle, long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM social_handle_hold
                                       WHERE handle = ? AND former_user_id <> ? AND held_until > now())""",
                Boolean.class, handle, userId));
    }

    /** Follows and requests the user has started since {@code since}, whether they still stand or not. */
    public int followsSince(long followerId, Instant since) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM follow_log WHERE follower_id = ? AND created_at >= ?",
                Integer.class, followerId, Timestamp.from(since));
        return count == null ? 0 : count;
    }

    /**
     * Holds the user's follow cap until the transaction ends, so parallel
     * follows cannot all pass the check before any of them is counted.
     */
    public void lockFollowCap(long followerId) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(?, ?)", 9601, (int) followerId);
    }

    /** Counts a follow or request towards the daily cap, and forgets entries too old to count. */
    public void logFollow(long followerId, Instant now) {
        jdbc.update("DELETE FROM follow_log WHERE follower_id = ? AND created_at < ?",
                followerId, Timestamp.from(now.minus(java.time.Duration.ofDays(2))));
        jdbc.update("INSERT INTO follow_log (follower_id, created_at) VALUES (?, ?)",
                followerId, Timestamp.from(now));
    }

    /**
     * Every follow row between the viewer and any of {@code others}, in one
     * query, so a page of people costs one lookup rather than two per row.
     */
    public List<Edge> edges(long viewerId, List<Long> others) {
        if (others.isEmpty()) {
            return List.of();
        }
        return jdbc.query(con -> {
            var statement = con.prepareStatement("""
                    SELECT follower_id, followee_id, status FROM follow
                    WHERE (follower_id = ? AND followee_id = ANY (?))
                       OR (followee_id = ? AND follower_id = ANY (?))""");
            var ids = con.createArrayOf("bigint", others.toArray());
            statement.setLong(1, viewerId);
            statement.setArray(2, ids);
            statement.setLong(3, viewerId);
            statement.setArray(4, ids);
            return statement;
        }, (rs, row) -> new Edge(rs.getLong(1), rs.getLong(2), rs.getString(3)));
    }

    /** One follow row: who follows whom, and whether it is accepted yet. */
    public record Edge(long followerId, long followeeId, String status) {
    }
}

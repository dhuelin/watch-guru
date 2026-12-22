package com.dhuelin.dev.watchguru.tracking.lists;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The user_list and user_list_item tables: a user's own lists of titles
 * (#256), each in the order they chose.
 *
 * <p>Only {@link #lists}, {@link #head} and {@link #delete} filter by owner
 * themselves. Every other method takes a list id that the caller has already
 * checked with {@code head(userId, listId)}; a wrong or foreign id must read
 * as a list that does not exist.
 */
@Repository
public class ListStore {

    /** A list without its items, as the overview shows it. */
    public record ListSummary(
            long id,
            String name,
            String description,
            String shareToken,
            int itemCount,
            List<String> posterPaths,
            boolean containsTitle,
            Instant updatedAt
    ) {
    }

    /**
     * A list's own fields and its owner. The owner's Friends name and
     * @handle, never the account name (that comes from Apple or Google and
     * is often a legal name); both null without a Friends profile.
     */
    public record ListHead(
            long id,
            long userId,
            String ownerName,
            String ownerHandle,
            String name,
            String description,
            String shareToken,
            Instant updatedAt
    ) {
    }

    /** One title on a list, with what a row or poster tile needs. */
    public record ListItem(
            long titleId,
            String primaryTitle,
            TitleType titleType,
            String posterPath,
            LocalDate releaseDate,
            LocalDate firstAirDate,
            String note,
            Instant addedAt
    ) {
    }

    /** How many posters the overview shows per list. */
    public static final int PREVIEW_POSTERS = 4;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;

    public ListStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The user's lists, most recently changed first. With a title id, each
     * says whether that title is on it, for the "Add to list" picker.
     */
    public List<ListSummary> lists(long userId, Long titleId) {
        List<ListHead> heads = jdbc.query("""
                        select l.id, l.user_id, p.name as owner_name, p.handle as owner_handle, l.name,
                               l.description, l.share_token, l.updated_at
                        from user_list l
                        left join social_profile p on p.user_id = l.user_id
                        where l.user_id = ?
                        order by l.updated_at desc, l.id desc""",
                HEAD, userId);
        if (heads.isEmpty()) {
            return List.of();
        }
        List<Long> ids = heads.stream().map(ListHead::id).toList();
        String marks = marks(ids);

        Map<Long, Integer> counts = new HashMap<>();
        jdbc.query("select list_id, count(*) as n from user_list_item where list_id in (" + marks
                        + ") group by list_id",
                rs -> {
                    counts.put(rs.getLong("list_id"), rs.getInt("n"));
                }, ids.toArray());

        Map<Long, List<String>> posters = new HashMap<>();
        jdbc.query("""
                        select i.list_id, t.poster_path
                        from (select list_id, title_id,
                                     row_number() over (partition by list_id order by position) as rn
                              from user_list_item where list_id in (""" + marks + """
                        )) i
                        join title t on t.id = i.title_id
                        where i.rn <= ?
                        order by i.list_id, i.rn""",
                rs -> {
                    String path = rs.getString("poster_path");
                    if (path != null) {
                        posters.computeIfAbsent(rs.getLong("list_id"), k -> new ArrayList<>()).add(path);
                    }
                }, append(ids, PREVIEW_POSTERS));

        Set<Long> containing = titleId == null ? Set.of() : Set.copyOf(jdbc.queryForList(
                "select list_id from user_list_item where title_id = ? and list_id in (" + marks + ")",
                Long.class, prepend(titleId, ids)));

        return heads.stream()
                .map(h -> new ListSummary(h.id(), h.name(), h.description(), h.shareToken(),
                        counts.getOrDefault(h.id(), 0), posters.getOrDefault(h.id(), List.of()),
                        containing.contains(h.id()), h.updatedAt()))
                .toList();
    }

    public int count(long userId) {
        Integer n = jdbc.queryForObject("select count(*) from user_list where user_id = ?", Integer.class, userId);
        return n == null ? 0 : n;
    }

    public long create(long userId, String name, String description, Instant now) {
        Long id = jdbc.queryForObject("""
                        insert into user_list (user_id, name, description, created_at, updated_at)
                        values (?, ?, ?, ?, ?) returning id""",
                Long.class, userId, name, description, Timestamp.from(now), Timestamp.from(now));
        return id == null ? 0 : id;
    }

    public Optional<ListHead> head(long userId, long listId) {
        return jdbc.query("""
                        select l.id, l.user_id, p.name as owner_name, p.handle as owner_handle, l.name,
                               l.description, l.share_token, l.updated_at
                        from user_list l
                        left join social_profile p on p.user_id = l.user_id
                        where l.id = ? and l.user_id = ?""",
                HEAD, listId, userId).stream().findFirst();
    }

    /**
     * A shared list, for this reader. Somebody the owner blocked, or who
     * blocked the owner, finds nothing, as with every other social read. An
     * owner whose profile a moderator hid stays nameless.
     */
    public Optional<ListHead> byShareToken(String token, long viewerId) {
        return jdbc.query("""
                        select l.id, l.user_id,
                               case when s.hidden_at is null then p.name end as owner_name,
                               case when s.hidden_at is null then p.handle end as owner_handle,
                               l.name, l.description, l.share_token, l.updated_at
                        from user_list l
                        left join social_profile p on p.user_id = l.user_id
                        left join social_sanction s on s.user_id = l.user_id
                        where l.share_token = ?
                          and not exists (select 1 from user_block b
                                          where (b.blocker_id = l.user_id and b.blocked_id = ?)
                                             or (b.blocker_id = ? and b.blocked_id = l.user_id))""",
                HEAD, token, viewerId, viewerId).stream().findFirst();
    }

    /** In the order the owner chose. */
    public List<ListItem> items(long listId) {
        return jdbc.query("""
                        select t.id, t.primary_title, t.title_type, t.poster_path, t.release_date,
                               t.first_air_date, i.note, i.added_at
                        from user_list_item i
                        join title t on t.id = i.title_id
                        where i.list_id = ?
                        order by i.position""",
                ITEM, listId);
    }

    public Optional<ListItem> item(long listId, long titleId) {
        return jdbc.query("""
                        select t.id, t.primary_title, t.title_type, t.poster_path, t.release_date,
                               t.first_air_date, i.note, i.added_at
                        from user_list_item i
                        join title t on t.id = i.title_id
                        where i.list_id = ? and i.title_id = ?""",
                ITEM, listId, titleId).stream().findFirst();
    }

    public int itemCount(long listId) {
        Integer n = jdbc.queryForObject("select count(*) from user_list_item where list_id = ?",
                Integer.class, listId);
        return n == null ? 0 : n;
    }

    /** Name and description as given; null for a field leaves it as it is. */
    public void rename(long listId, String name, String description, boolean clearDescription, Instant now) {
        jdbc.update("""
                        update user_list
                        set name = coalesce(?, name),
                            description = case when ? then null else coalesce(?, description) end,
                            updated_at = ?
                        where id = ?""",
                name, clearDescription, description, Timestamp.from(now), listId);
    }

    /**
     * Shares the list by link, or takes the share back. Sharing a list that is
     * already shared keeps its link; taking it back forgets the token, so the
     * old link stops working for good.
     */
    public void share(long listId, boolean shared, Instant now) {
        if (shared) {
            jdbc.update("update user_list set share_token = coalesce(share_token, ?), updated_at = ? where id = ?",
                    newToken(), Timestamp.from(now), listId);
        } else {
            jdbc.update("update user_list set share_token = null, updated_at = ? where id = ?",
                    Timestamp.from(now), listId);
        }
    }

    public boolean delete(long userId, long listId) {
        return jdbc.update("delete from user_list where id = ? and user_id = ?", listId, userId) > 0;
    }

    /**
     * Adds a title at the end, unless it is on the list already: adding twice
     * changes nothing, so a double tap or a retry is harmless. The list row is
     * locked first, so two adds at once take the next two positions instead of
     * the same one.
     *
     * @return whether the title was new on the list
     */
    @Transactional
    public boolean add(long listId, long titleId, String note, Instant now) {
        lock(listId);
        Integer exists = jdbc.queryForObject(
                "select count(*) from user_list_item where list_id = ? and title_id = ?",
                Integer.class, listId, titleId);
        if (exists != null && exists > 0) {
            return false;
        }
        jdbc.update("""
                        insert into user_list_item (list_id, title_id, position, note, added_at)
                        values (?, ?, (select coalesce(max(position), -1) + 1 from user_list_item where list_id = ?),
                                ?, ?)""",
                listId, titleId, listId, note, Timestamp.from(now));
        touch(listId, now);
        return true;
    }

    public boolean setNote(long listId, long titleId, String note, Instant now) {
        boolean changed = jdbc.update("update user_list_item set note = ? where list_id = ? and title_id = ?",
                note, listId, titleId) > 0;
        if (changed) {
            touch(listId, now);
        }
        return changed;
    }

    public boolean remove(long listId, long titleId, Instant now) {
        boolean removed = jdbc.update("delete from user_list_item where list_id = ? and title_id = ?",
                listId, titleId) > 0;
        if (removed) {
            touch(listId, now);
        }
        return removed;
    }

    /**
     * Puts the titles in this order. The caller checks that it names every
     * title on the list once; under the lock nothing can be added in between.
     */
    @Transactional
    public boolean reorder(long listId, List<Long> titleIds, Instant now) {
        lock(listId);
        List<Long> current = jdbc.queryForList("select title_id from user_list_item where list_id = ?",
                Long.class, listId);
        if (current.size() != titleIds.size() || !Set.copyOf(current).equals(Set.copyOf(titleIds))) {
            return false;
        }
        List<Object[]> rows = new ArrayList<>(titleIds.size());
        for (int i = 0; i < titleIds.size(); i++) {
            rows.add(new Object[]{i, listId, titleIds.get(i)});
        }
        jdbc.batchUpdate("update user_list_item set position = ? where list_id = ? and title_id = ?", rows);
        touch(listId, now);
        return true;
    }

    /**
     * The user's list with this exact name, the oldest if there are several
     * (#256: an import adds to the list it made last time rather than
     * starting another).
     */
    public Optional<Long> idByName(long userId, String name) {
        return jdbc.queryForList("select id from user_list where user_id = ? and name = ? order by id limit 1",
                Long.class, userId, name).stream().findFirst();
    }

    /** Whether a title with this id exists. */
    public boolean titleExists(long titleId) {
        Integer n = jdbc.queryForObject("select count(*) from title where id = ?", Integer.class, titleId);
        return n != null && n > 0;
    }

    private void lock(long listId) {
        jdbc.queryForList("select id from user_list where id = ? for update", Long.class, listId);
    }

    private void touch(long listId, Instant now) {
        jdbc.update("update user_list set updated_at = ? where id = ?", Timestamp.from(now), listId);
    }

    /** 128 random bits, URL-safe: a link nobody can guess. */
    static String newToken() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String marks(Collection<?> values) {
        return String.join(",", values.stream().map(v -> "?").toList());
    }

    private static Object[] append(List<Long> ids, Object last) {
        Object[] args = new Object[ids.size() + 1];
        for (int i = 0; i < ids.size(); i++) {
            args[i] = ids.get(i);
        }
        args[ids.size()] = last;
        return args;
    }

    private static Object[] prepend(Object first, List<Long> ids) {
        Object[] args = new Object[ids.size() + 1];
        args[0] = first;
        for (int i = 0; i < ids.size(); i++) {
            args[i + 1] = ids.get(i);
        }
        return args;
    }

    private static final RowMapper<ListHead> HEAD = (rs, n) -> new ListHead(
            rs.getLong("id"),
            rs.getLong("user_id"),
            rs.getString("owner_name"),
            rs.getString("owner_handle"),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("share_token"),
            rs.getTimestamp("updated_at").toInstant());

    private static final RowMapper<ListItem> ITEM = (rs, n) -> new ListItem(
            rs.getLong("id"),
            rs.getString("primary_title"),
            TitleType.valueOf(rs.getString("title_type")),
            rs.getString("poster_path"),
            rs.getObject("release_date", LocalDate.class),
            rs.getObject("first_air_date", LocalDate.class),
            rs.getString("note"),
            rs.getTimestamp("added_at").toInstant());
}

package com.dhuelin.dev.watchguru.tracking.favourites;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/** The favourite_title table: a user's up to four favourites, in order. */
@Repository
public class FavouriteStore {

    /** One favourite, with what a poster tile needs. */
    public record Favourite(
            long titleId,
            String primaryTitle,
            TitleType titleType,
            String posterPath,
            LocalDate releaseDate,
            LocalDate firstAirDate
    ) {
    }

    private final JdbcTemplate jdbc;

    public FavouriteStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** In the order the user chose. */
    public List<Favourite> list(long userId) {
        return list(userId, false);
    }

    /**
     * For a public web page (#258): the same, without adult titles, which
     * are never shown to anyone but their owner.
     */
    public List<Favourite> listPublic(long userId) {
        return list(userId, true);
    }

    private List<Favourite> list(long userId, boolean publicOnly) {
        return jdbc.query("""
                        select t.id, t.primary_title, t.title_type, t.poster_path, t.release_date, t.first_air_date
                        from favourite_title f
                        join title t on t.id = f.title_id
                        where f.user_id = ? and (not ? or not t.adult)
                        order by f.position""",
                (rs, n) -> new Favourite(
                        rs.getLong("id"),
                        rs.getString("primary_title"),
                        TitleType.valueOf(rs.getString("title_type")),
                        rs.getString("poster_path"),
                        rs.getObject("release_date", LocalDate.class),
                        rs.getObject("first_air_date", LocalDate.class)),
                userId, publicOnly);
    }

    /** How many of these ids are titles that exist. */
    public int countExisting(Collection<Long> titleIds) {
        if (titleIds.isEmpty()) {
            return 0;
        }
        String marks = String.join(",", titleIds.stream().map(id -> "?").toList());
        Integer found = jdbc.queryForObject(
                "select count(*) from title where id in (" + marks + ")", Integer.class, titleIds.toArray());
        return found == null ? 0 : found;
    }

    /**
     * Replaces the whole list in one transaction, so a reader never sees half
     * of it. The user's row is locked first: two saves at once (two devices)
     * then run one after the other, instead of both inserting position 0 and
     * the second failing on the key.
     */
    @Transactional
    public void replace(long userId, List<Long> titleIds) {
        jdbc.queryForList("select id from app_user where id = ? for update", Long.class, userId);
        jdbc.update("delete from favourite_title where user_id = ?", userId);
        for (int i = 0; i < titleIds.size(); i++) {
            jdbc.update("insert into favourite_title (user_id, position, title_id) values (?, ?, ?)",
                    userId, i, titleIds.get(i));
        }
    }
}

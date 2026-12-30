package com.dhuelin.dev.watchguru.tracking.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.Set;

/**
 * A time zone's name as the database knows it (#477).
 *
 * <p>Java and Postgres each bring their own list. They differ when one is
 * newer, and some systems install Postgres without the old names a phone may
 * still send ({@code Asia/Calcutta}). A name Postgres does not know fails the
 * whole query, and with it the statistics and the web profile, until the
 * account has another zone.
 */
@Component
public class DatabaseZones {

    private final JdbcTemplate jdbc;
    /** Read once: the list only changes with the database's own packages. */
    private volatile Set<String> known;

    public DatabaseZones(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String nameOf(ZoneId zone) {
        Set<String> names = known;
        if (names == null) {
            names = Set.copyOf(jdbc.queryForList("select name from pg_timezone_names", String.class));
            known = names;
        }
        return nameIn(names, zone);
    }

    /** The zone's own name, or another for the same rules, or else UTC. */
    static String nameIn(Set<String> names, ZoneId zone) {
        if (names.contains(zone.getId())) {
            return zone.getId();
        }
        return ZoneId.getAvailableZoneIds().stream()
                .filter(names::contains)
                .filter(id -> ZoneId.of(id).getRules().equals(zone.getRules()))
                .sorted()
                .findFirst()
                .orElse("UTC");
    }
}

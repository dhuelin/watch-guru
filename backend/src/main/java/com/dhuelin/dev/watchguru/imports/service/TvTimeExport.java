package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads TV Time's own data export: the ZIP of CSV files an account could
 * download until the service closed in July 2026 (#421).
 *
 * <ul>
 *   <li>{@code tracking-prod-records-v2.csv}: one table written out whole. A
 *       row whose {@code key} starts "user-series-" is a series on the
 *       account, one that starts "watch-episode-" a watched episode;</li>
 *   <li>{@code tracking-prod-records.csv}: films, one row for each thing
 *       done with one ({@code type} "follow", "towatch", "watch"), joined by
 *       the film's {@code uuid};</li>
 *   <li>{@code seen_episode_latest.csv}: watched episodes once more, by the
 *       name of the series only. Read where the first file is missing.</li>
 * </ul>
 *
 * <p>What a row means is what it means in {@link TvTimeParser}: a watched
 * episode or film is a viewing, a series or film with nothing watched goes to
 * the Watchlist, specials are left out, a rewatch counts once. An episode
 * carries the same reference here as there (TheTVDB's id of the episode), so
 * somebody who imports both kinds of file gets each viewing once.
 *
 * <p>TV Time never documented this export. What is read here follows what
 * people who took their own export apart have written down (the sources are
 * in docs/IMPORT.md), and it is read with some give: columns that go by two
 * names, numbers written as {@code 7.428568e+06}, times as text or as a
 * count since 1970. What still cannot be read is said in the preview rather
 * than guessed at.
 */
final class TvTimeExport {

    static final String SERIES_FILE = "tracking-prod-records-v2.csv";
    static final String FILMS_FILE = "tracking-prod-records.csv";
    static final String SEEN_FILE = "seen_episode_latest.csv";

    private static final List<String> FILES = List.of(SERIES_FILE, FILMS_FILE, SEEN_FILE);

    /**
     * Rows that could not be read are listed one by one up to here. A file in
     * a shape nobody expected has thousands of them, all alike.
     */
    static final int MAX_PROBLEMS = 20;

    private enum Kind { SERIES, FILMS, SEEN }

    private TvTimeExport() {
    }

    /** Whether a file of an archive is one this reads, by its name. */
    static boolean wants(String path) {
        return FILES.contains(ExportZip.baseName(path));
    }

    static boolean holds(Map<String, String> archive) {
        return archive.keySet().stream().anyMatch(TvTimeExport::wants);
    }

    /** The export as it was downloaded: every file of it that is read, by path. */
    static ImportParser.Parsed parse(Map<String, String> archive) {
        Reading reading = new Reading();
        String series = pick(archive, SERIES_FILE);
        String films = pick(archive, FILMS_FILE);
        String seen = pick(archive, SEEN_FILE);
        boolean seriesRead = series != null && reading.file(SERIES_FILE, series, Kind.SERIES);
        if (films != null) {
            reading.file(FILMS_FILE, films, Kind.FILMS);
        }
        if (!seriesRead && seen != null) {
            reading.file(SEEN_FILE, seen, Kind.SEEN);
        }
        return reading.finish();
    }

    /** One CSV of the export, picked on its own; null for any other CSV. */
    static ImportParser.Parsed parseOne(List<List<String>> csv) {
        Kind kind = kind(csv.getFirst());
        if (kind == null) {
            return null;
        }
        Reading reading = new Reading();
        reading.rows(csv, kind);
        return reading.finish();
    }

    /** The file of that name nearest the top: an export unpacked and zipped again sits in a folder. */
    private static String pick(Map<String, String> archive, String name) {
        String best = null;
        for (String path : archive.keySet()) {
            if (ExportZip.baseName(path).equals(name)
                    && (best == null || depth(path) < depth(best)
                    || (depth(path) == depth(best) && path.compareTo(best) < 0))) {
                best = path;
            }
        }
        return best == null ? null : archive.get(best);
    }

    private static int depth(String path) {
        return (int) path.chars().filter(c -> c == '/').count();
    }

    /** Which of the three files a header row belongs to, or null. */
    private static Kind kind(List<String> header) {
        Set<String> names = new HashSet<>();
        for (String name : header) {
            names.add(name.trim().toLowerCase(Locale.ROOT));
        }
        if (names.contains("series_name") && (names.contains("key") || names.contains("s_id"))) {
            return Kind.SERIES;
        }
        if (names.contains("movie_name") && (names.contains("key") || names.contains("uuid"))) {
            return Kind.FILMS;
        }
        if (names.contains("tv_show_name") && names.contains("episode_id")) {
            return Kind.SEEN;
        }
        return null;
    }

    /** A series on the account. */
    private record Show(String name, Long tvdb, boolean later, boolean archived, boolean begun) {
    }

    /** A watched episode. */
    private record Watched(String name, Long tvdb, Long id, int season, int episode,
                           boolean special, boolean rewatched, LocalDate day) {
    }

    /** A film, put together from its rows. */
    private static final class Film {
        String uuid;
        String name;
        Integer year;
        boolean watched;
        boolean rewatched;
        LocalDate day;
    }

    /** What the files gave, and what they hold that does not come across. */
    private static final class Reading {
        private final List<ImportRow> rows = new ArrayList<>();
        private final List<String> problems = new ArrayList<>();
        private final TvTimeParser.Counts counts = new TvTimeParser.Counts();
        private int unlisted;
        private int films;
        private int byName;
        private int stopped;
        private int unreadableDates;
        private String unreadableDate;

        boolean file(String name, String text, Kind expected) {
            List<List<String>> csv = CsvReader.parse(text);
            if (csv.isEmpty() || kind(csv.getFirst()) != expected) {
                problems.add(name + " is not in the shape TV Time's export had and was left out.");
                return false;
            }
            rows(csv, expected);
            return true;
        }

        void rows(List<List<String>> csv, Kind kind) {
            Map<String, Integer> columns = ImportParser.index(csv.getFirst());
            switch (kind) {
                case SERIES -> series(columns, csv);
                case FILMS -> films(columns, csv);
                case SEEN -> seen(columns, csv);
            }
        }

        private void series(Map<String, Integer> columns, List<List<String>> csv) {
            Map<String, Show> shows = new LinkedHashMap<>();
            List<Watched> watched = new ArrayList<>();
            boolean keyed = columns.containsKey("key");

            for (int i = 1; i < csv.size(); i++) {
                List<String> row = csv.get(i);
                String key = text(columns, row, "key");
                String name = text(columns, row, "series_name");
                Integer season = whole(either(columns, row, "season_number", "s_no"));
                Integer episode = whole(either(columns, row, "episode_number", "ep_no"));
                Long tvdb = number(either(columns, row, "s_id", "series_id"));

                // The key says what a row is. A file without that column is
                // read by what its rows carry.
                boolean isEpisode = keyed
                        ? key != null && key.startsWith("watch-episode-")
                        : season != null && episode != null;
                boolean isShow = keyed
                        ? key != null && key.startsWith("user-series-")
                        : !isEpisode && name != null;

                if (isEpisode) {
                    if (name == null || season == null || episode == null) {
                        problem("Line " + (i + 1) + ": a watched episode without "
                                + (name == null ? "the name of its series." : "its season and episode number."));
                        continue;
                    }
                    watched.add(new Watched(name, tvdb,
                            number(either(columns, row, "ep_id", "episode_id")),
                            season, episode,
                            season == 0 || truth(text(columns, row, "is_special")),
                            positive(text(columns, row, "rewatch_count")),
                            earlier(day(text(columns, row, "created_at")), day(text(columns, row, "updated_at")))));
                } else if (isShow && name != null) {
                    String recent = text(columns, row, "most_recent_ep_watched");
                    shows.putIfAbsent(identity(name, tvdb), new Show(name, tvdb,
                            truth(text(columns, row, "is_for_later")),
                            truth(text(columns, row, "is_archived")),
                            recent != null && recent.contains("ep_")));
                }
                // Anything else is the account's totals, or a record of
                // another kind.
            }

            // An episode row may name its series and leave the id to the
            // series' own row.
            Map<String, Long> tvdbByName = new HashMap<>();
            for (Show show : shows.values()) {
                if (show.tvdb() != null) {
                    tvdbByName.putIfAbsent(lower(show.name()), show.tvdb());
                }
            }
            for (Watched one : watched) {
                if (one.tvdb() != null) {
                    tvdbByName.putIfAbsent(lower(one.name()), one.tvdb());
                }
            }

            Set<String> begun = new HashSet<>();
            for (Watched one : watched) {
                Long tvdb = one.tvdb() != null ? one.tvdb() : tvdbByName.get(lower(one.name()));
                begun.add(identity(one.name(), tvdb));
                if (one.special()) {
                    counts.specials++;
                    continue;
                }
                rows.add(episode(one.name(), tvdb, one.id(), one.season(), one.episode(), one.day()));
                if (one.rewatched()) {
                    counts.rewatches++;
                }
            }
            for (Show show : shows.values()) {
                Long tvdb = show.tvdb() != null ? show.tvdb() : tvdbByName.get(lower(show.name()));
                if (begun.contains(identity(show.name(), tvdb))) {
                    continue;
                }
                if (show.begun()) {
                    problem("\"" + show.name() + "\": TV Time says an episode was watched and lists none, "
                            + "so nothing is imported for it.");
                } else if (show.archived() && !show.later()) {
                    // Put aside without an episode watched: not something
                    // somebody means to watch.
                    stopped++;
                } else {
                    counts.watchlistSeries++;
                    if (tvdb == null) {
                        byName++;
                    }
                    String ref = tvdb != null
                            ? "tvtime:series:tvdb" + tvdb
                            : ImportParser.contentRef("tvtime", "series", lower(show.name()));
                    rows.add(new ImportRow(ImportRow.WATCHLIST_REF_PREFIX + ref, show.name(), null, null,
                            TitleType.TV_SERIES, null, null, null, null, null, null, tvdb));
                }
            }
        }

        private void seen(Map<String, Integer> columns, List<List<String>> csv) {
            for (int i = 1; i < csv.size(); i++) {
                List<String> row = csv.get(i);
                String name = text(columns, row, "tv_show_name");
                Integer season = whole(text(columns, row, "episode_season_number"));
                Integer episode = whole(text(columns, row, "episode_number"));
                if (name == null || season == null || episode == null) {
                    problem("Line " + (i + 1) + ": a watched episode without "
                            + (name == null ? "the name of its series." : "its season and episode number."));
                    continue;
                }
                if (season == 0) {
                    counts.specials++;
                    continue;
                }
                rows.add(episode(name, null, number(text(columns, row, "episode_id")), season, episode,
                        earlier(day(text(columns, row, "created_at")), day(text(columns, row, "updated_at")))));
            }
        }

        /**
         * A watched episode. Its reference is TV Time's id of the episode, as
         * in {@link TvTimeParser}, so the same episode from either kind of
         * file is one viewing.
         */
        private ImportRow episode(String name, Long tvdb, Long id, int season, int episode, LocalDate day) {
            if (tvdb == null) {
                byName++;
            }
            String ref = id != null
                    ? "tvtime:episode:" + id
                    : ImportParser.contentRef("tvtime", "episode", tvdb != null ? "tvdb" + tvdb : lower(name),
                            String.valueOf(season), String.valueOf(episode));
            return new ImportRow(ref, name, null, null, TitleType.TV_SERIES, season, episode, null, day,
                    null, null, tvdb);
        }

        private void films(Map<String, Integer> columns, List<List<String>> csv) {
            Map<String, Film> byId = new LinkedHashMap<>();
            for (int i = 1; i < csv.size(); i++) {
                List<String> row = csv.get(i);
                String name = text(columns, row, "movie_name");
                String entity = text(columns, row, "entity_type");
                // Rows without a film's name are the account's totals; the
                // table holds records of other kinds too.
                if (name == null || (entity != null && !entity.equalsIgnoreCase("movie"))) {
                    continue;
                }
                String type = type(text(columns, row, "type"), text(columns, row, "key"));
                if (type == null) {
                    continue;
                }
                String uuid = text(columns, row, "uuid");
                Film film = byId.computeIfAbsent(uuid != null ? uuid.toLowerCase(Locale.ROOT) : "name:" + lower(name),
                        id -> new Film());
                if (film.name == null) {
                    film.name = name;
                    film.uuid = uuid;
                }
                if (film.year == null) {
                    film.year = year(text(columns, row, "release_date"));
                }
                if (type.equals("watch")) {
                    film.watched = true;
                    film.rewatched |= positive(text(columns, row, "rewatch_count"));
                    LocalDate told = day(either(columns, row, "watch_date", "watched_at"));
                    film.day = earlier(film.day, told != null ? told
                            : earlier(day(text(columns, row, "created_at")), day(text(columns, row, "updated_at"))));
                }
            }
            for (Film film : byId.values()) {
                films++;
                String ref = film.uuid != null
                        ? "tvtime:movie:" + film.uuid
                        : ImportParser.contentRef("tvtime", "movie", lower(film.name),
                                film.year == null ? null : film.year.toString());
                if (!film.watched) {
                    counts.watchlistMovies++;
                    rows.add(new ImportRow(ImportRow.WATCHLIST_REF_PREFIX + ref, film.name, film.year, null,
                            TitleType.MOVIE, null, null, null, null, null, null, null));
                    continue;
                }
                if (film.rewatched) {
                    counts.rewatches++;
                }
                rows.add(new ImportRow(ref, film.name, film.year, null, TitleType.MOVIE,
                        null, null, null, film.day, null, null, null));
            }
        }

        ImportParser.Parsed finish() {
            // One row per reference, as in TvTimeParser.
            Set<String> seen = new HashSet<>();
            List<ImportRow> unique = new ArrayList<>(rows.size());
            for (ImportRow row : rows) {
                if (seen.add(row.sourceRef())) {
                    unique.add(row);
                } else {
                    counts.duplicates++;
                }
            }
            if (unlisted > 0) {
                problems.add("And " + unlisted + " more row(s) like these.");
            }
            if (unique.isEmpty() && problems.isEmpty()) {
                problems.add("TV Time's files hold no watched episode, no film and no series.");
            }

            List<String> own = new ArrayList<>();
            if (films > 0) {
                own.add("TV Time's export names films without an id, so they are matched by name and year.");
            }
            if (byName > 0) {
                own.add(byName + " episode(s) or series carry no TheTVDB id and are matched by name.");
            }
            if (stopped > 0) {
                own.add(stopped + " series you had put aside in TV Time without watching an episode are left out.");
            }
            if (unreadableDates > 0) {
                own.add(unreadableDates + " date(s) are written in a way this import does not know (\""
                        + unreadableDate + "\"), so those viewings come without a date.");
            }
            // Before the closing line about what TV Time has and this app
            // does not.
            List<String> notes = new ArrayList<>(counts.notes());
            notes.addAll(notes.size() - 1, own);
            return new ImportParser.Parsed(ImportSource.TV_TIME, unique, problems, notes);
        }

        private void problem(String text) {
            if (problems.size() < MAX_PROBLEMS) {
                problems.add(text);
            } else {
                unlisted++;
            }
        }

        /** The day of a time, in UTC; counted where it is there and cannot be read. */
        private LocalDate day(String text) {
            if (text == null || text.equals("0")) {
                return null;
            }
            LocalDate day = dayOf(text);
            if (day == null) {
                unreadableDates++;
                if (unreadableDate == null) {
                    unreadableDate = text.length() > 40 ? text.substring(0, 40) : text;
                }
            }
            return day;
        }
    }

    // What the cells are made of.

    private static final Pattern NUMBER = Pattern.compile("[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?");

    /** 2026-07-11 10:33:28, with or without a fraction, a "T", an offset and a zone's name after it. */
    private static final Pattern STAMP = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2})(?:[ T](\\d{2}:\\d{2}:\\d{2})(?:\\.\\d+)?(?: ?(Z|[+-]\\d{2}:?\\d{2}))?)?.*");

    private static final LocalDate EARLIEST = LocalDate.of(1990, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(2100, 1, 1);

    private static final BigDecimal MILLIS_FROM = new BigDecimal("1e11");
    private static final BigDecimal MICROS_FROM = new BigDecimal("1e14");
    private static final BigDecimal NANOS_FROM = new BigDecimal("1e17");

    /**
     * The UTC day of a time as the export writes one: text, or a count of
     * seconds, milliseconds, microseconds or nanoseconds since 1970, plain or
     * as {@code 1.783766085628696e+15}. Null for what is neither, and for a
     * day no viewing can have.
     */
    static LocalDate dayOf(String text) {
        String value = text.trim();
        try {
            LocalDate day;
            if (NUMBER.matcher(value).matches()) {
                BigDecimal count = new BigDecimal(value);
                // Each unit is a thousand times the one before, and no real
                // time is near the border between two.
                int digits = count.compareTo(MILLIS_FROM) < 0 ? 0
                        : count.compareTo(MICROS_FROM) < 0 ? 3
                        : count.compareTo(NANOS_FROM) < 0 ? 6 : 9;
                day = Instant.ofEpochSecond(count.movePointLeft(digits).longValue())
                        .atZone(ZoneOffset.UTC).toLocalDate();
            } else {
                Matcher stamp = STAMP.matcher(value);
                if (!stamp.matches()) {
                    return null;
                }
                day = LocalDate.parse(stamp.group(1));
                String offset = stamp.group(3);
                if (stamp.group(2) != null && offset != null && !offset.equals("Z")) {
                    String colon = offset.contains(":") ? offset : offset.substring(0, 3) + ":" + offset.substring(3);
                    day = OffsetDateTime.of(LocalDateTime.of(day, LocalTime.parse(stamp.group(2))),
                                    ZoneOffset.of(colon))
                            .atZoneSameInstant(ZoneOffset.UTC).toLocalDate();
                }
            }
            return day.isBefore(EARLIEST) || day.isAfter(LATEST) ? null : day;
        } catch (DateTimeException | ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate earlier(LocalDate one, LocalDate other) {
        if (one == null || other == null) {
            return one != null ? one : other;
        }
        return other.isBefore(one) ? other : one;
    }

    /** A whole number however it is written: 7428568, 7428568.0 or 7.428568e+06. */
    static Long number(String text) {
        if (text == null || !NUMBER.matcher(text).matches()) {
            return null;
        }
        try {
            return new BigDecimal(text).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    /** A season or an episode number. */
    private static Integer whole(String text) {
        Long number = number(text);
        return number == null || number < 0 || number > 100_000 ? null : number.intValue();
    }

    private static boolean positive(String text) {
        Long number = number(text);
        return number != null && number > 0;
    }

    private static boolean truth(String text) {
        return text != null && Set.of("true", "1", "t", "yes", "y").contains(text.toLowerCase(Locale.ROOT));
    }

    /** The year of "1999-03-31", or of anything else that starts with one. */
    private static Integer year(String text) {
        if (text == null || text.length() < 4) {
            return null;
        }
        Long year = number(text.substring(0, 4));
        return year == null || year < 1870 || year > 2100 ? null : year.intValue();
    }

    /** What was done with a film: the type column, or the start of the key where there is none. */
    private static String type(String type, String key) {
        if (type != null) {
            String lower = type.toLowerCase(Locale.ROOT);
            return Set.of("watch", "towatch", "follow").contains(lower) ? lower : null;
        }
        if (key == null) {
            return null;
        }
        return key.startsWith("towatch-") ? "towatch"
                : key.startsWith("watch-") ? "watch"
                : key.startsWith("follow-") ? "follow" : null;
    }

    private static String identity(String name, Long tvdb) {
        return tvdb != null ? "tvdb:" + tvdb : "name:" + lower(name);
    }

    private static String lower(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * A cell, or null where it is empty. {@code <nil>} is empty too: it is
     * how the program that wrote these tables prints a value that is not
     * there, as its {@code map[...]} cells show.
     */
    private static String text(Map<String, Integer> columns, List<String> row, String name) {
        String value = ImportParser.blankToNull(ImportParser.value(columns, row, name));
        return value == null || value.equals("<nil>") ? null : value;
    }

    /** A cell that goes by two names. */
    private static String either(Map<String, Integer> columns, List<String> row, String name, String other) {
        String value = text(columns, row, name);
        return value != null ? value : text(columns, row, other);
    }
}

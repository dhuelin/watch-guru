package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.common.Words;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reads TV Time's own data export: the ZIP of CSV files an account could
 * download until the service closed in July 2026 (#421).
 *
 * <ul>
 *   <li>{@code tracking-prod-records-v2.csv}: one table written out whole. A
 *       row whose {@code key} starts "user-series-" is a series on the
 *       account, one that starts "watch-episode-" a watched episode, one
 *       that starts "rewatch-episode-" the same episode watched again;</li>
 *   <li>{@code tracking-prod-records.csv}: films, one row for each thing
 *       done with one ({@code type} "follow", "towatch", "watch",
 *       "rewatch"), joined by the film's {@code uuid};</li>
 *   <li>a file whose name starts {@code seen_episode} (the one real export
 *       somebody described has {@code seen_episode_source.csv}): watched
 *       episodes once more, by the name of the series only. Whether the
 *       first file always lists every one of them is not known, so every
 *       such list is read too, and an episode in more than one place is
 *       taken once.</li>
 * </ul>
 *
 * <p>What a row means is what it means in {@link TvTimeParser}: a watched
 * episode or film is a viewing, a series or film with nothing watched goes to
 * the Watchlist, specials are left out, a rewatch counts once. An episode
 * carries the same reference here as there (TheTVDB's id of the episode), so
 * somebody who imports both kinds of file gets each viewing once.
 *
 * <p>TV Time never documented this export. What is read here follows what
 * people who built importers for it, or took their own export apart, have
 * written down (the sources are in docs/IMPORT.md), and it is read with some
 * give: columns that go by two names, numbers written as
 * {@code 7.428568e+06}, times as text or as a count since 1970. What still
 * cannot be read is said in the preview rather than guessed at, and so is
 * every row of a kind nobody described: no real export was at hand when this
 * was written, and the first one should describe itself.
 */
final class TvTimeExport {

    static final String SERIES_FILE = "tracking-prod-records-v2.csv";
    static final String FILMS_FILE = "tracking-prod-records.csv";

    /** How the list of seen episodes is called starts like this: it went by more than one name. */
    private static final String SEEN_FILES = "seen_episode";

    /**
     * Rows that could not be read are listed one by one up to here. A file in
     * a shape nobody expected has thousands of them, all alike.
     */
    static final int MAX_PROBLEMS = 20;

    /** Kinds of row nobody described are named up to here. */
    static final int MAX_KINDS = 10;

    private enum Kind { SERIES, FILMS, SEEN }

    private TvTimeExport() {
    }

    /** Whether a file of an archive is one this reads, by its name. */
    static boolean wants(String path) {
        return named(ExportZip.baseName(path)) != null;
    }

    static boolean holds(Map<String, String> archive) {
        return archive.keySet().stream().anyMatch(TvTimeExport::wants);
    }

    /**
     * Whether all that makes an archive look like this export is a file
     * called like a list of seen episodes that is none by its columns:
     * nothing to put before another export in the same archive.
     */
    static boolean holdsByNameOnly(Map<String, String> archive) {
        return archive.entrySet().stream()
                .filter(file -> wants(file.getKey()))
                .allMatch(file -> named(ExportZip.baseName(file.getKey())) == Kind.SEEN
                        && !isListOfSeen(file.getValue()));
    }

    private static boolean isListOfSeen(String text) {
        List<List<String>> start = CsvReader.parse(text.lines().limit(1).collect(Collectors.joining()),
                new ImportLimits());
        return !start.isEmpty() && fits(names(start.getFirst()), Kind.SEEN);
    }

    /**
     * The export as it was downloaded: every file of it that is read, by path.
     *
     * @param limits what the import may hold, over all of its files
     */
    static ImportParser.Parsed parse(Map<String, String> archive, ImportLimits limits) {
        Reading reading = new Reading(limits);
        reading.file(archive, nearest(archive, SERIES_FILE::equals), Kind.SERIES);
        reading.file(archive, nearest(archive, FILMS_FILE::equals), Kind.FILMS);
        // Every list of seen episodes there is, the nearest first: what a
        // second one repeats, the join takes once.
        archive.keySet().stream()
                .filter(path -> named(ExportZip.baseName(path)) == Kind.SEEN)
                .sorted(NEAREST)
                .forEach(path -> reading.file(archive, path, Kind.SEEN));
        return reading.finish();
    }

    /**
     * One CSV of the export, picked on its own; null for any other CSV.
     *
     * @param fileName what the file was called, where the app knows it
     * @param limits   what its import may hold; its rows are counted already
     */
    static ImportParser.Parsed parseOne(List<List<String>> csv, String fileName, ImportLimits limits) {
        Kind kind = kind(csv, fileName);
        if (kind == null) {
            return null;
        }
        Reading reading = new Reading(limits);
        reading.rows(csv, kind);
        return reading.finish();
    }

    /** Nearest the top first, then by name: an export unpacked and zipped again sits in a folder. */
    private static final Comparator<String> NEAREST =
            Comparator.comparingInt(TvTimeExport::depth).thenComparing(Comparator.naturalOrder());

    /** The path of the file of that name nearest the top, or null. */
    private static String nearest(Map<String, String> archive, Predicate<String> name) {
        return archive.keySet().stream()
                .filter(path -> name.test(ExportZip.baseName(path)))
                .min(NEAREST).orElse(null);
    }

    private static int depth(String path) {
        return (int) path.chars().filter(c -> c == '/').count();
    }

    /** Which of the three files a name is, or null. */
    private static Kind named(String name) {
        return name.equals(SERIES_FILE) ? Kind.SERIES
                : name.equals(FILMS_FILE) ? Kind.FILMS
                : name.startsWith(SEEN_FILES) && name.endsWith(".csv") ? Kind.SEEN
                : null;
    }

    /** Whether a header has the column that file cannot be read without. */
    private static boolean fits(Set<String> header, Kind kind) {
        return header.contains(switch (kind) {
            case SERIES -> "series_name";
            case FILMS -> "movie_name";
            case SEEN -> "tv_show_name";
        });
    }

    /**
     * Which of the three files a CSV picked on its own is, or null.
     *
     * <p>By its name where that is one of the export's. Otherwise by its
     * columns, and with care: a table written out whole comes with every
     * column the service ever gave it, so the series file may well have a
     * {@code movie_name} and the films file a {@code series_name}. Where a
     * file has both, its rows say which it is.
     */
    private static Kind kind(List<List<String>> csv, String fileName) {
        Set<String> header = names(csv.getFirst());
        Kind named = fileName == null ? null
                : named(ExportZip.baseName(fileName.replace('\\', '/').toLowerCase(Locale.ROOT)));
        if (named != null && fits(header, named)) {
            return named;
        }
        if (header.containsAll(Set.of("tv_show_name", "episode_season_number", "episode_number"))) {
            return Kind.SEEN;
        }
        boolean series = header.contains("series_name")
                && (header.contains("key") || header.contains("s_id") || header.contains("series_id"));
        boolean films = header.contains("movie_name")
                && (header.contains("key") || header.contains("uuid") || header.contains("type"));
        if (series && films) {
            Map<String, Integer> columns = ImportParser.index(csv.getFirst());
            return filled(columns, csv, "movie_name") > filled(columns, csv, "series_name") ? Kind.FILMS : Kind.SERIES;
        }
        return series ? Kind.SERIES : films ? Kind.FILMS : null;
    }

    private static Set<String> names(List<String> header) {
        Set<String> names = new HashSet<>();
        for (String name : header) {
            names.add(name.trim().toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private static int filled(Map<String, Integer> columns, List<List<String>> csv, String column) {
        int filled = 0;
        for (int i = 1; i < csv.size(); i++) {
            if (text(columns, csv.get(i), column) != null) {
                filled++;
            }
        }
        return filled;
    }

    /** A series on the account. */
    private record Show(String name, Long tvdb, boolean followed, boolean later, boolean archived, boolean begun) {
    }

    /** When a row says it happened: the UTC day, or what it wrote where that cannot be read. */
    private record When(LocalDate day, String unread) {
    }

    /**
     * A watched episode as its row has it: the name of its series, or the id,
     * may be on another row.
     *
     * @param list which list of seen episodes it is from, counted from 1; 0
     *             for the series file
     */
    private record Watched(String name, Long tvdb, Long id, int season, int episode,
                           boolean special, boolean rewatched, When when, int list) {
    }

    /** A film, put together from its rows. */
    private static final class Film {
        String uuid;
        String name;
        Integer year;
        boolean watched;
        boolean rewatched;
        LocalDate day;
        String unread;
    }

    /** What the files gave, and what they hold that does not come across. */
    private static final class Reading {
        private final Map<String, Show> shows = new LinkedHashMap<>();
        /** Episodes of the series file, and those of the list of seen episodes. */
        private final List<Watched> watched = new ArrayList<>();
        private final List<Watched> seen = new ArrayList<>();
        private final List<ImportRow> filmRows = new ArrayList<>();
        private final List<String> problems = new ArrayList<>();
        private final TvTimeParser.Counts counts = new TvTimeParser.Counts();
        /** One string for each name: a long history names the same series thousands of times. */
        private final Map<String, String> names = new HashMap<>();
        /** Rows of a kind nobody described, counted by what they call themselves. */
        private final Map<String, Integer> otherKinds = new TreeMap<>();
        /** The time a viewing wrote and this could not read, by the viewing's reference. */
        private final Map<String, String> unread = new HashMap<>();
        private int unlisted;
        private int films;
        private int stopped;
        private int removed;
        private int lists;
        private int onlyListed;
        private int idElsewhere;
        /** What the import may hold. */
        private final ImportLimits limits;

        Reading(ImportLimits limits) {
            this.limits = limits;
        }

        void file(Map<String, String> archive, String path, Kind expected) {
            if (path == null) {
                return;
            }
            String name = ExportZip.baseName(path);
            List<List<String>> csv = CsvReader.parse(archive.get(path), limits);
            if (csv.isEmpty() || !fits(TvTimeExport.names(csv.getFirst()), expected)) {
                // With what it has instead: whoever reports it has said how
                // to read it.
                problems.add(csv.isEmpty()
                        ? Words.say("import.tv_time.file_empty", name)
                        : Words.say("import.tv_time.file_other_shape", name,
                                cut(String.join(", ", csv.getFirst()), 300)));
                return;
            }
            rows(csv, expected);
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
            boolean keyed = columns.containsKey("key");
            for (int i = 1; i < csv.size(); i++) {
                List<String> row = csv.get(i);
                String key = text(columns, row, "key");
                String name = shared(text(columns, row, "series_name"));
                Integer season = whole(either(columns, row, "season_number", "s_no"));
                Integer episode = whole(either(columns, row, "episode_number", "ep_no"));
                Long tvdb = id(either(columns, row, "s_id", "series_id"));

                // The key says what a row is. A file without that column is
                // read by what its rows carry.
                boolean again = keyed && key != null && key.startsWith("rewatch-episode-");
                boolean isEpisode = keyed
                        ? key != null && (again || key.startsWith("watch-episode-"))
                        : season != null && episode != null;
                boolean isShow = keyed
                        ? key != null && key.startsWith("user-series-")
                        : !isEpisode && name != null;

                if (isEpisode) {
                    if (season == null || episode == null) {
                        problem(Words.say("import.tv_time.line.no_numbers", String.valueOf(i + 1)));
                    } else if (name == null && tvdb == null) {
                        problem(Words.say("import.tv_time.line.no_series", String.valueOf(i + 1)));
                    } else {
                        watched.add(new Watched(name, tvdb,
                                id(either(columns, row, "ep_id", "episode_id")),
                                season, episode,
                                season == 0 || truth(text(columns, row, "is_special")),
                                again || positive(text(columns, row, "rewatch_count")),
                                when(text(columns, row, "created_at"), text(columns, row, "updated_at")), 0));
                    }
                } else if (isShow) {
                    if (name == null && tvdb == null) {
                        problem(Words.say("import.tv_time.line.series_unnamed", String.valueOf(i + 1)));
                    } else {
                        String recent = text(columns, row, "most_recent_ep_watched");
                        shows.putIfAbsent(identity(name, tvdb), new Show(name, tvdb,
                                // Only a plain no takes a series off the
                                // list: the row is there, after all.
                                !untrue(text(columns, row, "is_followed")),
                                truth(text(columns, row, "is_for_later")),
                                truth(text(columns, row, "is_archived")),
                                recent != null && recent.contains("ep_")));
                    }
                } else if (keyed && (name != null || text(columns, row, "movie_name") != null)) {
                    // About a series or a film, and of a kind nobody has
                    // described.
                    other(key == null ? Words.say("import.tv_time.kind.no_key") : keyStart(key));
                }
                // Anything else is the account's totals.
            }
        }

        private void seen(Map<String, Integer> columns, List<List<String>> csv) {
            lists++;
            for (int i = 1; i < csv.size(); i++) {
                List<String> row = csv.get(i);
                String name = shared(text(columns, row, "tv_show_name"));
                Integer season = whole(text(columns, row, "episode_season_number"));
                Integer episode = whole(text(columns, row, "episode_number"));
                if (name == null || season == null || episode == null) {
                    problem(Words.say(name == null
                            ? "import.tv_time.line.no_series_name" : "import.tv_time.line.no_numbers",
                            String.valueOf(i + 1)));
                    continue;
                }
                seen.add(new Watched(name, null, id(text(columns, row, "episode_id")), season, episode,
                        season == 0, false,
                        when(text(columns, row, "created_at"), text(columns, row, "updated_at")), lists));
            }
        }

        private void films(Map<String, Integer> columns, List<List<String>> csv) {
            Map<String, Film> byId = new LinkedHashMap<>();
            for (int i = 1; i < csv.size(); i++) {
                List<String> row = csv.get(i);
                String name = text(columns, row, "movie_name");
                if (name == null) {
                    // The account's totals.
                    continue;
                }
                String entity = text(columns, row, "entity_type");
                if (entity != null && !entity.equalsIgnoreCase("movie")) {
                    other("entity_type " + cut(lower(entity), 20));
                    continue;
                }
                String told = text(columns, row, "type");
                String key = text(columns, row, "key");
                String type = type(told, key);
                if (type == null) {
                    other(told != null ? "type " + cut(lower(told), 20)
                            : key != null ? keyStart(key) : Words.say("import.tv_time.kind.no_type"));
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
                if (type.equals("watch") || type.equals("rewatch")) {
                    film.watched = true;
                    film.rewatched |= type.equals("rewatch") || positive(text(columns, row, "rewatch_count"));
                    // Where a row says when the film was watched, that; else
                    // when the row was made.
                    When said = when(either(columns, row, "watch_date", "watched_at"), null);
                    When made = when(text(columns, row, "created_at"), text(columns, row, "updated_at"));
                    LocalDate day = said.day() != null ? said.day() : made.day();
                    film.day = earlier(film.day, day);
                    if (day == null && film.unread == null) {
                        film.unread = said.unread() != null ? said.unread() : made.unread();
                    }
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
                    filmRows.add(new ImportRow(ImportRow.WATCHLIST_REF_PREFIX + ref, film.name, film.year, null,
                            TitleType.MOVIE, null, null, null, null, null, null, null));
                    continue;
                }
                if (film.rewatched) {
                    counts.rewatches++;
                }
                if (film.day == null && film.unread != null) {
                    unread.putIfAbsent(ref, film.unread);
                }
                filmRows.add(new ImportRow(ref, film.name, film.year, null, TitleType.MOVIE,
                        null, null, null, film.day, null, null, null));
            }
        }

        /**
         * The episodes of both files and the series as rows, joined: a row
         * may leave the id of its series, or its name, to another row, and an
         * episode both files list is one episode.
         */
        private List<ImportRow> episodesAndSeries() {
            Map<String, Long> tvdbByName = new HashMap<>();
            Map<Long, String> nameByTvdb = new HashMap<>();
            for (Show show : shows.values()) {
                know(show.name(), show.tvdb(), tvdbByName, nameByTvdb);
            }
            for (Watched one : watched) {
                know(one.name(), one.tvdb(), tvdbByName, nameByTvdb);
            }
            // Two series can share a name, and a list has nothing else.
            Map<String, Set<Long>> sharedNames = sharedNames();

            List<ImportRow> rows = new ArrayList<>();
            // Of the series file: where an episode's row is, by its reference
            // and by its place in its series; which were watched again; which
            // are specials.
            Map<String, Integer> byRef = new HashMap<>();
            Map<String, Integer> byPlace = new HashMap<>();
            Set<Integer> again = new HashSet<>();
            Set<String> specials = new HashSet<>();
            Set<Long> specialIds = new HashSet<>();
            Set<String> begun = new HashSet<>();

            for (Watched one : watched) {
                Long tvdb = one.tvdb() != null ? one.tvdb() : tvdbByName.get(lower(one.name()));
                String name = one.name() != null ? one.name() : nameOf(tvdb, nameByTvdb);
                String show = identity(name, tvdb);
                String place = show + "|" + one.season() + "|" + one.episode();
                begun.add(show);
                if (one.special()) {
                    if (specials.add(place)) {
                        counts.specials++;
                    }
                    if (one.id() != null) {
                        specialIds.add(one.id());
                    }
                    continue;
                }
                ImportRow row = episode(name, tvdb, one);
                String ref = row.sourceRef();
                Integer first = byRef.get(ref);
                boolean sameRow = first != null;
                if (first == null) {
                    // Under another reference, as where only one of its rows
                    // carries the episode's id: still that episode.
                    first = byPlace.get(place);
                }
                if (first == null) {
                    first = rows.size();
                    rows.add(row);
                } else if (one.rewatched() || again.contains(first)) {
                    // Watched again: one viewing, on the earlier day,
                    // whichever of its rows comes first.
                    rows.set(first, merged(rows.get(first), row));
                } else {
                    // Listed twice.
                    if (!sameRow) {
                        rows.set(first, merged(rows.get(first), row));
                    }
                    counts.duplicates++;
                }
                byRef.putIfAbsent(ref, first);
                byPlace.putIfAbsent(place, first);
                if (one.rewatched()) {
                    again.add(first);
                }
            }
            counts.rewatches += again.size();

            // The other lists of the same episodes. What the series file has
            // is passed over; what only a list has comes in, with the id of
            // its series where the series file knows the name. Where it knows
            // two series of that name, the row keeps the name alone: which of
            // them was meant is not for this to guess.
            Map<String, Watched> listed = new HashMap<>();
            for (Watched one : seen) {
                Set<Long> namesakes = sharedNames.getOrDefault(lower(one.name()), Set.of());
                Long tvdb = namesakes.isEmpty() ? tvdbByName.get(lower(one.name())) : null;
                String show = identity(one.name(), tvdb);
                String numbers = "|" + one.season() + "|" + one.episode();
                String place = show + numbers;
                begun.add(show);
                // Where the series file would have it.
                Set<String> places = new HashSet<>(Set.of(place));
                namesakes.forEach(id -> places.add(identity(null, id) + numbers));
                // A list has no column for it: what the series file calls a
                // special is one here too.
                boolean known = places.stream().anyMatch(specials::contains) || (one.id() != null && specialIds.contains(one.id()));
                if (known || one.special()) {
                    if (!known && specials.add(place)) {
                        counts.specials++;
                    }
                    continue;
                }
                ImportRow row = episode(one.name(), tvdb, one);
                if (places.stream().anyMatch(byPlace::containsKey)) {
                    continue;
                }
                if (byRef.containsKey(row.sourceRef())) {
                    // The id of another episode of the series file. Said, as
                    // it means the two files do not number or name alike.
                    idElsewhere++;
                    continue;
                }
                Watched had = listed.putIfAbsent(place, one);
                if (had == null) {
                    onlyListed++;
                    rows.add(row);
                } else if (had.list() == one.list() && Objects.equals(had.id(), one.id())) {
                    // Twice in one list: finish() counts it. In two lists, or
                    // under two ids, it is one episode.
                    rows.add(row);
                }
            }

            for (Show show : shows.values()) {
                Long tvdb = show.tvdb() != null ? show.tvdb() : tvdbByName.get(lower(show.name()));
                String name = show.name() != null ? show.name() : nameOf(tvdb, nameByTvdb);
                if (begun.contains(identity(name, tvdb))) {
                    continue;
                }
                if (show.begun()) {
                    problem(Words.say("import.tv_time.begun_without_episodes", cut(name, 80)));
                } else if (show.archived() && !show.later()) {
                    // Put aside without an episode watched: not something
                    // somebody means to watch.
                    stopped++;
                } else if (!show.followed() && !show.later()) {
                    // Taken off the list in TV Time: not that either.
                    removed++;
                } else {
                    counts.watchlistSeries++;
                    String ref = tvdb != null
                            ? "tvtime:series:tvdb" + tvdb
                            : ImportParser.contentRef("tvtime", "series", lower(name));
                    rows.add(new ImportRow(ImportRow.WATCHLIST_REF_PREFIX + ref, name, null, null,
                            TitleType.TV_SERIES, null, null, null, null, null, null, tvdb));
                }
            }
            return rows;
        }

        /** The names more than one series of the series file has, with the ids of those series. */
        private Map<String, Set<Long>> sharedNames() {
            Map<String, Set<Long>> ids = new HashMap<>();
            Stream.concat(shows.values().stream().map(show -> new Named(show.name(), show.tvdb())),
                            watched.stream().map(one -> new Named(one.name(), one.tvdb())))
                    .filter(one -> one.name() != null && one.tvdb() != null)
                    .forEach(one -> ids.computeIfAbsent(lower(one.name()), name -> new HashSet<>()).add(one.tvdb()));
            ids.values().removeIf(same -> same.size() < 2);
            return ids;
        }

        private record Named(String name, Long tvdb) {
        }

        private static void know(String name, Long tvdb, Map<String, Long> tvdbByName, Map<Long, String> nameByTvdb) {
            if (name != null && tvdb != null) {
                tvdbByName.putIfAbsent(lower(name), tvdb);
                nameByTvdb.putIfAbsent(tvdb, name);
            }
        }

        /**
         * The name of a series a row gives the id of and no name. Where no
         * row names it: the id is what a series is matched by, and this is
         * what an unmatched row is called.
         */
        private static String nameOf(Long tvdb, Map<Long, String> nameByTvdb) {
            return nameByTvdb.getOrDefault(tvdb, "TheTVDB series " + tvdb);
        }

        /**
         * Two rows of one episode as one: on the earlier day, under the
         * reference that carries the episode's id where only one does.
         */
        private ImportRow merged(ImportRow had, ImportRow row) {
            ImportRow kept = had.sourceRef().startsWith(EPISODE_REF) || !row.sourceRef().startsWith(EPISODE_REF)
                    ? had : row;
            ImportRow other = kept == had ? row : had;
            String wrote = unread.get(other.sourceRef());
            if (wrote != null) {
                unread.putIfAbsent(kept.sourceRef(), wrote);
            }
            return new ImportRow(kept.sourceRef(), kept.titleText(), null, null, TitleType.TV_SERIES,
                    kept.seasonNumber(), kept.episodeNumber(), null, earlier(had.watchedAt(), row.watchedAt()),
                    null, null, kept.tvdbId());
        }

        /**
         * A watched episode. Its reference is TV Time's id of the episode, as
         * in {@link TvTimeParser}, so the same episode from either kind of
         * file is one viewing.
         */
        private ImportRow episode(String name, Long tvdb, Watched one) {
            String ref = one.id() != null
                    ? EPISODE_REF + one.id()
                    : ImportParser.contentRef("tvtime", "episode", tvdb != null ? "tvdb" + tvdb : lower(name),
                            String.valueOf(one.season()), String.valueOf(one.episode()));
            if (one.when().unread() != null) {
                unread.putIfAbsent(ref, one.when().unread());
            }
            return new ImportRow(ref, name, null, null, TitleType.TV_SERIES, one.season(), one.episode(), null,
                    one.when().day(), null, null, tvdb);
        }

        ImportParser.Parsed finish() {
            List<ImportRow> rows = episodesAndSeries();
            rows.addAll(filmRows);
            // One row per reference, as in TvTimeParser.
            Set<String> refs = new HashSet<>();
            List<ImportRow> unique = new ArrayList<>(rows.size());
            // Counted here: what is joined above is no more than the rows
            // that were read, and those are counted as they are read.
            for (ImportRow row : rows) {
                if (refs.add(row.sourceRef())) {
                    limits.keep(unique, row);
                } else {
                    counts.duplicates++;
                }
            }
            if (unique.isEmpty() && problems.isEmpty()) {
                problems.add(removed + stopped > 0
                        ? Words.say("import.tv_time.nothing_kept")
                        : Words.say("import.tv_time.nothing"));
            }

            // Counted over what is imported, not over the rows of the files.
            counts.together(unique);
            int byName = 0;
            int undated = 0;
            String unreadable = null;
            for (ImportRow row : unique) {
                if (row.titleType() == TitleType.TV_SERIES && row.tvdbId() == null) {
                    byName++;
                }
                String wrote = row.watchedAt() == null ? unread.get(row.sourceRef()) : null;
                if (wrote != null) {
                    undated++;
                    if (unreadable == null) {
                        unreadable = cut(wrote, 40);
                    }
                }
            }

            List<String> own = new ArrayList<>();
            if (films > 0) {
                own.add(Words.say("import.tv_time.films_by_name"));
            }
            if (byName > 0) {
                own.add(Words.say("import.tv_time.by_name", byName));
            }
            if (removed > 0) {
                own.add(Words.say("import.tv_time.removed", removed));
            }
            if (stopped > 0) {
                own.add(Words.say("import.tv_time.put_aside", stopped));
            }
            // What the join of the lists of episodes did, so that a real file
            // says whether the older list holds more than the series file,
            // and whether the two number and name alike.
            if (shows.isEmpty() && watched.isEmpty() && !seen.isEmpty()) {
                own.add(Words.say("import.tv_time.older_list_alone", SERIES_FILE));
            } else if (onlyListed > 0) {
                own.add(Words.say("import.tv_time.only_in_older_list", onlyListed));
            }
            if (idElsewhere > 0) {
                own.add(Words.say("import.tv_time.id_elsewhere", idElsewhere, SERIES_FILE));
            }
            if (!otherKinds.isEmpty()) {
                own.add(Words.say("import.tv_time.other_kinds",
                        otherKinds.values().stream().mapToInt(Integer::intValue).sum(),
                        String.join(", ", otherKinds.keySet())));
            }
            if (undated > 0) {
                own.add(Words.say("import.tv_time.undated", undated, unreadable));
            }
            // Before the closing line about what TV Time has and this app
            // does not.
            List<String> notes = new ArrayList<>(counts.notes());
            notes.addAll(notes.size() - 1, own);
            return new ImportParser.Parsed(ImportSource.TV_TIME, unique, problems, notes, unlisted);
        }

        private void problem(String text) {
            if (problems.size() < MAX_PROBLEMS) {
                problems.add(text);
            } else {
                unlisted++;
            }
        }

        /** Counted under what the row calls itself, so that the first real file with one says what it is. */
        private void other(String kind) {
            otherKinds.merge(otherKinds.size() < MAX_KINDS || otherKinds.containsKey(kind) ? kind
                    : Words.say("import.tv_time.kind.other"), 1, Integer::sum);
        }

        private String shared(String name) {
            // Cut once, so that the rows of a series hold one text.
            return name == null ? null : names.computeIfAbsent(name, ImportRow::cut);
        }
    }

    // What the cells are made of.

    /** No id, count or time in an export is longer than this. A longer cell is not a number. */
    private static final int MAX_NUMBER_LENGTH = 40;

    /** The longest time that is read: date, time, fraction, offset and the name of a zone. */
    private static final int MAX_TIME_LENGTH = 64;

    private static final Pattern NUMBER = Pattern.compile("[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?");

    /** 2026-07-11 10:33:28, with or without a fraction, a "T", an offset and a zone's name after it. */
    private static final Pattern STAMP = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2})(?:[ T](\\d{2}:\\d{2}:\\d{2})(?:\\.\\d+)?(?: ?(Z|[+-]\\d{2}:?\\d{2}))?)?.*");

    /** The start of a key, which says what kind of row it is: "watch-episode-", "towatch-". */
    private static final Pattern KEY_START = Pattern.compile("[a-z]{1,24}(-[a-z]{1,24})?-");

    /** How the reference of an episode with an id of its own starts; {@link TvTimeParser} writes the same. */
    private static final String EPISODE_REF = "tvtime:episode:";

    private static final LocalDate EARLIEST = LocalDate.of(1990, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(2100, 1, 1);

    private static final BigDecimal MILLIS_FROM = new BigDecimal("1e11");
    private static final BigDecimal MICROS_FROM = new BigDecimal("1e14");
    private static final BigDecimal NANOS_FROM = new BigDecimal("1e17");

    /**
     * The UTC day of a row that carries two times: the earlier one, as the
     * later may be the day the row was last touched. Where neither can be
     * read, what the row wrote.
     */
    private static When when(String one, String other) {
        LocalDate day = earlier(readable(one), readable(other));
        if (day != null) {
            return new When(day, null);
        }
        return new When(null, present(one) ? one : present(other) ? other : null);
    }

    private static LocalDate readable(String text) {
        return present(text) ? dayOf(text) : null;
    }

    /** The tables write 0 where there is no time. */
    private static boolean present(String text) {
        return text != null && !text.equals("0");
    }

    /**
     * The UTC day of a time as the export writes one: text, or a count of
     * seconds, milliseconds, microseconds or nanoseconds since 1970, plain or
     * as {@code 1.783766085628696e+15}. Null for what is neither, and for a
     * day no viewing can have.
     */
    static LocalDate dayOf(String text) {
        String value = text.trim();
        if (value.length() > MAX_TIME_LENGTH) {
            return null;
        }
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
        if (text == null || text.length() > MAX_NUMBER_LENGTH || !NUMBER.matcher(text).matches()) {
            return null;
        }
        try {
            return new BigDecimal(text).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    /** An id: a whole number above nothing. The tables write 0 where there is none. */
    private static Long id(String text) {
        Long number = number(text);
        return number == null || number <= 0 ? null : number;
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

    /** Said not to be so. Anything else, an empty cell too, is not a no. */
    private static boolean untrue(String text) {
        return text != null && Set.of("false", "0", "f", "no", "n").contains(text.toLowerCase(Locale.ROOT));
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
            return Set.of("watch", "rewatch", "towatch", "follow").contains(lower) ? lower : null;
        }
        if (key == null) {
            return null;
        }
        return key.startsWith("towatch-") ? "towatch"
                : key.startsWith("rewatch-") ? "rewatch"
                : key.startsWith("watch-") ? "watch"
                : key.startsWith("follow-") ? "follow" : null;
    }

    /** "key watch-movie-…" from "watch-movie-3f2a-0": the kind of a row, without what it is about. */
    private static String keyStart(String key) {
        Matcher start = KEY_START.matcher(key);
        return start.lookingAt() ? "key " + start.group() + "…" : Words.say("import.tv_time.kind.other");
    }

    private static String cut(String text, int length) {
        return ImportParser.cut(text, length);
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

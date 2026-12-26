package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads the backup file of the iOS app TodoMovies,
 * {@code TodoMovies_<version>_DB.todomovieslist} (#396).
 *
 * <p>The file is a JSON dump of the app's Core Data store: an object with
 * {@code Movie}, {@code MovieList} and {@code MovieScore} arrays, each entry
 * an {@code Attrs} block, a {@code Rels} block and an {@code ObjectID} such as
 * {@code /Movie/p1}. Every movie carries its TMDB id, so nothing is matched by
 * name -- which matters, because the titles are in whatever language the app
 * ran in.
 *
 * <p>What a movie means:
 * <ul>
 *   <li>watched: a viewing. The file has no watch date, so the date the movie
 *       was added to TodoMovies stands in for it, the closest date it has;</li>
 *   <li>not watched: a Watchlist entry;</li>
 *   <li>on one of the user's TodoMovies lists: also an entry on the list of
 *       that name.</li>
 * </ul>
 */
final class TodoMoviesParser {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Core Data's NSDate counts seconds from 2001-01-01 UTC, not from 1970. */
    private static final long NSDATE_EPOCH = Instant.parse("2001-01-01T00:00:00Z").getEpochSecond();

    /** Twelve hours: a local midnight becomes the same day in UTC for offsets from UTC-11 to UTC+12. */
    private static final long RELEASE_SHIFT = 12 * 60 * 60;

    private TodoMoviesParser() {
    }

    /** Whether {@code text} is a TodoMovies backup: a JSON object with a Movie array. */
    static boolean is(String text) {
        if (text == null) {
            return false;
        }
        // No CSV this reads starts with a brace, and TV Time's JSON is an array.
        return text.stripLeading().startsWith("{") && text.contains("\"Movie\"");
    }

    static ImportParser.Parsed parse(String text) {
        JsonNode root;
        try {
            root = JSON.readTree(text);
        } catch (JacksonException e) {
            return new ImportParser.Parsed(ImportSource.UNKNOWN, List.of(),
                    List.of("That file looks like a TodoMovies backup but could not be read."));
        }
        if (!root.isObject() || !root.path("Movie").isArray()) {
            return new ImportParser.Parsed(ImportSource.UNKNOWN, List.of(), List.of(
                    "Unrecognised JSON. This reads TodoMovies backups (.todomovieslist) and the "
                            + "tvtime-movies and tvtime-series files from TV Time Out; see docs/IMPORT.md."));
        }

        Map<String, String> listNames = listNames(root.path("MovieList"));
        List<String> problems = new ArrayList<>();
        Counts counts = new Counts();
        // The same movie can be in the file twice, once watched and once not.
        // Merged rather than first-wins, so the order of the file cannot turn
        // a viewing into a Watchlist entry.
        Map<String, Movie> movies = new LinkedHashMap<>();
        int index = 0;
        for (JsonNode node : root.path("Movie")) {
            index++;
            try {
                Movie movie = movie(node, listNames);
                Movie earlier = movies.putIfAbsent(movie.ref(), movie);
                if (earlier != null) {
                    counts.duplicates++;
                    movies.put(movie.ref(), earlier.merge(movie));
                }
            } catch (RuntimeException e) {
                problems.add("Movie " + index + ": " + e.getMessage());
            }
        }

        List<ImportRow> rows = new ArrayList<>();
        for (Movie movie : movies.values()) {
            if (movie.watched()) {
                counts.watched++;
                if (movie.added() != null) {
                    counts.watchDays.add(movie.added());
                }
                rows.add(new ImportRow(movie.ref(), movie.title(), movie.year(), movie.imdb(), TitleType.MOVIE,
                        null, null, null, movie.added(), movie.rating(), movie.tmdb()));
            } else {
                counts.watchlist++;
                rows.add(movie.bare().asWatchlist());
            }
            for (String list : movie.lists()) {
                counts.lists.add(list);
                rows.add(movie.bare().asListEntry(list));
            }
        }
        return new ImportParser.Parsed(ImportSource.TODO_MOVIES, rows, problems, counts.notes());
    }

    /** One movie of the file, before it becomes rows. */
    private record Movie(String ref, String title, Integer year, String imdb, Long tmdb, boolean watched,
                         LocalDate added, BigDecimal rating, Set<String> lists) {

        /**
         * Two copies of the same movie: watched wins, and so do the watched
         * copy's date and score. Between two alike, the earlier date and the
         * first score are kept.
         */
        Movie merge(Movie other) {
            if (watched != other.watched) {
                Movie seen = watched ? this : other;
                Movie unseen = watched ? other : this;
                return seen.withLists(unseen.lists);
            }
            LocalDate date = added == null ? other.added
                    : other.added == null || !other.added.isBefore(added) ? added : other.added;
            return new Movie(ref, title, year != null ? year : other.year, imdb != null ? imdb : other.imdb,
                    tmdb, watched, date, rating != null ? rating : other.rating, lists).withLists(other.lists);
        }

        private Movie withLists(Set<String> more) {
            Set<String> both = new LinkedHashSet<>(lists);
            both.addAll(more);
            return new Movie(ref, title, year, imdb, tmdb, watched, added, rating, both);
        }

        /** The title alone: no date, no rating. */
        ImportRow bare() {
            return new ImportRow(ref, title, year, imdb, TitleType.MOVIE, null, null, null, null, null, tmdb);
        }
    }

    private static Movie movie(JsonNode movie, Map<String, String> listNames) {
        JsonNode attrs = movie.path("Attrs");
        String title = text(attrs.path("title"));
        if (title == null) {
            throw new IllegalArgumentException("missing \"title\"");
        }
        Long tmdb = attrs.path("tmdbID").isIntegralNumber() && attrs.path("tmdbID").longValue() > 0
                ? attrs.path("tmdbID").longValue() : null;
        String imdb = text(attrs.path("imdbID"));
        if (imdb != null && !imdb.startsWith("tt")) {
            imdb = null;
        }
        if (tmdb == null && imdb == null) {
            throw new IllegalArgumentException("\"" + title + "\" has neither a TMDB nor an IMDb id.");
        }
        // TodoMovies stores a release date as local midnight, which in UTC is
        // the evening before east of Greenwich: New Year's Day releases would
        // land in the year before. Shifted to noon, it is the same day from
        // UTC-11 to UTC+12, which no fixed shift can beat.
        LocalDate released = date(attrs.path("released"), RELEASE_SHIFT);
        Integer year = released == null ? null : released.getYear();

        // The TMDB id is the movie's identity: the same backup a second time,
        // or a later one, writes nothing it wrote before.
        String ref = "todomovies:movie:" + (tmdb != null ? tmdb : imdb);

        Set<String> lists = new LinkedHashSet<>();
        for (JsonNode list : movie.path("Rels").path("lists").path("Items")) {
            String name = listNames.get(text(list));
            if (name != null) {
                lists.add(name);
            }
        }
        return new Movie(ref, title, year, imdb, tmdb, attrs.path("isWatched").asInt(0) == 1,
                date(attrs.path("insertionDate"), 0), rating(attrs.path("myScore")), lists);
    }

    /** ObjectID ({@code /MovieList/p1}) to the list's name, for lists that have one. */
    private static Map<String, String> listNames(JsonNode lists) {
        Map<String, String> names = new HashMap<>();
        for (JsonNode list : lists) {
            String id = text(list.path("ObjectID"));
            JsonNode attrs = list.path("Attrs");
            String name = text(attrs.path("name"));
            if (name == null) {
                name = text(attrs.path("title"));
            }
            if (id != null && name != null) {
                names.put(id, name);
            }
        }
        return names;
    }

    /** TodoMovies' own score is out of ten, this app's scale; 0 means not rated. */
    private static BigDecimal rating(JsonNode score) {
        if (!score.isNumber()) {
            return null;
        }
        double value = score.doubleValue();
        return value > 0 && value <= 10 ? BigDecimal.valueOf(value) : null;
    }

    /** {@code {"Value": 4.79e8, "Class": "NSDate"}}, shifted by {@code shift} seconds, as the UTC date. */
    private static LocalDate date(JsonNode node, long shift) {
        JsonNode value = node.path("Value");
        if (!value.isNumber()) {
            return null;
        }
        return Instant.ofEpochSecond(NSDATE_EPOCH + (long) value.doubleValue() + shift)
                .atZone(ZoneOffset.UTC).toLocalDate();
    }

    private static String text(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.isString() ? value.stringValue() : value.toString();
        return text.isBlank() ? null : text.trim();
    }

    /** What the preview should say about this file. */
    private static final class Counts {
        int watched;
        int watchlist;
        int duplicates;
        final Set<String> lists = new java.util.TreeSet<>();
        final Set<LocalDate> watchDays = new HashSet<>();

        List<String> notes() {
            List<String> notes = new ArrayList<>();
            if (watched > 0) {
                // Movies are usually added in bulk, so the stand-in dates bunch up;
                // saying how much lets the user decide before statistics fill with it.
                notes.add("TodoMovies does not record when you watched a movie, so the day you "
                        + "added it stands in (UTC): " + watched + " viewing(s) fall on "
                        + watchDays.size() + " day(s).");
            }
            if (watchlist > 0) {
                notes.add(watchlist + " movie(s) you had not watched yet go to your Watchlist.");
            }
            if (!lists.isEmpty()) {
                notes.add("Your TodoMovies lists come across as lists of the same names: "
                        + String.join(", ", lists) + ".");
            }
            if (duplicates > 0) {
                notes.add(duplicates + " movie(s) appear twice in the file and are imported once.");
            }
            return notes;
        }
    }
}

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
        List<ImportRow> rows = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Counts counts = new Counts();
        int index = 0;
        for (JsonNode movie : root.path("Movie")) {
            index++;
            try {
                movie(movie, listNames, rows, seen, counts);
            } catch (RuntimeException e) {
                problems.add("Movie " + index + ": " + e.getMessage());
            }
        }
        return new ImportParser.Parsed(ImportSource.TODO_MOVIES, rows, problems, counts.notes());
    }

    private static void movie(JsonNode movie, Map<String, String> listNames, List<ImportRow> rows,
                              Set<String> seen, Counts counts) {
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
        LocalDate released = date(attrs.path("released"));
        Integer year = released == null ? null : released.getYear();

        // The TMDB id is the movie's identity: the same backup a second time,
        // or a later one, writes nothing it wrote before.
        String ref = "todomovies:movie:" + (tmdb != null ? tmdb : imdb);
        if (!seen.add(ref)) {
            counts.duplicates++;
            return;
        }

        ImportRow row;
        if (attrs.path("isWatched").asInt(0) == 1) {
            row = new ImportRow(ref, title, year, imdb, TitleType.MOVIE, null, null, null,
                    date(attrs.path("insertionDate")), rating(attrs.path("myScore")), tmdb);
        } else {
            counts.watchlist++;
            row = new ImportRow(ref, title, year, imdb, TitleType.MOVIE, null, null, null,
                    null, null, tmdb).asWatchlist();
        }
        rows.add(row);

        for (JsonNode list : movie.path("Rels").path("lists").path("Items")) {
            String name = listNames.get(text(list));
            if (name != null) {
                counts.lists.add(name);
                rows.add(new ImportRow(ref, title, year, imdb, TitleType.MOVIE, null, null, null,
                        null, null, tmdb).asListEntry(name));
            }
        }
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

    /** {@code {"Value": 4.79e8, "Class": "NSDate"}}, as the UTC date. */
    private static LocalDate date(JsonNode node) {
        JsonNode value = node.path("Value");
        if (!value.isNumber()) {
            return null;
        }
        return Instant.ofEpochSecond(NSDATE_EPOCH + (long) value.doubleValue())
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
        int watchlist;
        int duplicates;
        final Set<String> lists = new java.util.TreeSet<>();

        List<String> notes() {
            List<String> notes = new ArrayList<>();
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

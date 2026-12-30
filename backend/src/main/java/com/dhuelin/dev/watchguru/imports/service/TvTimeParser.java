package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the two JSON files "TV Time Out" wrote from a TV Time account:
 * {@code tvtime-movies-*.json} and {@code tvtime-series-*.json}. TV Time's
 * own export, a ZIP of CSV files, is read by {@link TvTimeExport}.
 *
 * <p>TV Time identifies everything by TheTVDB id, and movies by IMDb id too,
 * so these rows carry ids and never need to be matched by name. What a row
 * means:
 * <ul>
 *   <li>a watched movie is a viewing on its {@code watched_at} date;</li>
 *   <li>a movie not watched is a Watchlist entry;</li>
 *   <li>every watched regular episode is a viewing;</li>
 *   <li>a series with no watched episode at all is a Watchlist entry.</li>
 * </ul>
 *
 * <p>Specials are left out. TheTVDB and TMDB number them differently, so
 * "special 3" on one is often a different episode on the other, and marking
 * the wrong one watched is worse than saying it was skipped.
 */
final class TvTimeParser {

    private TvTimeParser() {
    }

    /** A uuid is 36 characters, and it goes into the reference of every row of its entry. */
    private static final int MAX_UUID = 64;

    static ImportParser.Parsed parse(String text, ImportLimits limits) {
        JsonNode root;
        try {
            root = ImportLimits.json(text);
        } catch (JacksonException e) {
            return new ImportParser.Parsed(ImportSource.UNKNOWN, List.of(),
                    List.of(Words.say("import.json.unreadable")));
        }
        if (!root.isArray() || !looksLikeTvTime(root)) {
            return new ImportParser.Parsed(ImportSource.UNKNOWN, List.of(), List.of(
                    Words.say("import.json.unknown.tv_time")));
        }

        List<ImportRow> rows = new ArrayList<>();
        ImportParser.Lines problems = new ImportParser.Lines();
        Counts counts = new Counts();
        int index = 0;
        for (JsonNode item : root) {
            index++;
            try {
                if (item.has("seasons")) {
                    series(item, rows, counts, limits);
                } else {
                    limits.keep(rows, movie(item, counts));
                }
            } catch (ImportLimits.TooLarge e) {
                throw e;
            } catch (RuntimeException e) {
                problems.add(Words.say("import.entry", String.valueOf(index), e.getMessage()));
            }
        }
        // One row per ref: the apps key their lists on it, and a show TV Time
        // lists twice would otherwise put the same episode in twice.
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<ImportRow> unique = new ArrayList<>(rows.size());
        for (ImportRow row : rows) {
            if (seen.add(row.sourceRef())) {
                unique.add(row);
            } else {
                counts.duplicates++;
            }
        }
        counts.together(unique);
        return new ImportParser.Parsed(ImportSource.TV_TIME, unique, problems, counts.notes());
    }

    /** Both files are arrays of objects with a TV Time uuid and an id block. */
    private static boolean looksLikeTvTime(JsonNode root) {
        if (root.isEmpty()) {
            return false;
        }
        JsonNode first = root.get(0);
        return first.isObject() && first.has("uuid") && first.path("id").isObject() && first.has("title");
    }

    private static ImportRow movie(JsonNode item, Counts counts) {
        String uuid = uuid(item);
        String title = required(item, "title");
        Integer year = item.path("year").isIntegralNumber() ? item.path("year").intValue() : null;
        String imdb = imdb(item.path("id"));

        if (!item.path("is_watched").asBoolean(false)) {
            counts.watchlistMovies++;
            return new ImportRow(ImportRow.WATCHLIST_REF_PREFIX + "tvtime:movie:" + uuid, title, year, imdb,
                    TitleType.MOVIE, null, null, null, null, null, null, null);
        }
        if (item.path("rewatch_count").asInt(0) > 0) {
            counts.rewatches++;
        }
        return new ImportRow("tvtime:movie:" + uuid, title, year, imdb, TitleType.MOVIE,
                null, null, null, date(item.path("watched_at")), null, null, null);
    }

    private static void series(JsonNode item, List<ImportRow> rows, Counts counts, ImportLimits limits) {
        String uuid = uuid(item);
        // Cut once: every row of its episodes then holds the same text.
        String title = ImportRow.cut(required(item, "title"));
        Long tvdb = tvdb(item.path("id"));
        if (tvdb == null) {
            throw new IllegalArgumentException(Words.say("import.no_tvdb_id", title));
        }
        String imdb = imdb(item.path("id"));

        int watched = 0;
        boolean anyWatched = false;
        for (JsonNode season : item.path("seasons")) {
            boolean specials = season.path("is_specials").asBoolean(false) || season.path("number").asInt(-1) == 0;
            int seasonNumber = season.path("number").asInt(-1);
            for (JsonNode episode : season.path("episodes")) {
                if (!episode.path("is_watched").asBoolean(false)) {
                    continue;
                }
                anyWatched = true;
                if (specials || episode.path("special").asBoolean(false)) {
                    counts.specials++;
                    continue;
                }
                if (seasonNumber < 0 || !episode.path("number").isIntegralNumber()) {
                    continue;
                }
                if (episode.path("rewatch_count").asInt(0) > 0) {
                    counts.rewatches++;
                }
                watched++;
                // The episode's own TVDB id is its identity: stable across
                // exports, so the same file a second time writes nothing.
                Long episodeTvdb = tvdb(episode.path("id"));
                String ref = episodeTvdb != null
                        ? "tvtime:episode:" + episodeTvdb
                        : "tvtime:episode:" + uuid + ":" + seasonNumber + ":" + episode.path("number").intValue();
                limits.keep(rows, new ImportRow(ref, title, null, imdb, TitleType.TV_SERIES,
                        seasonNumber, episode.path("number").intValue(),
                        text(episode.path("name")), date(episode.path("watched_at")), null, null, tvdb));
            }
        }
        // Only specials watched is still a series somebody started; it is
        // not a Watchlist entry.
        if (watched == 0 && !anyWatched) {
            counts.watchlistSeries++;
            limits.keep(rows, new ImportRow(ImportRow.WATCHLIST_REF_PREFIX + "tvtime:series:" + uuid, title, null, imdb,
                    TitleType.TV_SERIES, null, null, null, null, null, null, tvdb));
        }
    }

    /**
     * TV Time stores UTC instants; this app imports dates. A viewing marked
     * late in the evening west of Greenwich can land on the next day, which
     * TV Time Out's own summary warns about too.
     */
    private static LocalDate date(JsonNode node) {
        String value = text(node);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value).atZone(ZoneOffset.UTC).toLocalDate();
        } catch (DateTimeParseException e) {
            try {
                return LocalDate.parse(value.length() > 10 ? value.substring(0, 10) : value);
            } catch (DateTimeParseException again) {
                throw new IllegalArgumentException(Words.say("import.unreadable_date", value));
            }
        }
    }

    private static Long tvdb(JsonNode ids) {
        JsonNode value = ids.path("tvdb");
        if (value.isIntegralNumber()) {
            return value.longValue();
        }
        String text = text(value);
        if (text == null) {
            return null;
        }
        try {
            return Long.valueOf(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String imdb(JsonNode ids) {
        String value = text(ids.path("imdb"));
        return value != null && value.startsWith("tt") ? value : null;
    }

    /** The entry's uuid, which every reference made of it carries. */
    private static String uuid(JsonNode item) {
        String uuid = required(item, "uuid");
        if (uuid.length() > MAX_UUID) {
            throw new IllegalArgumentException(Words.say("import.uuid_too_long", MAX_UUID));
        }
        return uuid;
    }

    private static String required(JsonNode node, String field) {
        String value = text(node.path(field));
        if (value == null) {
            throw new IllegalArgumentException(Words.say("import.missing_field", field));
        }
        return value;
    }

    private static String text(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.isString() ? value.stringValue() : value.toString();
        return text.isBlank() ? null : text.trim();
    }

    /**
     * What the file holds that the import deliberately does not bring across.
     * TV Time's own export ({@link TvTimeExport}) counts the same things and
     * says them in the same words.
     */
    static final class Counts {
        /** More of one series on a day than most people watch. */
        static final int MANY_A_DAY = 10;

        int specials;
        int rewatches;
        int watchlistMovies;
        int watchlistSeries;
        int duplicates;
        private int together;

        /**
         * Counts the viewings on a day that has {@link #MANY_A_DAY} or more
         * episodes of one series. TV Time ticked a whole season with one tap
         * and gave every episode the time of that tap.
         */
        void together(List<ImportRow> rows) {
            java.util.Map<List<Object>, Integer> days = new java.util.HashMap<>();
            for (ImportRow row : rows) {
                if (row.episodeNumber() != null && row.watchedAt() != null) {
                    Object series = row.tvdbId() != null ? row.tvdbId() : row.titleText();
                    days.merge(List.of(series, row.watchedAt()), 1, Integer::sum);
                }
            }
            together = days.values().stream().filter(count -> count >= MANY_A_DAY).mapToInt(count -> count).sum();
        }

        List<String> notes() {
            List<String> notes = new ArrayList<>();
            if (watchlistMovies + watchlistSeries > 0) {
                notes.add(Words.say("import.tv_time.watchlist", watchlistMovies + watchlistSeries));
            }
            if (specials > 0) {
                notes.add(Words.say("import.tv_time.specials", specials));
            }
            if (rewatches > 0) {
                notes.add(Words.say("import.tv_time.rewatches", rewatches));
            }
            if (duplicates > 0) {
                notes.add(Words.say("import.tv_time.duplicates", duplicates));
            }
            if (together > 0) {
                notes.add(Words.say("import.tv_time.together", together, MANY_A_DAY));
            }
            notes.add(Words.say("import.tv_time.not_imported"));
            return notes;
        }
    }
}

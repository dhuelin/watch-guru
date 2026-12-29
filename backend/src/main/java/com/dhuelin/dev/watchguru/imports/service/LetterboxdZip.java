package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The ZIP Letterboxd hands out from Settings → Import & Export, read as one
 * history.
 *
 * <ul>
 *   <li>{@code diary.csv}: one viewing per entry, with the date watched;</li>
 *   <li>{@code watched.csv}: every film marked watched. Those with no diary
 *       entry become one viewing, dated when they were logged;</li>
 *   <li>{@code ratings.csv}: a rating for a film already read, where its row
 *       has none of its own;</li>
 *   <li>{@code watchlist.csv}: Watchlist entries;</li>
 *   <li>{@code lists/*.csv}: each a list of the same name (#256).</li>
 * </ul>
 *
 * <p>Films are joined across files by name and year, not by URI: the diary's
 * URIs name the diary entry, the other files' name the film.
 */
final class LetterboxdZip {

    private LetterboxdZip() {
    }

    /** Whether a file of an archive may be one this reads: by its name, or by the lists folder it is in. */
    static boolean wants(String path) {
        return path.endsWith(".csv")
                && (KNOWN.contains(ExportZip.baseName(path)) || path.startsWith(LISTS) || path.contains("/" + LISTS));
    }

    /**
     * @param archive the files {@link #wants} kept, by path
     * @param limits  what the import they belong to may hold
     */
    static ImportParser.Parsed parse(Map<String, String> archive, ImportLimits limits) {
        Map<String, String> files = exportRoot(archive);
        String diary = files.get("diary.csv");
        String watched = files.get("watched.csv");
        String ratings = files.get("ratings.csv");
        String watchlist = files.get("watchlist.csv");
        boolean anyList = files.keySet().stream().anyMatch(path -> path.startsWith(LISTS));
        if (diary == null && watched == null && watchlist == null && !anyList) {
            return new ImportParser.Parsed(ImportSource.UNKNOWN, List.of(), List.of(
                    "That ZIP is neither Letterboxd's export (diary.csv, watched.csv, watchlist.csv or a "
                            + "lists/ folder; Settings → Import & Export) nor TV Time's "
                            + "(tracking-prod-records-v2.csv, tracking-prod-records.csv)."));
        }

        List<ImportRow> rows = new ArrayList<>();
        ImportParser.Lines problems = new ImportParser.Lines();
        Set<String> seen = new HashSet<>();

        if (diary != null) {
            ImportParser.Parsed parsed = section(diary, "diary.csv", problems, limits);
            for (ImportRow row : parsed.rows()) {
                rows.add(row);
                seen.add(film(row));
            }
        }
        if (watched != null) {
            ImportParser.Parsed parsed = section(watched, "watched.csv", problems, limits);
            for (ImportRow row : parsed.rows()) {
                if (seen.add(film(row))) {
                    rows.add(row);
                }
            }
        }
        if (ratings != null) {
            Map<String, java.math.BigDecimal> byFilm = new HashMap<>();
            for (ImportRow row : section(ratings, "ratings.csv", problems, limits).rows()) {
                if (row.rating() != null) {
                    byFilm.put(film(row), row.rating());
                }
            }
            for (int i = 0; i < rows.size(); i++) {
                ImportRow row = rows.get(i);
                java.math.BigDecimal rating = byFilm.get(film(row));
                if (row.rating() == null && rating != null) {
                    rows.set(i, new ImportRow(row.sourceRef(), row.titleText(), row.year(), row.imdbId(),
                            row.titleType(), null, null, null, row.watchedAt(), rating, row.tmdbId(), row.tvdbId()));
                }
            }
        }
        int wanted = 0;
        if (watchlist != null) {
            for (ImportRow row : section(watchlist, "watchlist.csv", problems, limits).rows()) {
                // A film already watched is not something to watch.
                if (!seen.contains(film(row))) {
                    rows.add(row);
                    wanted++;
                }
            }
        }

        List<String> notes = new ArrayList<>();
        if (wanted > 0) {
            notes.add(ImportLimits.grouped(wanted) + " film(s) from your Letterboxd watchlist go to your Watchlist.");
        }
        int listed = 0;
        int listsRead = 0;
        java.util.TreeMap<String, String> lists = new java.util.TreeMap<>();
        for (var file : files.entrySet()) {
            if (file.getKey().startsWith(LISTS)) {
                lists.put(file.getKey(), file.getValue());
            }
        }
        for (var list : lists.entrySet()) {
            String name = list.getKey();
            if (!LetterboxdList.is(list.getValue())) {
                continue;
            }
            ImportParser.Parsed parsed = LetterboxdList.parse(list.getValue(), ImportParser.listName(name), limits);
            rows.addAll(parsed.rows());
            listed += parsed.rows().size();
            listsRead++;
            parsed.problems().forEach(problems::add);
            problems.unsaid(parsed.unsaid());
        }
        if (listsRead > 0) {
            notes.add(ImportLimits.grouped(listed) + " film(s) from " + ImportLimits.grouped(listsRead)
                    + " Letterboxd list(s) go to lists of the same names.");
        }
        notes.add("Reviews and likes are not imported.");
        return new ImportParser.Parsed(ImportSource.LETTERBOXD, rows, problems, notes);
    }

    private static ImportParser.Parsed section(String csv, String name, ImportParser.Lines problems,
                                               ImportLimits limits) {
        ImportParser.Parsed parsed = ImportParser.read(csv, name, limits);
        if (parsed.source() != ImportSource.LETTERBOXD) {
            problems.add(name + " is not in Letterboxd's format and was left out.");
            return new ImportParser.Parsed(parsed.source(), List.of(), List.of());
        }
        parsed.problems().forEach(problem -> problems.add(name + ": " + problem));
        problems.unsaid(parsed.unsaid());
        return parsed;
    }

    private static String film(ImportRow row) {
        return row.titleText().trim().toLowerCase(Locale.ROOT) + "|" + row.year();
    }

    private static final List<String> KNOWN = List.of("diary.csv", "watched.csv", "ratings.csv", "watchlist.csv");

    /** The export's folder of lists, one CSV each; kept apart from {@link #KNOWN} by this prefix. */
    private static final String LISTS = "lists/";

    /**
     * The export's own files, by bare name. They sit at the top, or all in one
     * enclosing folder for an export unpacked and zipped again. Its own
     * folders (deleted/, lists/) hold files with the same names, and must
     * never stand in for the real ones.
     */
    private static Map<String, String> exportRoot(Map<String, String> all) {
        String prefix = "";
        // A ZIP of the lists/ folder alone reads too (#256).
        if (KNOWN.stream().noneMatch(all::containsKey) && all.keySet().stream().noneMatch(p -> p.startsWith(LISTS))) {
            java.util.Set<String> folders = new java.util.HashSet<>();
            for (String path : all.keySet()) {
                int slash = path.indexOf('/');
                if (slash > 0 && KNOWN.contains(path.substring(slash + 1))) {
                    folders.add(path.substring(0, slash + 1));
                }
            }
            if (folders.size() != 1) {
                return Map.of();
            }
            prefix = folders.iterator().next();
        }
        Map<String, String> files = new HashMap<>();
        for (String name : KNOWN) {
            String text = all.get(prefix + name);
            if (text != null) {
                files.put(name, text);
            }
        }
        // Only directly in the export's own lists/ folder: deleted/lists/
        // holds lists the user deleted.
        String lists = prefix + LISTS;
        for (var entry : all.entrySet()) {
            String rest = entry.getKey().startsWith(lists) ? entry.getKey().substring(lists.length()) : null;
            if (rest != null && !rest.isEmpty() && !rest.contains("/")) {
                files.put(LISTS + rest, entry.getValue());
            }
        }
        return files;
    }
}

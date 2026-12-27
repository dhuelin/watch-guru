package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One Letterboxd list, as its "Export list" or the export ZIP's
 * {@code lists/} folder writes it (#256). Every row goes to a list of the
 * same name, and none is marked watched.
 *
 * <pre>
 * Letterboxd list export v7
 * Date,Name,Tags,URL,Description
 * 2026-01-02,Best of 2025,,https://boxd.it/abc,
 *
 * Position,Name,Year,URL,Description
 * 1,Sinners,2025,https://boxd.it/xyz,
 * </pre>
 */
final class LetterboxdList {

    private static final String MARKER = "letterboxd list export";

    private LetterboxdList() {
    }

    /** Whether the text is a Letterboxd list rather than any other CSV. */
    static boolean is(String text) {
        if (text == null) {
            return false;
        }
        String start = text.stripLeading();
        if (start.startsWith("\uFEFF")) {
            start = start.substring(1);
        }
        return start.toLowerCase(Locale.ROOT).startsWith(MARKER);
    }

    /**
     * @param fallbackName the list's name when the file does not give one,
     *                     from the file's name; may be null
     */
    static ImportParser.Parsed parse(String text, String fallbackName, ImportLimits limits) {
        List<List<String>> csv = CsvReader.parse(text, limits);
        String name = null;
        int films = -1;
        for (int i = 0; i < csv.size(); i++) {
            List<String> line = csv.get(i);
            String first = line.isEmpty() ? "" : line.getFirst().trim().toLowerCase(Locale.ROOT);
            if (first.equals("date") && name == null && i + 1 < csv.size()) {
                Map<String, Integer> head = ImportParser.index(line);
                name = ImportParser.blankToNull(ImportParser.value(head, csv.get(i + 1), "name"));
            } else if (first.equals("position")) {
                films = i;
                break;
            }
        }
        if (name == null) {
            name = fallbackName == null ? "Letterboxd list" : fallbackName;
        }
        name = name.strip();
        if (films < 0) {
            return new ImportParser.Parsed(ImportSource.LETTERBOXD, List.of(), List.of(
                    "The list \"" + ImportParser.cut(name, ImportParser.MAX_NAME_SAID) + "\" has no films in it."));
        }

        Map<String, Integer> columns = ImportParser.index(csv.get(films));
        List<ImportRow> rows = new ArrayList<>();
        ImportParser.Lines problems = new ImportParser.Lines();
        // Once, and not the whole of it in every line.
        String said = ImportParser.cut(name, ImportParser.MAX_NAME_SAID);
        for (int i = films + 1; i < csv.size(); i++) {
            List<String> line = csv.get(i);
            if (line.stream().allMatch(String::isBlank)) {
                continue;
            }
            String title = ImportParser.blankToNull(ImportParser.value(columns, line, "name"));
            if (title == null) {
                problems.add(said + ", line " + (i + 1) + ": no film name");
                continue;
            }
            String year = ImportParser.value(columns, line, "year");
            String url = ImportParser.blankToNull(ImportParser.value(columns, line, "url"));
            limits.keep(rows, new ImportRow(
                    ImportParser.contentRef("letterboxd", url, title, year),
                    title,
                    ImportParser.integer(year),
                    null,
                    // Letterboxd is films only; see ImportParser.letterboxd.
                    TitleType.MOVIE,
                    null, null, null, null, null).asListEntry(name));
        }
        List<String> notes = rows.isEmpty() ? List.of()
                : List.of(ImportLimits.grouped(rows.size()) + " film(s) go to your list \"" + said
                        + "\" and none is marked watched.");
        return new ImportParser.Parsed(ImportSource.LETTERBOXD, rows, problems, notes);
    }
}

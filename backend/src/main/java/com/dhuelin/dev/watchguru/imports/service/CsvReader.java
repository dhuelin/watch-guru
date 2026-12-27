package com.dhuelin.dev.watchguru.imports.service;

import java.util.ArrayList;
import java.util.List;

/**
 * A small RFC 4180 reader.
 *
 * <p>Hand-written rather than a dependency, and the reason is the input: these
 * files come from Netflix, IMDb and Letterboxd, whose titles contain commas,
 * quotation marks and newlines as a matter of course. A split on "," produces
 * a plausible-looking import that is wrong in exactly the rows a user would
 * notice.
 *
 * <p>Handles quoted fields, doubled quotes inside them, embedded newlines, and
 * both line endings. It does not handle alternative delimiters, because none
 * of the four formats uses one.
 */
public final class CsvReader {

    private CsvReader() {
    }

    /** Splits a whole document into rows of fields. Blank lines are dropped. */
    public static List<List<String>> parse(String text) {
        return parse(text, new ImportLimits());
    }

    /**
     * {@link #parse(String)} for one file of an import, inside what that
     * import may hold.
     *
     * @throws ImportLimits.TooLarge when the file has more rows or cells
     */
    static List<List<String>> parse(String text, ImportLimits limits) {
        Table table = new Table(limits);
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean fieldWasQuoted = false;

        // A byte-order mark survives every export tool and would otherwise
        // become part of the first header, so the first header never matches.
        int start = !text.isEmpty() && text.charAt(0) == '\uFEFF' ? 1 : 0;

        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);

            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(c);
                }
                continue;
            }

            switch (c) {
                case '"' -> {
                    quoted = true;
                    fieldWasQuoted = true;
                }
                case ',' -> {
                    table.cell(field.toString());
                    field.setLength(0);
                    fieldWasQuoted = false;
                }
                case '\r' -> {
                    // Swallowed; the \n that follows ends the row. A lone \r
                    // as a line ending has not been seen since Mac OS 9.
                }
                case '\n' -> {
                    table.cell(field.toString());
                    field.setLength(0);
                    table.endRow();
                    fieldWasQuoted = false;
                }
                default -> field.append(c);
            }
        }

        if (field.length() > 0 || fieldWasQuoted || !table.row.isEmpty()) {
            table.cell(field.toString());
            table.endRow();
        }
        return table.rows;
    }

    /** The rows read so far, the one being read, and how much they hold. */
    private static final class Table {
        private final List<List<String>> rows = new ArrayList<>();
        private final ImportLimits limits;
        private List<String> row = new ArrayList<>();
        /** Cells of the rows kept, and those of them that hold something. */
        private int cells;
        private int filled;
        private int filledInRow;

        Table(ImportLimits limits) {
            this.limits = limits;
        }

        void cell(String value) {
            row.add(value);
            if (!value.isEmpty()) {
                filledInRow++;
            }
            // Here and not at the row's end: a file need not have a second row.
            limits.cells(cells + row.size(), filled + filledInRow);
        }

        void endRow() {
            if (!isBlank(row)) {
                limits.row();
                rows.add(row);
                cells += row.size();
                filled += filledInRow;
            }
            row = new ArrayList<>();
            filledInRow = 0;
        }
    }

    private static boolean isBlank(List<String> row) {
        return row.stream().allMatch(f -> f == null || f.isBlank());
    }
}

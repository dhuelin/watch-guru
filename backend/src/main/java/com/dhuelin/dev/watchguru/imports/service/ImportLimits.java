package com.dhuelin.dev.watchguru.imports.service;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Locale;

/**
 * How much one import may hold once it is read.
 *
 * <p>The size of an import is bounded where it arrives: the request, and
 * {@link ExportZip} for what a ZIP unpacks to. Size says little about what is
 * built from it, so that is counted too: the rows of all the files of one
 * import together, and the cells of each file. One of these is made for each
 * import and handed to everything that reads a file of it.
 *
 * <p>The numbers are several times the longest history anybody has described,
 * a TV Time export of about 12 MB with roughly 50,000 lines of 28 columns
 * (docs/IMPORT.md, "Big files").
 */
final class ImportLimits {

    /** Rows of the files of one import together, and the entries an import comes to. */
    static final int MAX_ROWS = 300_000;
    /** Cells of one file, empty ones included. */
    static final int MAX_CELLS = 5_000_000;
    /** Cells of one file that hold something. */
    static final int MAX_FILLED_CELLS = 2_000_000;
    /**
     * Names, values and brackets of one JSON file. A file of the 10 million
     * characters a request takes has about 1.3 million as TV Time Out wrote
     * it, without a space.
     */
    static final int MAX_JSON_TOKENS = 2_000_000;

    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxTokenCount(MAX_JSON_TOKENS).build())
            .build()).build();

    private final int maxRows;
    private final int maxCells;
    private final int maxFilledCells;
    private int rows;

    ImportLimits() {
        this(MAX_ROWS, MAX_CELLS, MAX_FILLED_CELLS);
    }

    /** Smaller ones, for a test that should not need a file of millions of cells. */
    ImportLimits(int maxRows, int maxCells, int maxFilledCells) {
        this.maxRows = maxRows;
        this.maxCells = maxCells;
        this.maxFilledCells = maxFilledCells;
    }

    /** One more row that is kept, of whichever file of the import. */
    void row() {
        if (++rows > maxRows) {
            throw new TooLarge("more rows than an import reads (" + grouped(maxRows) + ")");
        }
    }

    /** @param cells  the cells of the file so far
     *  @param filled those of them that hold something */
    void cells(int cells, int filled) {
        if (cells > maxCells || filled > maxFilledCells) {
            throw new TooLarge("more cells than an import reads");
        }
    }

    /**
     * A JSON file of an import, read whole into a tree.
     *
     * @throws TooLarge         when it holds more than {@link #MAX_JSON_TOKENS}
     * @throws JacksonException when it is not JSON
     */
    static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (StreamConstraintsException e) {
            throw new TooLarge("more in it than an import reads");
        }
    }

    /** What an import came to: every file of it is read by now. */
    static void entries(int entries) {
        if (entries > MAX_ROWS) {
            throw new TooLarge("more entries than an import reads (" + grouped(MAX_ROWS) + ")");
        }
    }

    private static String grouped(int number) {
        return String.format(Locale.ROOT, "%,d", number);
    }

    /**
     * An import holds more than is read. The message completes "it has …",
     * and is said in the preview by whoever started the import.
     */
    static final class TooLarge extends RuntimeException {
        TooLarge(String message) {
            super(message);
        }
    }
}

package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * How much one import may hold once it is read.
 *
 * <p>The size of an import is bounded where it arrives: the request, and
 * {@link ExportZip} for what a ZIP unpacks to. Size says little about what is
 * built from it, so that is counted too, while it is built: the rows of all
 * the files of one import together, the cells of each file, and the rows an
 * import comes to with the text they carry. One of these is made for each
 * import and handed to everything that reads a file of it.
 *
 * <p>The longest history anybody has described is a TV Time export of about
 * 12 MB with roughly 50,000 lines of 28 columns (docs/IMPORT.md, "Big
 * files"): six times its lines are read, its cells if every one of them
 * were filled, and an import may come to three times its lines.
 */
final class ImportLimits {

    /** Rows of the files of one import together: an export says a thing in more than one file. */
    static final int MAX_ROWS = 300_000;
    /** Rows an import comes to: what a preview answers with, and what is kept of a file between batches. */
    static final int MAX_ROWS_KEPT = 150_000;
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
    /**
     * Characters the rows of one import carry: references, titles, episode
     * names and IMDb ids. Two hundred a row at the most rows; an honest row
     * has about sixty.
     */
    static final int MAX_TEXT = 30_000_000;

    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxTokenCount(MAX_JSON_TOKENS).build())
            .build()).build();

    private final int maxRows;
    private final int maxCells;
    private final int maxFilledCells;
    private final int maxText;
    /** Rows read from the files so far, and rows made of them. */
    private int rows;
    private int kept;
    private int text;
    private int leftOut;

    ImportLimits() {
        this(MAX_ROWS, MAX_CELLS, MAX_FILLED_CELLS, MAX_TEXT);
    }

    /** Smaller ones, for a test that should not need a file of millions of cells. */
    ImportLimits(int maxRows, int maxCells, int maxFilledCells, int maxText) {
        this.maxRows = maxRows;
        this.maxCells = maxCells;
        this.maxFilledCells = maxFilledCells;
        this.maxText = maxText;
    }

    /** One more row that is read, of whichever file of the import. */
    void row() {
        if (++rows > maxRows) {
            // The number an import may come to, which is the smaller: files
            // with more lines than are read have more than that as well, and
            // one import is not told two different limits (#520).
            throw new TooLarge(Words.say("import.limit.rows", Math.min(maxRows, MAX_ROWS_KEPT)));
        }
    }

    /** @param cells  the cells of the file so far
     *  @param filled those of them that hold something */
    void cells(int cells, int filled) {
        if (cells > maxCells) {
            throw new TooLarge(Words.say("import.limit.cells", maxCells), true);
        }
        if (filled > maxFilledCells) {
            throw new TooLarge(Words.say("import.limit.filled_cells", maxFilledCells), true);
        }
    }

    /**
     * One more row an import comes to, counted with what it carries before it
     * is kept. A row under a reference no commit could keep is left out and
     * counted instead: see {@link #leftOut}.
     *
     * @throws TooLarge when the import has more rows, or its rows more text
     */
    void keep(List<ImportRow> into, ImportRow row) {
        if (!row.hasRefThatIsKept()) {
            leftOut++;
            return;
        }
        if (++kept > maxRows) {
            throw new TooLarge(Words.say("import.limit.rows", Math.min(maxRows, MAX_ROWS_KEPT)));
        }
        if ((text += carried(row)) > maxText) {
            throw new TooLarge(Words.say("import.limit.text", maxText));
        }
        into.add(row);
    }

    /** The characters a row carries, in its reference, title, episode name and IMDb id. */
    static int carried(ImportRow row) {
        return length(row.sourceRef()) + length(row.titleText()) + length(row.episodeName()) + length(row.imdbId());
    }

    private static int length(String text) {
        return text == null ? 0 : text.length();
    }

    /** Rows that were left out for their reference. */
    int leftOut() {
        return leftOut;
    }

    /**
     * A JSON file of an import, read whole into a tree.
     *
     * @throws TooLarge         when it holds more than {@link #MAX_JSON_TOKENS},
     *                          or is past another of the reader's own limits
     * @throws JacksonException when it is not JSON
     */
    static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (StreamConstraintsException e) {
            throw new TooLarge(null, true);
        }
    }

    /**
     * An import holds more than is read. The message says what it has more
     * of, after "it has", "its files have" or "one of its files has", or is
     * null where that would tell nobody anything. Said in the preview by
     * whoever started the import.
     */
    static final class TooLarge extends RuntimeException {
        /** Whether it is one file that has more, not the files of the import together. */
        private final boolean ofOneFile;

        TooLarge(String message) {
            this(message, false);
        }

        TooLarge(String message, boolean ofOneFile) {
            super(message);
            this.ofOneFile = ofOneFile;
        }

        boolean ofOneFile() {
            return ofOneFile;
        }
    }
}

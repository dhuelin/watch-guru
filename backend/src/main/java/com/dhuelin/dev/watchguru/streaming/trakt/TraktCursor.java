package com.dhuelin.dev.watchguru.streaming.trakt;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How far a link has read somebody's Trakt history, as kept in
 * {@code linked_streaming_account.last_sync_cursor}.
 *
 * <p>Trakt gives history newest first and nothing else, so one instant is
 * not enough to say what has been read. A sync that stops part-way (a long
 * first history, a catalogue provider that is down) has read the newest part
 * and not the rest, and "everything after X" cannot say that. Hence two
 * parts: where the next sync asks for what is new, and the older stretch
 * that is still to read, if there is one (#410).
 *
 * <p>Written as {@code v2;from=…;since=…;before=…;page=…;held=…@…}, with what
 * is absent left out. A value from before this format is a bare instant, the
 * newest viewing read at the time: those links read at most their newest
 * 2,000 viewings, so what is older than it counts as not read.
 *
 * @param from  where the next sync asks for what is new ({@code start_at}),
 *              or null before anything was read
 * @param older the stretch below {@code from} that is still to read, or null
 *              when the history has been read to its beginning
 * @param held  the title a sync is waiting at because the catalogue provider
 *              could not be reached for it, or null
 */
record TraktCursor(Instant from, Older older, Held held) {

    private static final String VERSION = "v2";

    /** A link that has read nothing yet. */
    static final TraktCursor NOTHING_READ = new TraktCursor(null, null, null);

    /**
     * A stretch of history still to read, from its newest end down.
     *
     * @param since  its older end ({@code start_at}), or null for the
     *               beginning of the history
     * @param before its newer end ({@code end_at}), which moves down as the
     *               stretch is read; or null for no upper limit
     * @param page   which page to ask for at {@code before}: 1, unless more
     *               viewings share that second than fit on a page
     */
    record Older(Instant since, Instant before, int page) {

        Older {
            page = Math.max(page, 1);
        }

        /**
         * This stretch and an older one as a single stretch. What lies
         * between them was read already and is read again; its viewings are
         * recognised by their Trakt ids and written once.
         */
        Older joinedWith(Older below) {
            return below == null ? this : new Older(below.since(), before, page);
        }
    }

    /**
     * @param title which title, as {@link #keyOf}: a mark to recognise it by,
     *              not something to read
     * @param since when the sync first stopped at it
     */
    record Held(String title, Instant since) {
    }

    /** What a stored value says; anything unreadable counts as nothing read. */
    static TraktCursor parse(String stored) {
        if (stored == null || stored.isBlank()) {
            return NOTHING_READ;
        }
        String value = stored.strip();
        if (!value.startsWith(VERSION + ";") && !value.equals(VERSION)) {
            // The format before #410: the newest viewing read, less a minute.
            Instant newest = Instant.parse(value);
            return new TraktCursor(newest, new Older(null, newest.plusSeconds(1), 1), null);
        }
        Map<String, String> fields = new LinkedHashMap<>();
        for (String field : value.substring(VERSION.length()).split(";")) {
            int equals = field.indexOf('=');
            if (equals > 0) {
                fields.put(field.substring(0, equals), field.substring(equals + 1));
            }
        }
        Instant since = instant(fields.get("since"));
        Instant before = instant(fields.get("before"));
        Older older = fields.containsKey("before") || fields.containsKey("since") || fields.containsKey("page")
                ? new Older(since, before, fields.containsKey("page") ? Integer.parseInt(fields.get("page")) : 1)
                : null;
        Held held = null;
        String heldField = fields.get("held");
        if (heldField != null) {
            int at = heldField.lastIndexOf('@');
            held = new Held(heldField.substring(0, at), Instant.parse(heldField.substring(at + 1)));
        }
        return new TraktCursor(instant(fields.get("from")), older, held);
    }

    /** The value to store, or null when there is nothing to say yet. */
    String write() {
        if (from == null && older == null && held == null) {
            return null;
        }
        StringBuilder out = new StringBuilder(VERSION);
        if (from != null) {
            out.append(";from=").append(from);
        }
        if (older != null) {
            if (older.since() != null) {
                out.append(";since=").append(older.since());
            }
            if (older.before() != null) {
                out.append(";before=").append(older.before());
            }
            out.append(";page=").append(older.page());
        }
        if (held != null) {
            out.append(";held=").append(held.title()).append('@').append(held.since());
        }
        return out.toString();
    }

    /**
     * A short mark for a title, the same for every viewing of it: a series'
     * forty episodes are one title to wait for, not forty.
     */
    static String keyOf(String imdbId, String type, String name, Integer year) {
        String title = imdbId != null ? imdbId : type + "/" + name + "/" + year;
        return Integer.toHexString(title.hashCode());
    }

    /** Whole seconds are what Trakt filters by; a fraction would only lengthen the value. */
    static Instant seconds(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.SECONDS);
    }

    private static Instant instant(String value) {
        return value == null || value.isBlank() ? null : Instant.parse(value);
    }
}

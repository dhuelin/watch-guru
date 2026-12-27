package com.dhuelin.dev.watchguru.streaming.trakt;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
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
 * <p>Written as {@code v2;from=…;since=…;before=…;held=…@…;gave=…,…}, with
 * what is absent left out. A value from before this format is a bare instant,
 * the newest viewing read at the time: those links read at most their newest
 * 2,000 viewings, so what is older than it counts as not read.
 *
 * @param from   where the next sync asks for what is new ({@code start_at}),
 *               or null before anything was read
 * @param older  the stretch below {@code from} that is still to read, or null
 *               when the history has been read to its beginning
 * @param held   the title a sync is waiting at because the catalogue provider
 *               could not be reached for it, or null
 * @param gaveUp the titles given up after their wait, as {@link #keyOf},
 *               oldest first: one of them met again is not waited for again
 */
record TraktCursor(Instant from, Older older, Held held, List<String> gaveUp) {

    private static final String VERSION = "v2";

    /** A link that has read nothing yet. */
    static final TraktCursor NOTHING_READ = new TraktCursor(null, null, null, List.of());

    TraktCursor {
        gaveUp = gaveUp == null ? List.of() : List.copyOf(gaveUp);
    }

    TraktCursor(Instant from, Older older, Held held) {
        this(from, older, held, List.of());
    }

    /**
     * A stretch of history still to read, from its newest end down.
     *
     * @param since  its older end ({@code start_at}), or null for the
     *               beginning of the history
     * @param before its newer end ({@code end_at}), which moves down as the
     *               stretch is read; or null for no upper limit
     */
    record Older(Instant since, Instant before) {

        // No page number is kept. Pages are counted only inside one second
        // that holds more viewings than a page, and only within a run: by
        // the next run a viewing of that second may have been removed on
        // Trakt, and the page kept would then skip one. That run reads the
        // second from its first page; what it has is recognised by Trakt's id.

        /**
         * This stretch and an older one as a single stretch. What lies
         * between them was read already and is read again; its viewings are
         * recognised by their Trakt ids and written once.
         */
        Older joinedWith(Older below) {
            return below == null ? this : new Older(below.since(), before);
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
            return new TraktCursor(newest, new Older(null, newest.plusSeconds(1)), null);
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
        Older older = fields.containsKey("before") || fields.containsKey("since")
                ? new Older(since, before)
                : null;
        Held held = null;
        String heldField = fields.get("held");
        if (heldField != null) {
            int at = heldField.lastIndexOf('@');
            held = new Held(heldField.substring(0, at), Instant.parse(heldField.substring(at + 1)));
        }
        String gave = fields.get("gave");
        List<String> gaveUp = gave == null || gave.isBlank() ? List.of() : List.of(gave.split(","));
        return new TraktCursor(instant(fields.get("from")), older, held, gaveUp);
    }

    /** The value to store, or null when there is nothing to say yet. */
    String write() {
        if (from == null && older == null && held == null && gaveUp.isEmpty()) {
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
            if (older.since() == null && older.before() == null) {
                // The whole history is still to read, with nothing to bound
                // it: said, since leaving both out would read as "all read".
                out.append(";since=");
            }
        }
        if (held != null) {
            out.append(";held=").append(held.title()).append('@').append(held.since());
        }
        if (!gaveUp.isEmpty()) {
            out.append(";gave=").append(String.join(",", gaveUp));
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

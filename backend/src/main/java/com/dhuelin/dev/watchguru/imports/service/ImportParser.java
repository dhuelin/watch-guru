package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns somebody's export into rows this codebase can act on.
 *
 * <p>The format is detected from the header rather than chosen by the user.
 * Everybody knows which site they downloaded a file from; nobody knows which
 * of four radio buttons matches its columns, and picking wrong reads one
 * column as another and imports a plausible-looking lie.
 *
 * <p>Nothing here touches the database. Parsing is where the awkward input
 * lives -- four date formats, two rating scales, episodes identified by name
 * in one source and by number in another -- and it is worth being able to test
 * all of that without one.
 */
public final class ImportParser {

    /** Netflix writes US short dates: 3/4/21 is the fourth of March. */
    private static final DateTimeFormatter NETFLIX_DATE = DateTimeFormatter.ofPattern("M/d/yy", Locale.US);

    private ImportParser() {
    }

    /**
     * A stable identity for a row that carries no id of its own.
     *
     * <p>Content, not line number. Line numbers look stable within one file
     * and are not stable between two: re-importing a second export would find
     * "row:2" already used by the first and silently skip it, which is exactly
     * the kind of quiet wrongness an import must not have.
     *
     * @param prefix the tracker, in lower case letters, digits and hyphens:
     *               the start of a reference is how rows of one tracker are
     *               told from another's ({@code SameViewing.ownRows}, #409),
     *               and a prefix of another shape would lose a file its own
     *               rewatches
     */
    static String contentRef(String prefix, String... parts) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update(String.join("\u001f", java.util.Arrays.stream(parts)
                    .map(part -> part == null ? "" : part)
                    .toList()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", hash[i]));
            }
            return prefix + ":" + hex;
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the platform", e);
        }
    }

    /**
     * What a file turned into, along with what could not be read.
     *
     * @param notes  what the source holds and this import leaves out on
     *               purpose, for the preview's warnings
     * @param unsaid lines like those in {@code problems} that a reader
     *               counted and did not keep. What {@link #parse} and
     *               {@link #parseZip} return has none: their last line says
     *               how many there were
     */
    public record Parsed(ImportSource source, List<ImportRow> rows, List<String> problems, List<String> notes,
                         long unsaid) {
        public Parsed(ImportSource source, List<ImportRow> rows, List<String> problems) {
            this(source, rows, problems, List.of());
        }

        public Parsed(ImportSource source, List<ImportRow> rows, List<String> problems, List<String> notes) {
            this(source, rows, problems, notes, 0);
        }

        Parsed(ImportSource source, List<ImportRow> rows, Lines problems, List<String> notes) {
            this(source, rows, problems.said(), notes, problems.unsaid());
        }
    }

    /** Lines of the preview that say what could not be read, and the notes beside them. */
    static final int MAX_PROBLEMS = 50;
    static final int MAX_NOTES = 20;
    /** The longest such line; the longest this writes by itself is about half of it. */
    static final int MAX_LINE = 600;
    /** How much of a file's header, or of a name, a line quotes. */
    static final int MAX_HEADER_SAID = 300;
    public static final int MAX_NAME_SAID = 80;
    /** The lines of a file of a second export in a ZIP that are looked at, to say that it is there. */
    private static final int ROWS_LOOKED_AT = 1_000;

    /**
     * The lines of what could not be read, as a reader collects them: the
     * first fifty, each of a length somebody reads, and a count of the rest.
     */
    static final class Lines {
        private final List<String> said = new ArrayList<>();
        private long unsaid;

        void add(String line) {
            if (said.size() < MAX_PROBLEMS) {
                said.add(cut(line, MAX_LINE));
            } else {
                unsaid++;
            }
        }

        /** Lines another reader counted and did not keep. */
        void unsaid(long lines) {
            unsaid += lines;
        }

        List<String> said() {
            return said;
        }

        long unsaid() {
            return unsaid;
        }
    }

    /** The line that stands for the lines not said. */
    static String more(long lines) {
        return Words.say("import.more", lines);
    }

    /**
     * What an import came to, inside what a preview carries: its rows and
     * their text counted, none under a reference longer than is kept, and
     * lines in a number and of a length somebody reads.
     *
     * @param limits the import's own, which counted the rows as they were made
     */
    static Parsed kept(Parsed parsed, ImportLimits limits) {
        // Every reader counts its rows as it makes them. Counted once more
        // here, over what they came to: an import comes to fewer rows than
        // its files may have, and a reader that does not count is inside
        // the limits too.
        ImportLimits whole = new ImportLimits(ImportLimits.MAX_ROWS_KEPT, ImportLimits.MAX_CELLS,
                ImportLimits.MAX_FILLED_CELLS, ImportLimits.MAX_TEXT);
        List<ImportRow> rows = new ArrayList<>(Math.min(parsed.rows().size(), ImportLimits.MAX_ROWS_KEPT));
        // The apps tell rows apart by their reference, so no two have the
        // same. Netflix has a line for each time an episode was started.
        Map<String, Integer> places = new HashMap<>();
        for (ImportRow row : parsed.rows()) {
            Integer place = places.get(row.sourceRef());
            if (place != null && !rows.get(place).agreesWith(row)) {
                // Our own CSV's reference does not hold the id or the type:
                // two films of one name and year are two rows.
                row = row.toldApart();
                place = places.get(row.sourceRef());
            }
            if (place != null) {
                rows.set(place, rows.get(place).filledFrom(row));
                continue;
            }
            int before = rows.size();
            whole.keep(rows, row);
            if (rows.size() > before) {
                places.put(row.sourceRef(), before);
            }
        }
        List<String> problems = new ArrayList<>();
        int leftOut = limits.leftOut() + whole.leftOut();
        if (leftOut > 0) {
            // First, so that it is not among the lines left out below.
            problems.add(Words.say("import.rows_too_long", leftOut));
        }
        long unsaid = parsed.unsaid() + lines(parsed.problems(), MAX_PROBLEMS, problems);
        if (unsaid > 0) {
            problems.add(more(unsaid));
        }
        List<String> notes = new ArrayList<>();
        long more = lines(parsed.notes(), MAX_NOTES, notes);
        if (more > 0) {
            notes.add(more(more));
        }
        return new Parsed(parsed.source(), rows, problems, notes);
    }

    /** Adds the first of the lines, each of a length somebody reads; answers how many it did not add. */
    private static long lines(List<String> lines, int most, List<String> into) {
        int said = Math.min(most, lines.size());
        for (String line : lines.subList(0, said)) {
            into.add(cut(line, MAX_LINE));
        }
        return lines.size() - said;
    }

    /**
     * An import that holds more than is read, as the preview says it: the
     * words the apps use for a file past the size of a request, and what it
     * has more of.
     */
    private static Parsed tooLarge(boolean zip, ImportLimits.TooLarge e) {
        // Whole sentences for each case, so that every language can order
        // them as it likes. The files of a ZIP together come with what
        // somebody can do about it; nothing helps one file that has too much.
        String which = !zip ? "file" : e.ofOneFile() ? "zip_one" : "zip_all";
        return new Parsed(ImportSource.UNKNOWN, List.of(), List.of(e.getMessage() == null
                ? Words.say("import.too_large." + which)
                : Words.say("import.too_large." + which + ".has", e.getMessage())));
    }

    /** The start of a text and an ellipsis, where it is longer; never half a surrogate pair. */
    public static String cut(String text, int length) {
        if (text.length() <= length) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(length - 1)) ? length - 1 : length;
        return text.substring(0, end) + "…";
    }

    public static Parsed parse(String text) {
        return parse(text, null);
    }

    /** A ZIP: Letterboxd's export comes as one, and so did TV Time's own. */
    public static Parsed parseZip(byte[] zip) {
        Map<String, String> files;
        try {
            files = ExportZip.read(zip, path -> LetterboxdZip.wants(path) || TvTimeExport.wants(path));
        } catch (IllegalArgumentException e) {
            // ExportZip's own limits, in its own words.
            return new Parsed(ImportSource.UNKNOWN, List.of(),
                    List.of(Words.say("import.zip.too_large", e.getMessage())));
        } catch (java.io.IOException e) {
            // What the JDK says of a ZIP it cannot read ("invalid LOC
            // header") tells nobody what to do next.
            boolean locked = e instanceof java.util.zip.ZipException
                    && String.valueOf(e.getMessage()).contains("encrypted");
            return new Parsed(ImportSource.UNKNOWN, List.of(), List.of(locked
                    ? Words.say("import.zip.locked", TvTimeExport.SERIES_FILE, TvTimeExport.FILMS_FILE)
                    : Words.say("import.zip.unreadable")));
        }
        ImportLimits limits = new ImportLimits();
        try {
            return kept(readZip(files, limits), limits);
        } catch (ImportLimits.TooLarge e) {
            return tooLarge(true, e);
        }
    }

    private static Parsed readZip(Map<String, String> files, ImportLimits limits) {
        if (!TvTimeExport.holds(files) || TvTimeExport.holdsByNameOnly(files) && holdsLetterboxdToo(files)) {
            return LetterboxdZip.parse(files, limits);
        }
        Parsed tvTime = TvTimeExport.parse(files, limits);
        // One export a ZIP. Said rather than read: which of the two somebody
        // meant is theirs to say.
        if (holdsLetterboxdToo(files)) {
            List<String> problems = new ArrayList<>(tvTime.problems());
            problems.add(Words.say("import.zip.letterboxd_too"));
            return new Parsed(tvTime.source(), tvTime.rows(), problems, tvTime.notes(), tvTime.unsaid());
        }
        return tvTime;
    }

    /**
     * Whether the ZIP has films of a Letterboxd export in it as well. Told by
     * what the start of a file reads as, not by its name: another export may
     * well have a watchlist.csv of its own. Looked at with limits of its own,
     * a file at a time: the export that is read keeps all of the import's.
     */
    private static boolean holdsLetterboxdToo(Map<String, String> files) {
        for (var file : files.entrySet()) {
            if (!LetterboxdZip.wants(file.getKey())) {
                continue;
            }
            try {
                if (!LetterboxdZip.parse(Map.of(file.getKey(), firstLines(file.getValue(), ROWS_LOOKED_AT)),
                        new ImportLimits()).rows().isEmpty()) {
                    return true;
                }
            } catch (ImportLimits.TooLarge e) {
                // Not a start anything of Letterboxd's has.
            }
        }
        return false;
    }

    private static String firstLines(String text, int lines) {
        int end = -1;
        for (int line = 0; line < lines; line++) {
            end = text.indexOf('\n', end + 1);
            if (end < 0) {
                return text;
            }
        }
        return text.substring(0, end + 1);
    }

    /**
     * @param fileName what the file was called, where the app knows it.
     *                 Letterboxd's watchlist.csv has exactly the columns of
     *                 its watched.csv, and the name is the only thing that
     *                 tells "want to watch" from "watched"
     */
    public static Parsed parse(String text, String fileName) {
        ImportLimits limits = new ImportLimits();
        try {
            return kept(read(text, fileName, limits), limits);
        } catch (ImportLimits.TooLarge e) {
            return tooLarge(false, e);
        }
    }

    /**
     * One file, picked alone or out of a ZIP, inside what its import may hold.
     *
     * @throws ImportLimits.TooLarge when it, or it and the files before it, hold more
     */
    static Parsed read(String text, String fileName, ImportLimits limits) {
        // Some editors and Windows tools write a byte-order mark, which would
        // otherwise hide the bracket or brace a JSON export starts with.
        if (text != null && text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        // Every export this reads is CSV except TV Time Out's, which is a
        // JSON array. A CSV header never starts with a bracket.
        if (text != null && text.stripLeading().startsWith("[")) {
            return TvTimeParser.parse(text, limits);
        }
        if (TodoMoviesParser.is(text)) {
            return TodoMoviesParser.parse(text, limits);
        }
        if (LetterboxdList.is(text)) {
            return LetterboxdList.parse(text, fileName == null ? null : listName(fileName), limits);
        }
        List<List<String>> csv = CsvReader.parse(text, limits);
        if (csv.isEmpty()) {
            return new Parsed(ImportSource.UNKNOWN, List.of(), List.of(Words.say("import.empty")));
        }

        // One CSV out of TV Time's export ZIP, picked on its own.
        Parsed tvTime = TvTimeExport.parseOne(csv, fileName, limits);
        if (tvTime != null) {
            return tvTime;
        }

        List<String> header = csv.getFirst();
        ImportSource source = detect(header);
        if (source == ImportSource.UNKNOWN) {
            return new Parsed(source, List.of(), List.of(
                    Words.say("import.columns_unknown", cut(String.join(", ", header), MAX_HEADER_SAID))));
        }

        Map<String, Integer> columns = index(header);
        String imdbList = imdbListName(source, columns, fileName);
        List<ImportRow> rows = new ArrayList<>();
        Lines problems = new Lines();

        for (int i = 1; i < csv.size(); i++) {
            List<String> row = csv.get(i);
            try {
                ImportRow parsed = switch (source) {
                    case WATCH_GURU -> watchGuru(columns, row);
                    case IMDB -> imdb(columns, row);
                    case LETTERBOXD -> letterboxd(columns, row);
                    case NETFLIX -> netflix(columns, row);
                    case TV_TIME, TODO_MOVIES, UNKNOWN -> null;
                };
                if (parsed != null) {
                    limits.keep(rows, wantsToWatch(source, columns, fileName) ? parsed.asWatchlist()
                            : imdbList != null ? parsed.asListEntry(imdbList) : parsed);
                }
            } catch (ImportLimits.TooLarge e) {
                throw e;
            } catch (RuntimeException e) {
                // One malformed line must not cost the user the other 400.
                // Reported rather than swallowed: a row that vanished quietly
                // is a row nobody knows to re-enter.
                problems.add(Words.say("import.line", String.valueOf(i + 1), e.getMessage()));
            }
        }
        List<String> notes = wantsToWatch(source, columns, fileName)
                ? List.of(Words.say("import.read_as_watchlist"))
                : imdbList != null
                ? List.of(Words.say("import.read_as_imdb_list", imdbList))
                : List.of();
        return new Parsed(source, rows, problems, notes);
    }

    /**
     * Whether every row of this file is something to watch rather than
     * something watched: Letterboxd's watchlist.csv or IMDb's WATCHLIST.csv.
     * Read as watched, either would mark hundreds of unseen films "watched
     * today".
     *
     * <p>By name, not by columns. Letterboxd's watchlist has exactly the
     * columns of its watched.csv, and IMDb's lists, watchlist and check-ins
     * share one layout -- a check-ins list is history, not a watchlist.
     */
    static boolean wantsToWatch(ImportSource source, Map<String, Integer> columns, String fileName) {
        return (source == ImportSource.LETTERBOXD || source == ImportSource.IMDB)
                && fileName != null
                && baseName(fileName).toLowerCase(Locale.ROOT).startsWith("watchlist");
    }

    /**
     * The list an IMDb list export goes to (#256), named after the file, or
     * null for a file that is not one. IMDb's custom lists, watchlist and
     * check-ins share one layout, with a Position column the ratings export
     * lacks; the watchlist goes to the Watchlist and check-ins stay history,
     * both told apart by name as in {@link #wantsToWatch}.
     */
    static String imdbListName(ImportSource source, Map<String, Integer> columns, String fileName) {
        if (source != ImportSource.IMDB || fileName == null || !columns.containsKey("position")) {
            return null;
        }
        String lower = baseName(fileName).toLowerCase(Locale.ROOT);
        if (lower.startsWith("watchlist") || lower.startsWith("check") || lower.startsWith("ratings")) {
            return null;
        }
        String name = listName(fileName);
        // A download named by IMDb's list id or a random id says nothing.
        return name.matches("(?i)ls\\d+|[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                ? Words.say("import.list_name.imdb") : name;
    }

    /** "Best of 2026" from "Best of 2026.csv" or "lists/best-of-2026.csv"; never blank. */
    static String listName(String fileName) {
        String base = baseName(fileName);
        int dot = base.lastIndexOf('.');
        String name = (dot > 0 ? base.substring(0, dot) : base).strip();
        return name.isEmpty() ? Words.say("import.list_name.imported") : name;
    }

    private static String baseName(String fileName) {
        int slash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        return fileName.substring(slash + 1);
    }

    static ImportSource detect(List<String> header) {
        List<String> lower = header.stream().map(h -> h.trim().toLowerCase(Locale.ROOT)).toList();

        if (lower.contains("letterboxd uri")) {
            return ImportSource.LETTERBOXD;
        }
        if (lower.contains("const") && lower.contains("title type")) {
            return ImportSource.IMDB;
        }
        // This app's own columns. Any of them is enough: the documented format
        // says only "title" is required, and demanding a second column means a
        // perfectly valid one-column export reads as an unknown file.
        if (lower.contains("watched_at") || lower.contains("imdb_id")
                || lower.contains("season") || lower.contains("episode")) {
            return ImportSource.WATCH_GURU;
        }
        // Netflix: a title and a date, with whatever else they have added.
        // Their export usually carries a "Profile Name" column too, so an
        // exact two-column test reads the real file as unrecognised.
        if (lower.contains("title") && lower.contains("date")) {
            return ImportSource.NETFLIX;
        }
        if (lower.contains("title")) {
            return ImportSource.WATCH_GURU;
        }
        return ImportSource.UNKNOWN;
    }

    private static ImportRow watchGuru(Map<String, Integer> columns, List<String> row) {
        String title = required(columns, row, "title");
        return new ImportRow(
                contentRef("wg",
                        title,
                        value(columns, row, "year"),
                        value(columns, row, "season"),
                        value(columns, row, "episode"),
                        value(columns, row, "watched_at")),
                title,
                integer(value(columns, row, "year")),
                blankToNull(value(columns, row, "imdb_id")),
                titleType(value(columns, row, "type")),
                integer(value(columns, row, "season")),
                integer(value(columns, row, "episode")),
                null,
                isoDate(value(columns, row, "watched_at")),
                decimal(value(columns, row, "rating")));
    }

    private static ImportRow imdb(Map<String, Integer> columns, List<String> row) {
        String constId = blankToNull(value(columns, row, "const"));
        String title = required(columns, row, "title");

        // An IMDb episode row names the episode and nothing else -- no series,
        // no numbers. Left with an unknown type it would match a film or a
        // series of the same name and import the wrong thing entirely, so it
        // is reported rather than guessed at.
        String titleType = value(columns, row, "title type");
        if (titleType != null && titleType.toLowerCase(Locale.ROOT).contains("episode")) {
            throw new IllegalArgumentException(Words.say("import.imdb_episode_row", title));
        }
        // "Date Rated" is when they rated it, not when they watched it. It is
        // the closest thing an IMDb export has, and the preview says so rather
        // than presenting it as a watch date the user gave us.
        LocalDate rated = isoDate(value(columns, row, "date rated"));
        return new ImportRow(
                constId != null ? "imdb:" + constId : contentRef("imdb", title, value(columns, row, "year")),
                title,
                integer(value(columns, row, "year")),
                constId,
                imdbTitleType(value(columns, row, "title type")),
                null,
                null,
                null,
                rated,
                decimal(value(columns, row, "your rating")));
    }

    private static ImportRow letterboxd(Map<String, Integer> columns, List<String> row) {
        String uri = blankToNull(value(columns, row, "letterboxd uri"));
        String title = required(columns, row, "name");
        // diary.csv has both Date (when the entry was made) and Watched Date;
        // watched.csv has only Date. The watch date wins where it exists.
        LocalDate watched = isoDate(value(columns, row, "watched date"));
        if (watched == null) {
            watched = isoDate(value(columns, row, "date"));
        }
        // The URI names the film, not the diary entry, so the date goes in
        // too: two rows for two viewings of the same film would otherwise
        // share a reference, and the second would be skipped as a duplicate.
        return new ImportRow(
                contentRef("letterboxd", uri, title, value(columns, row, "year"),
                        watched == null ? null : watched.toString()),
                title,
                integer(value(columns, row, "year")),
                null,
                // Letterboxd is films only, and saying so here is what keeps a
                // film called "Fargo" from matching the series.
                TitleType.MOVIE,
                null,
                null,
                null,
                watched,
                letterboxdRating(value(columns, row, "rating")));
    }

    private static ImportRow netflix(Map<String, Integer> columns, List<String> row) {
        String raw = required(columns, row, "title");
        LocalDate date = netflixDate(value(columns, row, "date"));

        // "Breaking Bad: Season 5: Ozymandias" -- series, season, episode name.
        // Netflix never gives an episode number, which is why matching one
        // means matching its name against the catalogue.
        //
        // The season segment is searched for rather than assumed to be the
        // second one: "Star Trek: Strange New Worlds: Season 1: Children of
        // the Comet" is a perfectly ordinary Netflix row, and taking part two
        // as the season reads the series name as a season number, finds none,
        // and quietly files an episode as a film.
        String[] parts = raw.split(":");
        int seasonAt = seasonSegment(parts);
        if (seasonAt > 0) {
            return new ImportRow(
                    "netflix:" + raw + "@" + date,
                    join(parts, 0, seasonAt),
                    null,
                    null,
                    TitleType.TV_SERIES,
                    seasonNumber(parts[seasonAt]),
                    null,
                    join(parts, seasonAt + 1, parts.length),
                    date,
                    null);
        }
        return new ImportRow(
                "netflix:" + raw + "@" + date,
                raw.trim(),
                null,
                null,
                null,
                null,
                null,
                null,
                date,
                null);
    }

    /**
     * Which segment is the season, or -1 when none of them is.
     *
     * <p>Neither the first nor the last: the first is the series and the last
     * is the episode, and a row with nothing either side of the season is not
     * an episode row. Searched from the right, because a series named after a
     * year -- "1923" -- would otherwise be read as its own season number.
     */
    static int seasonSegment(String[] parts) {
        for (int i = parts.length - 2; i >= 1; i--) {
            if (seasonNumber(parts[i]) != null) {
                return i;
            }
        }
        return -1;
    }

    private static String join(String[] parts, int from, int to) {
        return String.join(":", java.util.Arrays.copyOfRange(parts, from, to)).trim();
    }

    /** "Season 5", "Staffel 5", "Season 5 - Part 2" -- the digits are the answer. */
    static Integer seasonNumber(String segment) {
        if (segment == null) {
            return null;
        }
        var matcher = java.util.regex.Pattern.compile("(\\d+)").matcher(segment);
        return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
    }

    static Map<String, Integer> index(List<String> header) {
        Map<String, Integer> columns = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            columns.put(header.get(i).trim().toLowerCase(Locale.ROOT), i);
        }
        return columns;
    }

    static String value(Map<String, Integer> columns, List<String> row, String name) {
        Integer index = columns.get(name);
        if (index == null || index >= row.size()) {
            return null;
        }
        String raw = row.get(index);
        return raw == null ? null : unguarded(raw.trim());
    }

    /**
     * Undoes the spreadsheet guard of our own export (#329) and of other apps
     * that do the same: a quote in front of a value that starts like a
     * formula, so a film called "+1" comes back as "+1".
     */
    static String unguarded(String value) {
        if (value.length() > 1 && value.charAt(0) == '\'' && "=+-@\t\r".indexOf(value.charAt(1)) >= 0) {
            return value.substring(1);
        }
        return value;
    }

    private static String required(Map<String, Integer> columns, List<String> row, String name) {
        String value = blankToNull(value(columns, row, name));
        if (value == null) {
            throw new IllegalArgumentException(Words.say("import.no_column", name));
        }
        return value;
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    static Integer integer(String value) {
        String trimmed = blankToNull(value);
        if (trimmed == null) {
            return null;
        }
        try {
            return Integer.valueOf(trimmed);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static final int MAX_NUMBER_LENGTH = 40;

    private static BigDecimal decimal(String value) {
        String trimmed = blankToNull(value);
        // No rating is this long.
        if (trimmed == null || trimmed.length() > MAX_NUMBER_LENGTH) {
            return null;
        }
        try {
            return new BigDecimal(trimmed);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Letterboxd rates out of five, in halves. Everything here is out of ten. */
    private static BigDecimal letterboxdRating(String value) {
        BigDecimal stars = decimal(value);
        return stars == null ? null : stars.multiply(BigDecimal.valueOf(2));
    }

    /**
     * A date, or nothing, or a complaint.
     *
     * <p>An unreadable date is not a missing one. Collapsing "2024-99-99" to
     * null would make the row undated, and an undated row is imported as
     * watched today -- so a typo in a file silently becomes a viewing that
     * never happened. The row is reported instead.
     */
    private static LocalDate isoDate(String value) {
        String trimmed = blankToNull(value);
        if (trimmed == null) {
            return null;
        }
        LocalDate date;
        try {
            date = LocalDate.parse(trimmed.length() > 10 ? trimmed.substring(0, 10) : trimmed);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(Words.say("import.unreadable_date", trimmed));
        }
        return possible(date, trimmed);
    }

    /** Nobody saw a film before there were any. */
    private static final LocalDate FIRST_FILMS = LocalDate.of(1895, 1, 1);

    /**
     * A date somebody can have watched something on. One long before film, or
     * one still to come, is a slip in the file ("0204", "2204"), and is told
     * like a date that cannot be read rather than imported as it stands.
     *
     * @param wrote what the file has, for the line about it
     */
    private static LocalDate possible(LocalDate date, String wrote) {
        // Tomorrow as well: east of Greenwich it may have begun.
        if (date.isBefore(FIRST_FILMS) || date.isAfter(LocalDate.now(ZoneOffset.UTC).plusDays(1))) {
            throw new IllegalArgumentException(Words.say("import.impossible_date", wrote));
        }
        return date;
    }

    private static LocalDate netflixDate(String value) {
        String trimmed = blankToNull(value);
        if (trimmed == null) {
            return null;
        }
        LocalDate date;
        try {
            date = LocalDate.parse(trimmed, NETFLIX_DATE);
        } catch (RuntimeException notTheirFormat) {
            // Some exports come back ISO; anything else is reported, not
            // quietly turned into "watched today".
            return isoDate(trimmed);
        }
        return possible(date, trimmed);
    }

    private static TitleType titleType(String value) {
        String trimmed = blankToNull(value);
        if (trimmed == null) {
            return null;
        }
        return switch (trimmed.toLowerCase(Locale.ROOT)) {
            case "movie", "film" -> TitleType.MOVIE;
            case "series", "tv", "tv series", "show" -> TitleType.TV_SERIES;
            default -> null;
        };
    }

    private static TitleType imdbTitleType(String value) {
        String trimmed = blankToNull(value);
        if (trimmed == null) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.contains("series") || lower.contains("mini")) {
            return TitleType.TV_SERIES;
        }
        if (lower.contains("movie") || lower.contains("video") || lower.contains("short")) {
            return TitleType.MOVIE;
        }
        // "TV Episode" lands here on purpose: an IMDb episode row names the
        // episode, not the series, so treating it as either type would match
        // the wrong thing. The matcher reports it unmatched instead.
        return null;
    }
}

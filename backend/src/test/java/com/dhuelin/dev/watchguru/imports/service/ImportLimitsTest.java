package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.dhuelin.dev.watchguru.imports.service.ImportLimits.MAX_CELLS;
import static com.dhuelin.dev.watchguru.imports.service.ImportLimits.MAX_FILLED_CELLS;
import static com.dhuelin.dev.watchguru.imports.service.ImportLimits.MAX_JSON_TOKENS;
import static com.dhuelin.dev.watchguru.imports.service.ImportLimits.MAX_ROWS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An import has an end: in the rows and cells of its files, in what a row
 * carries, and in the lines a preview says. Each is held at its last value
 * that is read and its first that is not.
 */
class ImportLimitsTest {

    private static final String ROWS = "That file could not be read: it has more rows than an import reads (300,000).";
    private static final String ROWS_OF_A_ZIP =
            "That ZIP file could not be read: its files have more rows than an import reads (300,000).";

    private static byte[] zip(String... namesAndTexts) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < namesAndTexts.length; i += 2) {
            files.put(namesAndTexts[i], namesAndTexts[i + 1]);
        }
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                out.putNextEntry(new ZipEntry(file.getKey()));
                out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    // ------------------------------------------------------- rows and cells

    @Test
    @DisplayName("a file is read to its 300,000th row and no further")
    void rows() {
        assertThat(CsvReader.parse("a\n".repeat(MAX_ROWS))).hasSize(MAX_ROWS);

        assertThatThrownBy(() -> CsvReader.parse("a\n".repeat(MAX_ROWS + 1)))
                .isInstanceOf(ImportLimits.TooLarge.class)
                .hasMessage("more rows than an import reads (300,000)");
    }

    @Test
    @DisplayName("rows are counted over the files of one import, and a blank line is not a row")
    void rowsOfTheFilesTogether() {
        ImportLimits limits = new ImportLimits(3, 100, 100);

        assertThat(CsvReader.parse("a\n\n\nb\n", limits)).hasSize(2);
        assertThat(CsvReader.parse("\n,,\n \nc\n", limits)).hasSize(1);
        assertThatThrownBy(() -> CsvReader.parse("d", limits)).isInstanceOf(ImportLimits.TooLarge.class);
    }

    @Test
    @DisplayName("cells are counted in each file: all of them, and those that hold something")
    void cells() {
        // Six cells, three of them filled.
        assertThat(CsvReader.parse("a,,b\n,c,\n", new ImportLimits(10, 6, 3))).hasSize(2);

        assertThatThrownBy(() -> CsvReader.parse("a,,b\n,c,,\n", new ImportLimits(10, 6, 3)))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more cells than an import reads");
        assertThatThrownBy(() -> CsvReader.parse("a,,b\n,c,d\n", new ImportLimits(10, 6, 3)))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more cells than an import reads");
        // One row, and no line end to wait for.
        assertThatThrownBy(() -> CsvReader.parse("a,b,c,d", new ImportLimits(10, 3, 3)))
                .isInstanceOf(ImportLimits.TooLarge.class);

        // The next file of the import starts at nought, and a blank row holds nothing.
        ImportLimits limits = new ImportLimits(10, 3, 3);
        assertThat(CsvReader.parse("a,b,c\n", limits)).hasSize(1);
        assertThat(CsvReader.parse(",,\n , \nd,e,f\n", limits)).hasSize(1);
    }

    @Test
    @DisplayName("a file may have 5,000,000 cells, 2,000,000 of them filled")
    void cellsOfAFile() {
        assertThat(CsvReader.parse("a" + ",".repeat(MAX_CELLS - 1)).getFirst()).hasSize(MAX_CELLS);
        assertThatThrownBy(() -> CsvReader.parse("a" + ",".repeat(MAX_CELLS)))
                .isInstanceOf(ImportLimits.TooLarge.class);

        assertThat(CsvReader.parse("a,".repeat(MAX_FILLED_CELLS - 1) + "a").getFirst()).hasSize(MAX_FILLED_CELLS);
        assertThatThrownBy(() -> CsvReader.parse("a,".repeat(MAX_FILLED_CELLS) + "a"))
                .isInstanceOf(ImportLimits.TooLarge.class);
    }

    @Test
    @DisplayName("a history twice as long as the longest anybody described is read")
    void aLongHistory() {
        // TV Time's series file: 28 columns, half of them filled in a row.
        String row = "x,x,x,x,x,x,x,x,x,x,x,x,x,x,,,,,,,,,,,,,,\n";

        assertThat(CsvReader.parse(row.repeat(100_000))).hasSize(100_000);
    }

    // ------------------------------------------------- said in the preview

    @Test
    @DisplayName("a file of more rows is said in the preview, and one of exactly as many is read")
    void fileOfMoreRows() {
        String row = "A Film,1/2/20\n";

        ImportParser.Parsed read = ImportParser.parse("Title,Date\n" + row.repeat(MAX_ROWS - 1));
        assertThat(read.source()).isEqualTo(ImportSource.NETFLIX);
        assertThat(read.rows()).hasSize(MAX_ROWS - 1);
        assertThat(read.problems()).isEmpty();

        ImportParser.Parsed said = ImportParser.parse("Title,Date\n" + row.repeat(MAX_ROWS));
        assertThat(said.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS);
    }

    @Test
    @DisplayName("the files of a Letterboxd ZIP are counted together")
    void letterboxdZip() throws IOException {
        String header = "Date,Name,Year,Letterboxd URI\n";
        String diary = header + "2024-01-30,F,1996,u\n".repeat(200_000);
        String row = "2023-06-06,G,1997,v\n";

        ImportParser.Parsed read = ImportParser.parseZip(zip(
                "diary.csv", diary, "watched.csv", header + row.repeat(MAX_ROWS - 200_002)));
        assertThat(read.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(read.rows()).hasSize(200_001);
        assertThat(read.problems()).isEmpty();

        ImportParser.Parsed said = ImportParser.parseZip(zip(
                "diary.csv", diary, "watched.csv", header + row.repeat(MAX_ROWS - 200_001)));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS_OF_A_ZIP);
    }

    @Test
    @DisplayName("so are its lists")
    void letterboxdLists() throws IOException {
        String list = """
                Letterboxd list export v7
                Date,Name,Tags,URL,Description
                2024-12-30,Best,,https://boxd.it/list1,

                Position,Name,Year,URL,Description
                """;
        // Four rows above the films.
        String films = "1,Heat,1995,u,\n".repeat(MAX_ROWS / 2 - 4);

        ImportParser.Parsed read = ImportParser.parseZip(zip("lists/a.csv", list + films, "lists/b.csv", list + films));
        assertThat(read.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(read.rows()).hasSize(MAX_ROWS - 8);

        ImportParser.Parsed said = ImportParser.parseZip(zip(
                "lists/a.csv", list + films, "lists/b.csv", list + films + "1,Heat,1995,u,\n"));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS_OF_A_ZIP);
    }

    @Test
    @DisplayName("and the files of TV Time's export")
    void tvTimeZip() throws IOException {
        String series = "key,series_name,s_id,season_number,episode_number,ep_id\n"
                + "watch-episode-a-0,Final Space,332353,1,1,6218771\n".repeat(MAX_ROWS / 2 - 1);
        String seen = "episode_season_number,episode_number,tv_show_name\n" + "1,2,Final Space\n".repeat(MAX_ROWS / 2 - 1);

        ImportParser.Parsed read = ImportParser.parseZip(zip(
                "tracking-prod-records-v2.csv", series, "seen_episode_source.csv", seen));
        assertThat(read.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(read.rows()).hasSize(2);

        ImportParser.Parsed said = ImportParser.parseZip(zip(
                "tracking-prod-records-v2.csv", series, "seen_episode_source.csv", seen + "1,3,Final Space\n"));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS_OF_A_ZIP);
    }

    @Test
    @DisplayName("a JSON file is read up to 2,000,000 names, values and brackets")
    void json() {
        // Two brackets around it, two for each entry.
        ImportParser.Parsed read = ImportParser.parse("[" + "{},".repeat(MAX_JSON_TOKENS / 2 - 2) + "{}]");
        assertThat(read.problems()).singleElement().asString().startsWith("Unrecognised JSON.");

        // The same, and one value more.
        ImportParser.Parsed said = ImportParser.parse("[" + "{},".repeat(MAX_JSON_TOKENS / 2 - 1) + "1]");
        assertThat(said.problems())
                .containsExactly("That file could not be read: it has more in it than an import reads.");
    }

    @Test
    @DisplayName("a TodoMovies backup is read up to as much")
    void todoMovies() {
        // Eight names and brackets around the entries, two for each entry.
        String start = "{\"Movie\":[],\"Other\":[";

        ImportParser.Parsed read = ImportParser.parse(start + "{},".repeat(MAX_JSON_TOKENS / 2 - 5) + "{}]}");
        assertThat(read.source()).isEqualTo(ImportSource.TODO_MOVIES);
        assertThat(read.problems()).isEmpty();

        ImportParser.Parsed said = ImportParser.parse(start + "{},".repeat(MAX_JSON_TOKENS / 2 - 4) + "1]}");
        assertThat(said.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(said.problems())
                .containsExactly("That file could not be read: it has more in it than an import reads.");
    }

    @Test
    @DisplayName("what a JSON file comes to is counted like rows")
    void entries() {
        ImportParser.Parsed read = ImportParser.parse(tvTimeOut("Final Space", MAX_ROWS));
        assertThat(read.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(read.rows()).hasSize(MAX_ROWS);

        ImportParser.Parsed said = ImportParser.parse(tvTimeOut("Final Space", MAX_ROWS + 1));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems())
                .containsExactly("That file could not be read: it has more entries than an import reads (300,000).");
    }

    /** One series as TV Time Out wrote it, with that many watched episodes. */
    private static String tvTimeOut(String title, int episodes) {
        StringBuilder json = new StringBuilder("[{\"uuid\":\"u-1\",\"id\":{\"tvdb\":332353},\"title\":\"")
                .append(title).append("\",\"seasons\":[{\"number\":1,\"episodes\":[");
        for (int number = 1; number <= episodes; number++) {
            json.append(number == 1 ? "" : ",").append("{\"number\":").append(number).append(",\"is_watched\":true}");
        }
        return json.append("]}]}]").toString();
    }

    // -------------------------------------------------- what a row carries

    private static ImportRow row(String ref, String title, String imdbId, String episodeName) {
        return new ImportRow(ref, title, null, imdbId, TitleType.MOVIE, null, null, episodeName, null, null);
    }

    @Test
    @DisplayName("a name is cut at 512 characters, never through a pair, and an IMDb id of more than 16 is none")
    void whatARowCarries() {
        String name = "n".repeat(ImportRow.TEXT_MAX);
        assertThat(row("r", name, null, name)).satisfies(row -> {
            assertThat(row.titleText()).isEqualTo(name);
            assertThat(row.episodeName()).isEqualTo(name);
        });
        assertThat(row("r", name + "x", null, name + "x")).satisfies(row -> {
            assertThat(row.titleText()).isEqualTo(name);
            assertThat(row.episodeName()).isEqualTo(name);
        });
        // The 512th and 513th characters are one sign.
        assertThat(row("r", "n".repeat(ImportRow.TEXT_MAX - 1) + "😀", null, null).titleText())
                .isEqualTo("n".repeat(ImportRow.TEXT_MAX - 1));

        assertThat(row("r", "t", "tt" + "1".repeat(14), null).imdbId()).isEqualTo("tt11111111111111");
        assertThat(row("r", "t", "tt" + "1".repeat(15), null).imdbId()).isNull();
    }

    @Test
    @DisplayName("a series' name is cut in every row of its episodes")
    void aNameInEveryRow() {
        ImportParser.Parsed parsed = ImportParser.parse(tvTimeOut("n".repeat(600), 3));

        assertThat(parsed.rows()).hasSize(3)
                .allSatisfy(row -> assertThat(row.titleText()).isEqualTo("n".repeat(ImportRow.TEXT_MAX)));
    }

    @Test
    @DisplayName("a row under a reference longer than is kept is left out, and said first")
    void references() {
        String header = "Position,Const,Created,Description,Title,URL,Title Type,IMDb Rating,Year,Your Rating,Date Rated\n";
        // "imdb:" and 250 characters are 255.
        String kept = "c".repeat(ImportRow.REF_MAX - 5);
        String csv = header
                + "1," + kept + ",2021-03-04,,Kept,,Movie,9.5,2008,10,2021-03-04\n"
                + "2," + kept + "c,2021-03-04,,Left Out,,Movie,9.5,2008,10,2021-03-04\n"
                + "3,tt1,2021-03-04,,An Episode,,TV Episode,9.5,2008,10,2021-03-04\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.rows()).extracting(ImportRow::titleText).containsExactly("Kept");
        assertThat(parsed.rows().getFirst().sourceRef()).hasSize(ImportRow.REF_MAX);
        assertThat(parsed.problems()).hasSize(2);
        assertThat(parsed.problems().getFirst())
                .isEqualTo("1 row(s) carry a reference longer than an import keeps and were left out.");
    }

    @Test
    @DisplayName("a row of a list may carry its list's name in a reference of up to 1,024")
    void referencesOfAList() {
        ImportRow film = row("letterboxd:0123456789abcdef", "Heat", null, null);
        // Three characters in the reference for each of these.
        ImportRow listed = film.asListEntry("é".repeat(ImportRow.LIST_NAME_MAX));

        assertThat(listed.sourceRef().length()).isBetween(ImportRow.REF_MAX + 1, ImportRow.LIST_REF_MAX);
        assertThat(listed.hasRefThatIsKept()).isTrue();
        assertThat(row("list:" + "a".repeat(ImportRow.LIST_REF_MAX - 7) + ":r", "Heat", null, null).hasRefThatIsKept())
                .isTrue();
        assertThat(row("list:" + "a".repeat(ImportRow.LIST_REF_MAX - 6) + ":r", "Heat", null, null).hasRefThatIsKept())
                .isFalse();
        assertThat(row("r".repeat(ImportRow.REF_MAX), "Heat", null, null).hasRefThatIsKept()).isTrue();
        assertThat(row("r".repeat(ImportRow.REF_MAX + 1), "Heat", null, null).hasRefThatIsKept()).isFalse();
    }

    // ------------------------------------------------ the lines of a preview

    @Test
    @DisplayName("a preview says 50 lines and how many more there are, each of 600 characters at most")
    void lines() {
        String header = "Position,Const,Created,Description,Title,URL,Title Type,IMDb Rating,Year,Your Rating,Date Rated\n";
        String episode = ",2021-03-04,,%s,,TV Episode,9.5,2008,10,2021-03-04\n";
        String name = "n".repeat(700);

        ImportParser.Parsed fifty = ImportParser.parse(header + ("1,tt1" + episode.formatted("An Episode")).repeat(50));
        assertThat(fifty.problems()).hasSize(50).last().asString().startsWith("Line 51: ");

        ImportParser.Parsed more = ImportParser.parse(header
                + "1,tt1" + episode.formatted(name)
                + ("1,tt1" + episode.formatted("An Episode")).repeat(51));
        assertThat(more.problems()).hasSize(51);
        assertThat(more.problems().getFirst()).hasSize(ImportParser.MAX_LINE + 1)
                .startsWith("Line 2: \"nnn").endsWith("n…");
        assertThat(more.problems().get(49)).startsWith("Line 51: ");
        assertThat(more.problems().getLast()).isEqualTo("And 2 more like these.");

        // The 600th and 601st characters of the line are one sign: it is not cut through.
        String start = "Line 2: \"";
        String pair = "n".repeat(ImportParser.MAX_LINE - start.length() - 1) + "😀" + "n".repeat(100);
        assertThat(ImportParser.parse(header + "1,tt1" + episode.formatted(pair)).problems()).singleElement()
                .isEqualTo(start + "n".repeat(ImportParser.MAX_LINE - start.length() - 1) + "…");
    }

    @Test
    @DisplayName("a note is cut like a line")
    void notes() {
        String list = """
                Letterboxd list export v7
                Date,Name,Tags,URL,Description
                2024-12-30,%s,,https://boxd.it/list1,

                Position,Name,Year,URL,Description
                1,Heat,1995,https://boxd.it/f1,
                """.formatted("n".repeat(700));

        ImportParser.Parsed parsed = ImportParser.parse(list, "best.csv");

        assertThat(parsed.rows()).singleElement()
                .satisfies(row -> assertThat(row.listName()).isEqualTo("n".repeat(ImportRow.LIST_NAME_MAX)));
        assertThat(parsed.notes()).singleElement().asString()
                .hasSize(ImportParser.MAX_LINE + 1).startsWith("1 film(s) go to your list \"nnn").endsWith("n…");
    }

    @Test
    @DisplayName("a line that names a file's columns quotes 300 characters of them")
    void columnsSaid() {
        String header = Stream.iterate(1, n -> n + 1).limit(100).map(n -> "column " + n)
                .reduce((a, b) -> a + "," + b).orElseThrow();

        ImportParser.Parsed parsed = ImportParser.parse(header + "\n1\n");

        String columns = String.join(", ", header.split(","));
        assertThat(parsed.problems()).containsExactly("Unrecognised columns: "
                + columns.substring(0, ImportParser.MAX_HEADER_SAID) + "…. See docs/IMPORT.md for the formats this reads.");
    }

    // ------------------------------------------ files kept between batches

    private static ImportJobs.Job job(long user, int rows) {
        ImportRow row = row("r", "Heat", null, null);
        return new ImportJobs.Job(user,
                new ImportParser.Parsed(ImportSource.TV_TIME, Collections.nCopies(rows, row), List.of()), 0);
    }

    private static long kept(ImportJobs jobs, List<ImportJobs.Job> all) {
        return all.stream().filter(job -> jobs.find(job.userId(), job.continuation()).isPresent()).count();
    }

    @Test
    @DisplayName("the files kept between batches are bounded by their rows together")
    void filesKept() {
        ImportJobs jobs = new ImportJobs();
        List<ImportJobs.Job> longest = List.of(job(1, MAX_ROWS), job(2, MAX_ROWS), job(3, MAX_ROWS));

        jobs.keep(longest.get(0));
        jobs.keep(longest.get(1));
        assertThat(kept(jobs, longest)).isEqualTo(2);

        jobs.keep(longest.get(2));
        assertThat(kept(jobs, longest)).isEqualTo(2);
    }

    @Test
    @DisplayName("and a short file counts as 10,000 rows, so sixty are kept")
    void shortFilesKept() {
        ImportJobs jobs = new ImportJobs();
        List<ImportJobs.Job> files = Stream.iterate(1L, user -> user + 1).limit(61).map(user -> job(user, 5)).toList();

        files.subList(0, 60).forEach(jobs::keep);
        assertThat(kept(jobs, files)).isEqualTo(60);

        jobs.keep(files.get(60));
        assertThat(kept(jobs, files)).isEqualTo(60);
        assertThat(ImportJobs.weight(job(99, 10_001))).isEqualTo(10_001);
    }
}

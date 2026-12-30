package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An import has an end: in the rows and cells of its files, in the rows it
 * comes to and what they carry, in the lines a preview says, and in the files
 * kept between batches. Each is held at its last value that is read and its
 * first that is not, and the numbers are written out here, so that changing
 * one is something a person decides.
 */
class ImportLimitsTest {

    private static final String ROWS = "That file is too large to import: it has more than 150,000 rows.";
    private static final String ROWS_OF_A_ZIP = "That ZIP file is too large to import: its files have more than "
            + "%s rows. If it holds more than one export, import each on its own.";
    private static final String IMDB = "Position,Const,Created,Description,Title,URL,Title Type,IMDb Rating,Year,"
            + "Your Rating,Date Rated\n";
    private static final String LETTERBOXD = "Date,Name,Year,Letterboxd URI\n";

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

    /** Limits small enough to stand at; what is not named is far away. */
    private static ImportLimits rows(int rows) {
        return new ImportLimits(rows, 1_000, 1_000, 100_000);
    }

    private static ImportLimits cells(int cells, int filled) {
        return new ImportLimits(10, cells, filled, 100_000);
    }

    private static ImportLimits text(int text) {
        return new ImportLimits(10, 1_000, 1_000, text);
    }

    // ------------------------------------------------------- rows and cells

    @Test
    @DisplayName("a file is read to its 300,000th row and no further")
    void rows() {
        assertThat(CsvReader.parse("a\n".repeat(300_000))).hasSize(300_000);

        assertThatThrownBy(() -> CsvReader.parse("a\n".repeat(300_001)))
                .isInstanceOf(ImportLimits.TooLarge.class)
                .hasMessage("more than 300,000 rows");
    }

    @Test
    @DisplayName("rows are counted over the files of one import, and a blank line is not a row")
    void rowsOfTheFilesTogether() {
        ImportLimits limits = rows(3);

        assertThat(CsvReader.parse("a\n\n\nb\n", limits)).hasSize(2);
        assertThat(CsvReader.parse("\n,,\n \nc\n", limits)).hasSize(1);
        assertThatThrownBy(() -> CsvReader.parse("d", limits))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 3 rows");
    }

    @Test
    @DisplayName("cells are counted in each file: all of them, and those that hold something")
    void cells() {
        // Six cells, three of them filled.
        assertThat(CsvReader.parse("a,,b\n,c,\n", cells(6, 3))).hasSize(2);

        assertThatThrownBy(() -> CsvReader.parse("a,,b\n,c,,\n", cells(6, 3)))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 6 cells");
        assertThatThrownBy(() -> CsvReader.parse("a,,b\n,c,d\n", cells(6, 3)))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 3 filled cells");
        // One row, and no line end to wait for.
        assertThatThrownBy(() -> CsvReader.parse("a,b,c,d", cells(3, 3)))
                .isInstanceOf(ImportLimits.TooLarge.class);

        // The next file of the import starts at nought, and a blank row holds nothing.
        ImportLimits limits = cells(3, 3);
        assertThat(CsvReader.parse("a,b,c\n", limits)).hasSize(1);
        assertThat(CsvReader.parse(",,\n , \nd,e,f\n", limits)).hasSize(1);
    }

    @Test
    @DisplayName("a file may have 5,000,000 cells, 2,000,000 of them filled")
    void cellsOfAFile() {
        assertThat(CsvReader.parse("a" + ",".repeat(4_999_999)).getFirst()).hasSize(5_000_000);
        assertThatThrownBy(() -> CsvReader.parse("a" + ",".repeat(5_000_000)))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 5,000,000 cells");

        assertThat(CsvReader.parse("a,".repeat(1_999_999) + "a").getFirst()).hasSize(2_000_000);
        assertThatThrownBy(() -> CsvReader.parse("a,".repeat(2_000_000) + "a"))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 2,000,000 filled cells");
    }

    @Test
    @DisplayName("the longest history anybody described is read with every cell filled, and twice its lines half filled")
    void aLongHistory() {
        // TV Time's series file has 28 columns.
        String filled = "x,".repeat(27) + "x\n";
        String half = "x,".repeat(14) + ",".repeat(13) + "\n";

        assertThat(CsvReader.parse(filled.repeat(50_000))).hasSize(50_000);
        assertThat(CsvReader.parse(half.repeat(100_000))).hasSize(100_000);
    }

    // --------------------------------------------- the rows an import comes to

    /** So many lines, no two of them alike: the pattern with a number each. */
    private static String lines(String pattern, int count) {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < count; i++) {
            lines.append(pattern.replace("%d", Integer.toString(i)));
        }
        return lines.toString();
    }

    private static ImportRow row(String ref, String title, String imdbId, String episodeName) {
        return new ImportRow(ref, title, null, imdbId, TitleType.MOVIE, null, null, episodeName, null, null);
    }

    /** One series as TV Time Out wrote it, with that many watched episodes. */
    private static String tvTimeOut(String uuid, String title, int episodes) {
        StringBuilder json = new StringBuilder("[{\"uuid\":\"").append(uuid)
                .append("\",\"id\":{\"tvdb\":332353},\"title\":\"").append(title)
                .append("\",\"seasons\":[{\"number\":1,\"episodes\":[");
        for (int number = 1; number <= episodes; number++) {
            json.append(number == 1 ? "" : ",").append("{\"number\":").append(number).append(",\"is_watched\":true}");
        }
        return json.append("]}]}]").toString();
    }

    /** Two movies of a TodoMovies backup, each on two lists: six rows. */
    private static final String BACKUP = """
            {"MovieList":[{"ObjectID":"/MovieList/p1","Attrs":{"name":"A"}},
                          {"ObjectID":"/MovieList/p2","Attrs":{"name":"B"}}],
             "Movie":[{"Attrs":{"title":"Heat","tmdbID":949},
                       "Rels":{"lists":{"Items":["/MovieList/p1","/MovieList/p2"]}}},
                      {"Attrs":{"title":"Ronin","tmdbID":8195},
                       "Rels":{"lists":{"Items":["/MovieList/p1","/MovieList/p2"]}}}]}
            """;

    private static final String LIST = """
            Letterboxd list export v7
            Date,Name,Tags,URL,Description
            2024-12-30,%s,,https://boxd.it/list1,

            Position,Name,Year,URL,Description
            """;

    @Test
    @DisplayName("the rows an import comes to are counted as they are made, whatever they are made of")
    void rowsThatAreMade() {
        // A row for each movie and one for each list it is on.
        assertThat(TodoMoviesParser.parse(BACKUP, rows(6)).rows()).hasSize(6);
        assertThatThrownBy(() -> TodoMoviesParser.parse(BACKUP, rows(5)))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 5 rows");

        // A row for each episode.
        assertThat(TvTimeParser.parse(tvTimeOut("u-1", "Final Space", 3), rows(3)).rows()).hasSize(3);
        assertThatThrownBy(() -> TvTimeParser.parse(tvTimeOut("u-1", "Final Space", 4), rows(3)))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 3 rows");
    }

    @Test
    @DisplayName("a JSON file that comes to 150,000 rows is read, and one of more is said in the preview")
    void rowsOfAJsonFile() {
        ImportParser.Parsed read = ImportParser.parse(tvTimeOut("u-1", "Final Space", 150_000));
        assertThat(read.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(read.rows()).hasSize(150_000);

        ImportParser.Parsed said = ImportParser.parse(tvTimeOut("u-1", "Final Space", 150_001));
        assertThat(said.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS);
    }

    @Test
    @DisplayName("the rows of an import carry 30,000,000 characters in titles, names and ids, and no more")
    void whatTheRowsCarryTogether() {
        // The most a row carries, list rows aside: 255, 512, 512 and 16 characters.
        ImportRow full = row("r".repeat(255), "t".repeat(512), "tt" + "1".repeat(14), "e".repeat(512));
        assertThat(ImportLimits.carried(full)).isEqualTo(1_295);
        ImportLimits limits = new ImportLimits();
        List<ImportRow> rows = new ArrayList<>();

        // 23,166 of them carry 29,999,970.
        for (int i = 0; i < 23_166; i++) {
            limits.keep(rows, full);
        }
        limits.keep(rows, row("r".repeat(26), "Heat", null, null));
        assertThat(rows).hasSize(23_167);

        assertThatThrownBy(() -> limits.keep(rows, row("r", "", null, null)))
                .isInstanceOf(ImportLimits.TooLarge.class)
                .hasMessage("more than 30,000,000 characters of titles and ids");
        assertThat(rows).hasSize(23_167);
    }

    @Test
    @DisplayName("every reader counts what each of its rows carries, and none takes the end of an import for a line it could not read")
    void everyReaderCounts() {
        String netflix = "Title,Date\nA Film,1/2/20\n";
        // A film watched and one not, a series with an episode watched and one with none.
        String out = """
                [{"uuid":"m-1","id":{"tvdb":1},"title":"Heat","is_watched":true},
                 {"uuid":"m-2","id":{"tvdb":2},"title":"Ronin","is_watched":false},
                 {"uuid":"s-1","id":{"tvdb":3},"title":"Final Space",
                  "seasons":[{"number":1,"episodes":[{"number":1,"is_watched":true}]}]},
                 {"uuid":"s-2","id":{"tvdb":4},"title":"Dark",
                  "seasons":[{"number":1,"episodes":[{"number":1,"is_watched":false}]}]}]
                """;
        // A movie watched and one not, each on a list.
        String backup = BACKUP.replace("\"title\":\"Heat\",", "\"title\":\"Heat\",\"isWatched\":1,");
        String list = LIST.formatted("Best") + "1,Heat,1995,https://boxd.it/f1,\n";
        String films = "key,type,entity_type,uuid,movie_name,release_date,rewatch_count,watch_date\n"
                + "watch-x,watch,movie,3f2a,Heat,1995-12-15,0,1.632318507e+15\n"
                + "follow-y,follow,movie,77aa,Ronin,1998-09-25,,\n";
        String series = "key,series_name,s_id,season_number,episode_number,ep_id\n"
                + "watch-episode-a-0,Final Space,332353,1,1,6218771\n";
        int[] rowsOfEach = {1, 4, 6, 1, 2, 1};

        String[][] files = {{netflix, null}, {out, null}, {backup, null}, {list, null},
                {films, "tracking-prod-records.csv"}, {series, "tracking-prod-records-v2.csv"}};
        for (int i = 0; i < files.length; i++) {
            String file = files[i][0];
            String name = files[i][1];
            List<ImportRow> rows = ImportParser.read(file, name, text(100_000)).rows();
            assertThat(rows).as(file).hasSize(rowsOfEach[i]);
            int carried = rows.stream().mapToInt(ImportLimits::carried).sum();

            assertThat(ImportParser.read(file, name, text(carried)).rows()).hasSize(rowsOfEach[i]);
            assertThatThrownBy(() -> ImportParser.read(file, name, text(carried - 1)))
                    .as(file).isInstanceOf(ImportLimits.TooLarge.class);
        }
    }

    @Test
    @DisplayName("a file whose rows carry more is said in the preview")
    void fileWhoseRowsCarryMore() {
        // Each row carries the series' name and its own reference: about 535 characters.
        assertThat(ImportParser.parse(tvTimeOut("u-1", "n".repeat(512), 55_000)).rows()).hasSize(55_000);

        ImportParser.Parsed said = ImportParser.parse(tvTimeOut("u-1", "n".repeat(512), 57_000));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(
                "That file is too large to import: it has more than 30,000,000 characters of titles and ids.");
    }

    // ------------------------------------------------- said in the preview

    @Test
    @DisplayName("an import comes to 150,000 rows at the most: a file of more is said in the preview")
    void fileOfMoreRows() {
        ImportParser.Parsed read = ImportParser.parse("Title,Date\n" + lines("Film %d,1/2/20\n", 150_000));
        assertThat(read.source()).isEqualTo(ImportSource.NETFLIX);
        assertThat(read.rows()).hasSize(150_000);
        assertThat(read.problems()).isEmpty();

        // One of them there twice counts once.
        assertThat(ImportParser.parse("Title,Date\n" + lines("Film %d,1/2/20\n", 150_000) + "Film 7,1/2/20\n").rows())
                .isEqualTo(read.rows());

        ImportParser.Parsed said = ImportParser.parse("Title,Date\n" + lines("Film %d,1/2/20\n", 150_001));
        assertThat(said.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS);
    }

    @Test
    @DisplayName("the files of one import may have 300,000 rows together, as an export says a thing in more than one file")
    void letterboxdZip() throws IOException {
        String diary = LETTERBOXD + lines("2024-01-30,F%d,1996,u\n", 100_000);
        // The same film in every row: one row of the import.
        String row = "2023-06-06,G,1997,v\n";

        ImportParser.Parsed read = ImportParser.parseZip(zip(
                "diary.csv", diary, "watched.csv", LETTERBOXD + row.repeat(199_998)));
        assertThat(read.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(read.rows()).hasSize(100_001);
        assertThat(read.problems()).isEmpty();

        ImportParser.Parsed said = ImportParser.parseZip(zip(
                "diary.csv", diary, "watched.csv", LETTERBOXD + row.repeat(199_999)));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS_OF_A_ZIP.formatted("300,000"));
    }

    @Test
    @DisplayName("and what the files of a ZIP come to together is 150,000 rows at the most")
    void letterboxdLists() throws IOException {
        String list = LIST.formatted("Best");
        String films = lines("1,Heat %d,1995,u,\n", 75_000);
        String others = lines("1,Ronin %d,1998,v,\n", 75_000);

        ImportParser.Parsed read = ImportParser.parseZip(zip("lists/a.csv", list + films, "lists/b.csv", list + others));
        assertThat(read.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(read.rows()).hasSize(150_000);

        ImportParser.Parsed said = ImportParser.parseZip(zip(
                "lists/a.csv", list + films, "lists/b.csv", list + others + "1,Heat,1995,u,\n"));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS_OF_A_ZIP.formatted("150,000"));
    }

    @Test
    @DisplayName("the files of TV Time's export are counted together too")
    void tvTimeZip() throws IOException {
        String series = "key,series_name,s_id,season_number,episode_number,ep_id\n"
                + "watch-episode-a-0,Final Space,332353,1,1,6218771\n".repeat(149_999);
        String seen = "episode_season_number,episode_number,tv_show_name\n" + "1,2,Final Space\n".repeat(149_999);

        ImportParser.Parsed read = ImportParser.parseZip(zip(
                "tracking-prod-records-v2.csv", series, "seen_episode_source.csv", seen));
        assertThat(read.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(read.rows()).hasSize(2);

        ImportParser.Parsed said = ImportParser.parseZip(zip(
                "tracking-prod-records-v2.csv", series, "seen_episode_source.csv", seen + "1,3,Final Space\n"));
        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(ROWS_OF_A_ZIP.formatted("300,000"));
    }

    @Test
    @DisplayName("one file of a ZIP with more cells is said as that, without advice that does not fit")
    void cellsOfAFileInAZip() throws IOException {
        ImportParser.Parsed said = ImportParser.parseZip(zip("diary.csv", LETTERBOXD + "a,".repeat(2_000_000) + "a\n"));

        assertThat(said.rows()).isEmpty();
        assertThat(said.problems()).containsExactly(
                "That ZIP file is too large to import: one of its files has more than 2,000,000 filled cells.");
    }

    @Test
    @DisplayName("a second export in a ZIP is not read, and not counted: the first keeps all of the import's rows")
    void aSecondExportIsNotCounted() throws IOException {
        String series = "key,series_name,s_id,season_number,episode_number,ep_id\n"
                + "watch-episode-a-0,Final Space,332353,1,1,6218771\n".repeat(200_000);
        String diary = LETTERBOXD + "2024-01-30,F,1996,u\n".repeat(200_000);

        ImportParser.Parsed read = ImportParser.parseZip(zip("tracking-prod-records-v2.csv", series, "diary.csv", diary));

        assertThat(read.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(read.rows()).hasSize(1);
        assertThat(read.problems()).containsExactly(
                "This ZIP holds a Letterboxd export too, which was not read. Import that one on its own.");
    }

    @Test
    @DisplayName("a second export is told by what the first 1,000 lines of a file read as, not by the file's name")
    void aSecondExportByItsContent() throws IOException {
        String series = "key,series_name,s_id,season_number,episode_number,ep_id\n"
                + "watch-episode-a-0,Final Space,332353,1,1,6218771\n";
        String second = "This ZIP holds a Letterboxd export too, which was not read. Import that one on its own.";
        String unnamed = "2024-01-30,,1996,u\n";
        String film = "2024-01-30,Heat,1995,u\n";

        // A file of another export that only has the name of one of Letterboxd's.
        assertThat(ImportParser.parseZip(zip("tracking-prod-records-v2.csv", series,
                "watchlist.csv", "show_id,added_at\n" + "1,2024-01-30\n".repeat(5_000))).problems()).isEmpty();

        // Letterboxd's, with a film in its 1,000th line, and with its first film in the line after.
        assertThat(ImportParser.parseZip(zip("tracking-prod-records-v2.csv", series,
                "diary.csv", LETTERBOXD + unnamed.repeat(998) + film)).problems()).containsExactly(second);
        assertThat(ImportParser.parseZip(zip("tracking-prod-records-v2.csv", series,
                "diary.csv", LETTERBOXD + unnamed.repeat(999) + film)).problems()).isEmpty();

        // A file under one of Letterboxd's names that is nothing an import reads.
        assertThat(ImportParser.parseZip(zip("tracking-prod-records-v2.csv", series,
                "watchlist.csv", "a,".repeat(2_000_000) + "a\n")).problems()).isEmpty();

        // Found in whichever file has it.
        assertThat(ImportParser.parseZip(zip("tracking-prod-records-v2.csv", series,
                "watchlist.csv", "show_id,added_at\n1,2024-01-30\n",
                "lists/best.csv", LIST.formatted("Best") + "1,Heat,1995,https://boxd.it/f1,\n")).problems())
                .containsExactly(second);
    }

    @Test
    @DisplayName("how many films go where is said with the thousands apart")
    void countsOfFilms() throws IOException {
        String films = "2024-01-30,Heat,1995,https://boxd.it/f%d\n";
        String listed = "%d,Heat,1995,https://boxd.it/f%d,\n";
        StringBuilder watchlist = new StringBuilder(LETTERBOXD);
        StringBuilder list = new StringBuilder(LIST.formatted("Best"));
        for (int i = 1; i <= 1_000; i++) {
            watchlist.append(films.formatted(i));
            list.append(listed.formatted(i, i));
        }

        assertThat(ImportParser.parseZip(zip("watchlist.csv", watchlist.toString(), "lists/best.csv",
                list.toString())).notes()).contains(
                "1,000 films from your Letterboxd watchlist go to your Watchlist.",
                "1,000 films from 1 Letterboxd list go to a list of the same name.");
        assertThat(ImportParser.parse(list.toString()).notes())
                .containsExactly("1,000 films go to your list \"Best\" and none is marked watched.");
    }

    @Test
    @DisplayName("the lines TV Time's export counted are said in a ZIP that holds a second export too")
    void linesOfTvTimeBesideASecondExport() throws IOException {
        String unnumbered = "watch-episode-a-0,Final Space,332353,,,6218771\n";

        ImportParser.Parsed parsed = ImportParser.parseZip(zip(
                "tracking-prod-records-v2.csv",
                "key,series_name,s_id,season_number,episode_number,ep_id\n" + unnumbered.repeat(25),
                "diary.csv", LETTERBOXD + "2024-01-30,Heat,1995,u\n"));

        assertThat(parsed.problems()).hasSize(22);
        assertThat(parsed.problems().get(20))
                .isEqualTo("This ZIP holds a Letterboxd export too, which was not read. Import that one on its own.");
        assertThat(parsed.problems().getLast()).isEqualTo("And 5 more like these.");
    }

    @Test
    @DisplayName("a JSON file is read up to 2,000,000 names, values and brackets")
    void json() {
        // Two brackets around it, two for each entry.
        ImportParser.Parsed read = ImportParser.parse("[" + "{},".repeat(999_998) + "{}]");
        assertThat(read.problems()).singleElement().asString().startsWith("Unrecognised JSON.");

        // The same, and one value more.
        ImportParser.Parsed said = ImportParser.parse("[" + "{},".repeat(999_999) + "1]");
        assertThat(said.problems()).containsExactly("That file is too large to import.");
    }

    @Test
    @DisplayName("a TodoMovies backup is read up to as much")
    void todoMovies() {
        // Eight names and brackets around the entries, two for each entry.
        String start = "{\"Movie\":[],\"Other\":[";

        ImportParser.Parsed read = ImportParser.parse(start + "{},".repeat(999_995) + "{}]}");
        assertThat(read.source()).isEqualTo(ImportSource.TODO_MOVIES);
        assertThat(read.problems()).isEmpty();

        ImportParser.Parsed said = ImportParser.parse(start + "{},".repeat(999_996) + "1]}");
        assertThat(said.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(said.problems()).containsExactly("That file is too large to import.");
    }

    // -------------------------------------------------- what a row carries

    @Test
    @DisplayName("a name is cut at 512 characters, never through a pair, and an IMDb id of more than 16 is none")
    void whatARowCarries() {
        String name = "n".repeat(512);
        assertThat(row("r", name, null, name)).satisfies(row -> {
            assertThat(row.titleText()).isEqualTo(name);
            assertThat(row.episodeName()).isEqualTo(name);
        });
        assertThat(row("r", name + "x", null, name + "x")).satisfies(row -> {
            assertThat(row.titleText()).isEqualTo(name);
            assertThat(row.episodeName()).isEqualTo(name);
        });
        // The 512th and 513th characters are one sign.
        assertThat(row("r", "n".repeat(511) + "😀", null, null).titleText()).isEqualTo("n".repeat(511));

        assertThat(row("r", "t", "tt" + "1".repeat(14), null).imdbId()).isEqualTo("tt11111111111111");
        assertThat(row("r", "t", "tt" + "1".repeat(15), null).imdbId()).isNull();
    }

    @Test
    @DisplayName("a series' name is cut once, and the rows of its episodes hold the one text")
    void aNameInEveryRow() {
        String name = "n".repeat(600);

        List<ImportRow> out = ImportParser.parse(tvTimeOut("u-1", name, 3)).rows();
        assertThat(out).hasSize(3).allSatisfy(row -> assertThat(row.titleText()).isEqualTo("n".repeat(512)));
        assertThat(out).allSatisfy(row -> assertThat(row.titleText()).isSameAs(out.getFirst().titleText()));

        List<ImportRow> export = ImportParser.parse("key,series_name,s_id,season_number,episode_number,ep_id\n"
                + "watch-episode-a-0," + name + ",332353,1,1,6218771\n"
                + "watch-episode-b-0," + name + ",332353,1,2,6218772\n", "tracking-prod-records-v2.csv").rows();
        assertThat(export).hasSize(2).allSatisfy(row -> assertThat(row.titleText()).isEqualTo("n".repeat(512)));
        assertThat(export.getLast().titleText()).isSameAs(export.getFirst().titleText());
    }

    @Test
    @DisplayName("an entry of TV Time Out is known by a uuid of up to 64 characters")
    void uuid() {
        assertThat(ImportParser.parse(tvTimeOut("u".repeat(64), "Final Space", 1)).rows()).hasSize(1);

        ImportParser.Parsed longer = ImportParser.parse(tvTimeOut("u".repeat(65), "Final Space", 1));
        assertThat(longer.rows()).isEmpty();
        assertThat(longer.problems()).containsExactly("Entry 1: \"uuid\" is longer than 64 characters");

        // A film's too.
        String film = "[{\"uuid\":\"%s\",\"id\":{\"tvdb\":1},\"title\":\"Heat\",\"is_watched\":true}]";
        assertThat(ImportParser.parse(film.formatted("u".repeat(64))).rows()).hasSize(1);
        assertThat(ImportParser.parse(film.formatted("u".repeat(65))).problems())
                .containsExactly("Entry 1: \"uuid\" is longer than 64 characters");
    }

    @Test
    @DisplayName("a row under an id longer than the 255 that are kept is left out, and said first")
    void references() {
        // "imdb:" and 250 characters are 255.
        String kept = "c".repeat(250);
        String csv = IMDB
                + "1," + kept + ",2021-03-04,,Kept,,Movie,9.5,2008,10,2021-03-04\n"
                + "2," + kept + "c,2021-03-04,,Left Out,,Movie,9.5,2008,10,2021-03-04\n"
                + "3,tt1,2021-03-04,,An Episode,,TV Episode,9.5,2008,10,2021-03-04\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.rows()).extracting(ImportRow::titleText).containsExactly("Kept");
        assertThat(parsed.rows().getFirst().sourceRef()).hasSize(255);
        assertThat(parsed.problems()).hasSize(2);
        assertThat(parsed.problems().getFirst())
                .isEqualTo("1 row has a list name or an id too long to import and is left out.");
    }

    @Test
    @DisplayName("and so is a row of a ZIP")
    void referencesInAZip() throws IOException {
        // "tvtime:movie:" and 242 characters are 255.
        String films = "key,type,entity_type,uuid,movie_name,release_date,rewatch_count,watch_date\n"
                + "watch-a,watch,movie," + "a".repeat(242) + ",Heat,1995-12-15,0,1.632318507e+15\n"
                + "watch-b,watch,movie," + "b".repeat(243) + ",Ronin,1998-09-25,0,1.632318507e+15\n";

        ImportParser.Parsed parsed = ImportParser.parseZip(zip("tracking-prod-records.csv", films));

        assertThat(parsed.rows()).extracting(ImportRow::titleText).containsExactly("Heat");
        assertThat(parsed.problems())
                .containsExactly("1 row has a list name or an id too long to import and is left out.");
    }

    @Test
    @DisplayName("a row of a list carries its list's name, and the longest name there is fits: 1,461 characters")
    void referencesOfAList() {
        ImportRow film = row("r".repeat(255), "Heat", null, null);
        // A sign of two characters is twelve in a reference, and a list's name has a hundred signs.
        ImportRow listed = film.asListEntry("😀".repeat(101));

        assertThat(listed.listName()).isEqualTo("😀".repeat(100));
        assertThat(listed.sourceRef()).hasSize(1_461);
        assertThat(listed.hasRefThatIsKept()).isTrue();
        assertThat(row("list:" + "a".repeat(1_454) + ":r", "Heat", null, null).hasRefThatIsKept()).isTrue();
        assertThat(row("list:" + "a".repeat(1_455) + ":r", "Heat", null, null).hasRefThatIsKept()).isFalse();
        assertThat(row("r".repeat(255), "Heat", null, null).hasRefThatIsKept()).isTrue();
        assertThat(row("r".repeat(256), "Heat", null, null).hasRefThatIsKept()).isFalse();
    }

    // ------------------------------------------------ the lines of a preview

    private static final String EPISODE = "1,tt1,2021-03-04,,%s,,TV Episode,9.5,2008,10,2021-03-04\n";

    @Test
    @DisplayName("a preview says 50 lines and how many more there are, each of 600 characters at most")
    void lines() {
        ImportParser.Parsed fifty = ImportParser.parse(IMDB + EPISODE.formatted("An Episode").repeat(50));
        assertThat(fifty.problems()).hasSize(50).last().asString().startsWith("Line 51: ");

        ImportParser.Parsed more = ImportParser.parse(IMDB
                + EPISODE.formatted("n".repeat(700)) + EPISODE.formatted("An Episode").repeat(51));
        assertThat(more.problems()).hasSize(51);
        assertThat(more.problems().getFirst()).hasSize(601).startsWith("Line 2: \"nnn").endsWith("n…");
        assertThat(more.problems().get(49)).startsWith("Line 51: ");
        assertThat(more.problems().getLast()).isEqualTo("And 2 more like these.");

        assertThat(ImportParser.parse(IMDB + EPISODE.formatted("An Episode").repeat(51)).problems())
                .hasSize(51).last().isEqualTo("And 1 more like this.");
        assertThat(ImportParser.parse(IMDB + EPISODE.formatted("An Episode").repeat(1_250)).problems())
                .hasSize(51).last().isEqualTo("And 1,200 more like these.");

        // A reader holds its lines to that while it collects them, not only the preview at the end.
        ImportParser.Parsed collected = ImportParser.read(IMDB
                + EPISODE.formatted("n".repeat(700)) + EPISODE.formatted("An Episode").repeat(51), null, new ImportLimits());
        assertThat(collected.problems()).hasSize(50).first().asString().hasSize(601);
        assertThat(collected.unsaid()).isEqualTo(2);

        // The 600th and 601st characters of the line are one sign: it is not cut through.
        String start = "Line 2: \"";
        String pair = "n".repeat(600 - start.length() - 1) + "😀" + "n".repeat(100);
        assertThat(ImportParser.parse(IMDB + EPISODE.formatted(pair)).problems()).singleElement()
                .isEqualTo(start + "n".repeat(600 - start.length() - 1) + "…");
    }

    @Test
    @DisplayName("the lines of the files of a ZIP are 50 together, and the count is of all that were left")
    void linesOfAZip() throws IOException {
        String unnamed = "2024-01-30,,1996,u\n";

        ImportParser.Parsed some = ImportParser.parseZip(zip(
                "diary.csv", LETTERBOXD + unnamed.repeat(30), "watched.csv", LETTERBOXD + unnamed.repeat(30)));
        assertThat(some.problems()).hasSize(51);
        assertThat(some.problems().getFirst()).startsWith("diary.csv: Line 2: ");
        assertThat(some.problems().get(49)).startsWith("watched.csv: Line 21: ");
        assertThat(some.problems().getLast()).isEqualTo("And 10 more like these.");

        String list = LIST.formatted("Best") + "1,,1995,u,\n".repeat(60);
        ImportParser.Parsed many = ImportParser.parseZip(zip(
                "diary.csv", LETTERBOXD + unnamed.repeat(60), "watched.csv", LETTERBOXD + unnamed.repeat(60),
                "lists/best.csv", list));
        assertThat(many.problems()).hasSize(51).last().isEqualTo("And 130 more like these.");
    }

    @Test
    @DisplayName("TV Time's export lists 20 rows it could not read, and the count comes in the same words")
    void linesOfTvTime() {
        String unnumbered = "watch-episode-a-0,Final Space,332353,,,6218771\n";

        ImportParser.Parsed parsed = ImportParser.parse("key,series_name,s_id,season_number,episode_number,ep_id\n"
                + unnumbered.repeat(1_020), "tracking-prod-records-v2.csv");

        assertThat(parsed.problems()).hasSize(21).last().isEqualTo("And 1,000 more like these.");
    }

    @Test
    @DisplayName("a line names a list by the first 80 characters of its name")
    void aListInALine() {
        String list = LIST.formatted("n".repeat(100)) + "1,,1995,https://boxd.it/f1,\n1,Heat,1995,https://boxd.it/f2,\n";

        ImportParser.Parsed parsed = ImportParser.parse(list, "best.csv");

        assertThat(parsed.rows()).singleElement()
                .satisfies(row -> assertThat(row.listName()).isEqualTo("n".repeat(100)));
        assertThat(parsed.problems()).singleElement().asString().startsWith("n".repeat(80) + "…, line ");
        assertThat(parsed.notes()).containsExactly(
                "1 film goes to your list \"" + "n".repeat(80) + "…\" and is not marked watched.");
    }

    @Test
    @DisplayName("whatever a reader says, a preview carries 50 lines and 20 notes of 600 characters, and how many more")
    void whatAPreviewCarries() {
        List<String> sixty = Stream.iterate(1, n -> n + 1).limit(60).map(n -> "Said " + n).toList();

        ImportParser.Parsed kept = ImportParser.kept(
                new ImportParser.Parsed(ImportSource.NETFLIX, List.of(), sixty, sixty, 5), new ImportLimits());
        assertThat(kept.problems()).hasSize(51).startsWith("Said 1").endsWith("Said 50", "And 15 more like these.");
        assertThat(kept.notes()).hasSize(21).startsWith("Said 1").endsWith("Said 20", "And 40 more like these.");
        assertThat(kept.unsaid()).isZero();

        ImportParser.Parsed fits = ImportParser.kept(new ImportParser.Parsed(ImportSource.NETFLIX, List.of(),
                sixty.subList(0, 50), sixty.subList(0, 20)), new ImportLimits());
        assertThat(fits.problems()).hasSize(50);
        assertThat(fits.notes()).hasSize(20);

        ImportParser.Parsed longer = ImportParser.kept(new ImportParser.Parsed(ImportSource.NETFLIX, List.of(),
                List.of("n".repeat(601)), List.of("n".repeat(601))), new ImportLimits());
        assertThat(longer.problems()).containsExactly("n".repeat(600) + "…");
        assertThat(longer.notes()).containsExactly("n".repeat(600) + "…");
    }

    @Test
    @DisplayName("and its rows are counted once more, so that no reader is outside the limits")
    void whatAPreviewCarriesInRows() {
        ImportRow film = row("r", "Heat", null, null);
        List<ImportRow> films = IntStream.rangeClosed(0, 150_000)
                .mapToObj(i -> row("r" + i, "Heat", null, null)).toList();

        assertThat(ImportParser.kept(new ImportParser.Parsed(ImportSource.NETFLIX,
                films.subList(0, 150_000), List.of()), new ImportLimits()).rows()).hasSize(150_000);
        assertThatThrownBy(() -> ImportParser.kept(new ImportParser.Parsed(ImportSource.NETFLIX,
                films, List.of()), new ImportLimits()))
                .isInstanceOf(ImportLimits.TooLarge.class).hasMessage("more than 150,000 rows");

        // One a reader left out, and one it did not count.
        ImportLimits limits = new ImportLimits();
        limits.keep(new ArrayList<>(), row("r".repeat(256), "Left Out", null, null));
        ImportParser.Parsed kept = ImportParser.kept(new ImportParser.Parsed(ImportSource.NETFLIX,
                List.of(film, row("r".repeat(256), "Not Counted", null, null)), List.of("Line 2: unreadable")), limits);
        assertThat(kept.rows()).containsExactly(film);
        assertThat(kept.problems()).containsExactly(
                "2 rows have a list name or an id too long to import and are left out.", "Line 2: unreadable");
    }

    @Test
    @DisplayName("a line that names a file's columns quotes 300 characters of them")
    void columnsSaid() {
        String header = Stream.iterate(1, n -> n + 1).limit(100).map(n -> "column " + n)
                .reduce((a, b) -> a + "," + b).orElseThrow();

        ImportParser.Parsed parsed = ImportParser.parse(header + "\n1\n");

        String columns = String.join(", ", header.split(","));
        assertThat(parsed.problems()).containsExactly("Unrecognised columns: "
                + columns.substring(0, 300) + "….");
    }

    // ------------------------------------------ files kept between batches

    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-12-27T12:00:00Z");

        void move(Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private final MovableClock clock = new MovableClock();
    private final ImportJobs jobs = new ImportJobs(clock);

    /** A file of that many rows, each carrying that many characters. */
    private static ImportJobs.Job job(long user, int rows, int carried) {
        ImportRow row = row("r".repeat(carried - 4), "Heat", null, null);
        return new ImportJobs.Job(user,
                new ImportParser.Parsed(ImportSource.TV_TIME, Collections.nCopies(rows, row), List.of()), 0);
    }

    private boolean kept(ImportJobs.Job job) {
        return jobs.find(job.userId(), job.continuation()).isPresent();
    }

    @Test
    @DisplayName("a kept file weighs 400 bytes a row and two a character its rows carry, and 256 KB at the least")
    void weightOfAFile() {
        assertThat(job(1, 1_000, 60).weight()).isEqualTo(520_000);
        assertThat(job(1, 3, 60).weight()).isEqualTo(262_144);
        // As much as an import comes to: all the kept files together may weigh this.
        assertThat(job(1, 150_000, 200).weight()).isEqualTo(120_000_000).isEqualTo(ImportJobs.MAX_WEIGHT);
    }

    @Test
    @DisplayName("the file that comes in is kept, and the one nobody asked about for the longest makes room")
    void theNewcomerIsKept() {
        // 57.4 million each: two are kept together, three are not.
        ImportJobs.Job first = job(1, 140_000, 5);
        ImportJobs.Job second = job(2, 140_000, 5);
        ImportJobs.Job third = job(3, 140_000, 5);
        jobs.keep(first);
        jobs.keep(second);
        assertThat(jobs.size()).isEqualTo(2);
        assertThat(jobs.weight()).isEqualTo(114_800_000);

        // Files that weigh exactly the most together are kept together.
        ImportJobs exact = new ImportJobs(clock);
        exact.keep(job(1, 75_000, 200));
        exact.keep(job(2, 75_000, 200));
        assertThat(exact.size()).isEqualTo(2);
        assertThat(exact.weight()).isEqualTo(120_000_000);

        // Asked about: now it is the second that waited longest.
        assertThat(kept(first)).isTrue();
        jobs.keep(third);

        assertThat(kept(third)).isTrue();
        assertThat(kept(first)).isTrue();
        assertThat(kept(second)).isFalse();
        assertThat(jobs.weight()).isEqualTo(114_800_000);
    }

    @Test
    @DisplayName("a file of the most an import comes to is kept, alone")
    void theLongestFileIsKept() {
        ImportJobs.Job small = job(1, 10, 60);
        ImportJobs.Job longest = job(2, 150_000, 200);
        jobs.keep(small);
        jobs.keep(longest);

        assertThat(kept(longest)).isTrue();
        assertThat(kept(small)).isFalse();

        // And it makes room in its turn.
        jobs.keep(small);
        assertThat(kept(small)).isTrue();
        assertThat(kept(longest)).isFalse();
        assertThat(jobs.weight()).isEqualTo(262_144);

        // Even a file heavier than any import comes to is kept when it comes in, alone.
        ImportJobs.Job heavier = job(3, 150_001, 200);
        jobs.keep(heavier);
        assertThat(jobs.size()).isEqualTo(1);
        assertThat(kept(heavier)).isTrue();
    }

    @Test
    @DisplayName("one file a user: a second takes the first one's place")
    void oneFileAUser() {
        ImportJobs.Job first = job(1, 1_000, 60);
        ImportJobs.Job second = job(1, 2_000, 60);
        jobs.keep(first);
        jobs.keep(second);

        assertThat(kept(first)).isFalse();
        assertThat(kept(second)).isTrue();
        assertThat(jobs.size()).isEqualTo(1);
        assertThat(jobs.weight()).isEqualTo(1_040_000);

        // Done with: nothing is left of it, and forgetting the first again changes nothing.
        jobs.forget(first);
        assertThat(jobs.weight()).isEqualTo(1_040_000);
        jobs.forget(second);
        assertThat(jobs.size()).isZero();
        assertThat(jobs.weight()).isZero();
    }

    @Test
    @DisplayName("a file is gone half an hour after it was last asked about, whether or not anybody imports")
    void idleFiles() {
        ImportJobs.Job job = job(1, 1_000, 60);
        jobs.keep(job);

        clock.move(Duration.ofMinutes(30).minusSeconds(1));
        assertThat(kept(job)).isTrue();
        // Asked about a second before its time was up: half an hour more.
        clock.move(Duration.ofMinutes(30).minusSeconds(1));
        jobs.dropIdle();
        assertThat(jobs.size()).isEqualTo(1);
        // Somebody else's question, or one for another file of theirs, is not asking about it.
        assertThat(jobs.find(2L, job.continuation())).isEmpty();
        assertThat(jobs.find(1L, "another")).isEmpty();

        clock.move(Duration.ofSeconds(1));
        jobs.dropIdle();
        assertThat(jobs.size()).isZero();
        assertThat(jobs.weight()).isZero();
        assertThat(kept(job)).isFalse();
    }

    @Test
    @DisplayName("and it is gone for whoever asks next, before the sweep has come by")
    void idleFilesAreNotFound() {
        ImportJobs.Job old = job(1, 1_000, 60);
        ImportJobs.Job later = job(2, 1_000, 60);
        jobs.keep(old);
        clock.move(Duration.ofMinutes(10));
        jobs.keep(later);

        clock.move(Duration.ofMinutes(20));
        assertThat(kept(old)).isFalse();
        assertThat(kept(later)).isTrue();
        assertThat(jobs.size()).isEqualTo(1);

        // Or for whoever imports next.
        clock.move(Duration.ofMinutes(30));
        jobs.keep(old);
        assertThat(jobs.size()).isEqualTo(1);
        assertThat(jobs.weight()).isEqualTo(520_000);
    }

    @Test
    @DisplayName("only a file with rows that still wait is kept, and only for a client that will ask again")
    void whatIsKept() {
        ImportRow film = row("r", "Heat", null, null);
        ImportRow other = row("s", "Ronin", null, null);
        ImportParser.Parsed parsed = new ImportParser.Parsed(ImportSource.NETFLIX, List.of(film, other), List.of());
        AppUser user = new AppUser("importer@example.com", "Importer");
        user.setId(1L);
        ImportMatcher matcher = mock(ImportMatcher.class);
        ImportService service = new ImportService(matcher, mock(ImportWriter.class),
                mock(WatchEventRepository.class), jobs);
        List<MatchedRow> waits = List.of(MatchedRow.unmatched(film, "settled"), MatchedRow.unmatched(other, "waits"));

        // Every row settled: nothing to come back for.
        when(matcher.matchBatch(any(), anyInt(), any(), any(), anyBoolean()))
                .thenReturn(new ImportMatcher.Counted(waits, 0, -1));
        assertThat(service.start(user, parsed, 0, null, true).continuation()).isNull();
        assertThat(jobs.size()).isZero();

        // A row waits, and the client did not say it will ask again.
        when(matcher.matchBatch(any(), anyInt(), any(), any(), anyBoolean()))
                .thenReturn(new ImportMatcher.Counted(waits, 0, 1, Set.of(1), Set.of()));
        assertThat(service.start(user, parsed, 0, null, false).continuation()).isNull();
        assertThat(jobs.size()).isZero();

        // A row waits, and it will.
        ImportService.Preview kept = service.start(user, parsed, 0, null, true);
        assertThat(kept.continuation()).isNotNull();
        assertThat(jobs.find(1L, kept.continuation())).isPresent();
    }

    @Test
    @DisplayName("a file whose rows all went out stays five minutes, for an answer that got lost, and makes room first")
    void fetchedFiles() {
        ImportJobs.Job waiting = job(2, 1_000, 60);
        ImportJobs.Job fetched = job(1, 1_000, 60);
        jobs.keep(waiting);
        jobs.keep(fetched);
        jobs.fetched(fetched);

        clock.move(Duration.ofMinutes(5).minusSeconds(1));
        jobs.dropIdle();
        assertThat(jobs.size()).isEqualTo(2);
        clock.move(Duration.ofSeconds(1));
        jobs.dropIdle();
        assertThat(jobs.size()).isEqualTo(1);
        assertThat(kept(fetched)).isFalse();
        assertThat(kept(waiting)).isTrue();

        // Asked about earlier than the other, and yet it is the other that goes.
        ImportJobs.Job again = job(3, 1_000, 60);
        jobs.keep(again);
        jobs.fetched(again);
        jobs.keep(job(4, 149_200, 200));
        assertThat(kept(again)).isFalse();
        assertThat(kept(waiting)).isTrue();

        // First in line, and yet the one behind it has been idle for longer.
        ImportJobs.Job late = job(5, 1_000, 60);
        clock.move(ImportJobs.IDLE_LIFETIME.minusMinutes(1));
        jobs.keep(late);
        jobs.fetched(late);
        clock.move(Duration.ofMinutes(1));
        jobs.dropIdle();
        assertThat(kept(waiting)).isFalse();
        assertThat(kept(late)).isTrue();

        // One that is gone does not come back.
        jobs.fetched(fetched);
        assertThat(kept(fetched)).isFalse();
    }

    @Test
    @DisplayName("the sweep comes by every five minutes")
    void theSweepIsScheduled() throws NoSuchMethodException {
        Scheduled sweep = ImportJobs.class.getMethod("dropIdle").getAnnotation(Scheduled.class);

        assertThat(sweep).isNotNull();
        assertThat(sweep.fixedRateString()).isEqualTo("PT5M");
        assertThat(sweep.initialDelayString()).isEqualTo("PT5M");
    }
}

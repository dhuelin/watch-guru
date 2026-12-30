package com.dhuelin.dev.watchguru.imports;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.service.ImportParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Reading the four exports people actually have. */
class ImportParserTest {

    @Test
    @DisplayName("an IMDb export is recognised by its columns, not by being asked about")
    void imdbExport() {
        String csv = """
                Position,Const,Created,Description,Title,URL,Title Type,IMDb Rating,Year,Your Rating,Date Rated
                1,tt0903747,2021-03-04,,Breaking Bad,https://www.imdb.com/title/tt0903747/,TV Series,9.5,2008,10,2021-03-04
                """;

        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.source()).isEqualTo(ImportSource.IMDB);
        ImportRow row = parsed.rows().getFirst();
        assertThat(row.imdbId()).isEqualTo("tt0903747");
        assertThat(row.titleText()).isEqualTo("Breaking Bad");
        assertThat(row.year()).isEqualTo(2008);
        assertThat(row.titleType()).isEqualTo(TitleType.TV_SERIES);
        assertThat(row.rating()).isEqualByComparingTo("10");
        assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2021, 3, 4));
        // The id, not the line number: the same export re-uploaded must land
        // on the same origin_ref and write nothing the second time.
        assertThat(row.sourceRef()).isEqualTo("imdb:tt0903747");
    }

    @Test
    @DisplayName("a Letterboxd diary keeps the watch date, not the date the entry was made")
    void letterboxdDiary() {
        String csv = """
                Date,Name,Year,Letterboxd URI,Rating,Rewatch,Tags,Watched Date
                2024-02-02,Fargo,1996,https://boxd.it/1a2b,4.5,No,,2024-01-30
                """;

        ImportRow row = ImportParser.parse(csv).rows().getFirst();

        assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2024, 1, 30));
        // Five stars there, ten points here.
        assertThat(row.rating()).isEqualByComparingTo("9.0");
        // Letterboxd is films only; saying so keeps Fargo the film from
        // matching Fargo the series.
        assertThat(row.titleType()).isEqualTo(TitleType.MOVIE);
    }

    @Test
    @DisplayName("a Letterboxd watched export has only one date, and it is used")
    void letterboxdWatched() {
        String csv = """
                Date,Name,Year,Letterboxd URI
                2024-02-02,Heat,1995,https://boxd.it/9z8y
                """;

        assertThat(ImportParser.parse(csv).rows().getFirst().watchedAt())
                .isEqualTo(LocalDate.of(2024, 2, 2));
    }

    @Test
    @DisplayName("a line that is there twice is one row: the apps tell rows apart by their reference (#593)")
    void sameLineTwice() {
        // Netflix has a line for each time an episode was started.
        ImportParser.Parsed parsed = ImportParser.parse("""
                Title,Date
                "Breaking Bad: Season 5: Ozymandias",3/4/21
                "Breaking Bad: Season 5: Felina",3/4/21
                "Breaking Bad: Season 5: Ozymandias",3/4/21
                "Breaking Bad: Season 5: Ozymandias",3/5/21
                """);

        assertThat(parsed.rows()).extracting(ImportRow::episodeName)
                .containsExactly("Ozymandias", "Felina", "Ozymandias");
        assertThat(parsed.rows()).extracting(ImportRow::sourceRef).doesNotHaveDuplicates();
        assertThat(parsed.problems()).isEmpty();
    }

    @Test
    @DisplayName("lines of one film are one row that knows what any of them says")
    void linesFillEachOther() {
        ImportParser.Parsed parsed = ImportParser.parse("""
                title,year,imdb_id,type,rating
                Heat,1995,,,
                Heat,1995,tt0113277,movie,
                Heat,1995,,,9
                Heat,1995,tt0113277,,8
                """);

        assertThat(parsed.rows()).hasSize(1);
        ImportRow heat = parsed.rows().getFirst();
        assertThat(heat.imdbId()).isEqualTo("tt0113277");
        assertThat(heat.titleType()).isEqualTo(TitleType.MOVIE);
        assertThat(heat.rating()).isEqualByComparingTo("9");
    }

    @Test
    @DisplayName("two titles of one name and year stay two rows, under references of their own")
    void sameNameTwoTitles() {
        String csv = """
                title,year,imdb_id,type
                Fargo,2014,tt1,movie
                Fargo,2014,tt2,movie
                Fargo,2014,tt2,series
                Fargo,2014,tt2,movie
                """;
        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.rows()).extracting(ImportRow::imdbId).containsExactly("tt1", "tt2", "tt2");
        assertThat(parsed.rows()).extracting(ImportRow::titleType)
                .containsExactly(TitleType.MOVIE, TitleType.MOVIE, TitleType.TV_SERIES);
        assertThat(parsed.rows()).extracting(ImportRow::sourceRef).doesNotHaveDuplicates()
                .allSatisfy(ref -> assertThat(ref).startsWith("wg:"));
        // The first keeps the reference it always had; read again, all are the same.
        assertThat(parsed.rows().getFirst().sourceRef())
                .isEqualTo(ImportParser.parse("title,year\nFargo,2014\n").rows().getFirst().sourceRef());
        assertThat(ImportParser.parse(csv).rows()).isEqualTo(parsed.rows());
    }

    @Test
    @DisplayName("Netflix viewing activity splits into series, season and episode name")
    void netflixEpisode() {
        String csv = """
                Title,Date
                "Breaking Bad: Season 5: Ozymandias",3/4/21
                """;

        ImportParser.Parsed parsed = ImportParser.parse(csv);
        assertThat(parsed.source()).isEqualTo(ImportSource.NETFLIX);

        ImportRow row = parsed.rows().getFirst();
        assertThat(row.titleText()).isEqualTo("Breaking Bad");
        assertThat(row.seasonNumber()).isEqualTo(5);
        assertThat(row.episodeName()).isEqualTo("Ozymandias");
        // Netflix numbers nothing, so this stays null and the episode is
        // matched by name.
        assertThat(row.episodeNumber()).isNull();
        // US short dates: the fourth of March, not the third of April.
        assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2021, 3, 4));
    }

    @Test
    @DisplayName("a Netflix episode name containing a colon survives the split")
    void netflixEpisodeNameWithColon() {
        String csv = """
                Title,Date
                "Star Trek: Season 1: Where No Man Has Gone Before: Part 2",1/2/22
                """;

        ImportRow row = ImportParser.parse(csv).rows().getFirst();

        assertThat(row.titleText()).isEqualTo("Star Trek");
        assertThat(row.episodeName()).isEqualTo("Where No Man Has Gone Before: Part 2");
    }

    @Test
    @DisplayName("a Netflix film row is a film, not a series with a strange name")
    void netflixFilm() {
        String csv = """
                Title,Date
                Heat,12/25/23
                """;

        ImportRow row = ImportParser.parse(csv).rows().getFirst();

        assertThat(row.titleText()).isEqualTo("Heat");
        assertThat(row.isEpisode()).isFalse();
        assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2023, 12, 25));
    }

    @Test
    @DisplayName("a Netflix title with a colon but no season is not an episode")
    void netflixColonWithoutSeason() {
        String csv = """
                Title,Date
                "Dr. Strangelove: How I Learned to Stop Worrying: And Love the Bomb",5/6/21
                """;

        assertThat(ImportParser.parse(csv).rows().getFirst().isEpisode()).isFalse();
    }

    @Test
    @DisplayName("the documented Watch Guru format carries everything the others lose")
    void watchGuruFormat() {
        String csv = """
                title,year,type,imdb_id,season,episode,watched_at,rating
                Breaking Bad,2008,series,tt0903747,5,14,2024-05-01,9
                """;

        ImportParser.Parsed parsed = ImportParser.parse(csv);
        assertThat(parsed.source()).isEqualTo(ImportSource.WATCH_GURU);

        ImportRow row = parsed.rows().getFirst();
        assertThat(row.seasonNumber()).isEqualTo(5);
        assertThat(row.episodeNumber()).isEqualTo(14);
        assertThat(row.isEpisode()).isTrue();
        assertThat(row.rating()).isEqualByComparingTo(BigDecimal.valueOf(9));
    }

    @Test
    @DisplayName("the same row in two different files gets the same reference; different rows do not")
    void referencesComeFromContentNotLineNumber() {
        // Line numbers look stable inside one file and are not stable between
        // two. Referring to "row 2" would make the second export somebody
        // uploads collide with the first, and rows would vanish silently.
        String first = """
                title,year,watched_at
                Fargo,1996,2024-01-01
                Heat,1995,2024-01-02
                """;
        String second = """
                title,year,watched_at
                Heat,1995,2024-01-02
                """;

        List<ImportRow> firstRows = ImportParser.parse(first).rows();
        List<ImportRow> secondRows = ImportParser.parse(second).rows();

        assertThat(firstRows.get(1).sourceRef()).isEqualTo(secondRows.getFirst().sourceRef());
        assertThat(firstRows.getFirst().sourceRef()).isNotEqualTo(firstRows.get(1).sourceRef());
    }

    @Test
    @DisplayName("a series whose own name contains a colon is still an episode row")
    void netflixSeriesNameWithColon() {
        // Taking the second segment as the season reads "Strange New Worlds"
        // as a season number, finds none, and files the episode as a film.
        String csv = """
                Title,Date
                "Star Trek: Strange New Worlds: Season 1: Children of the Comet",5/12/22
                """;

        ImportRow row = ImportParser.parse(csv).rows().getFirst();

        assertThat(row.titleText()).isEqualTo("Star Trek: Strange New Worlds");
        assertThat(row.seasonNumber()).isEqualTo(1);
        assertThat(row.episodeName()).isEqualTo("Children of the Comet");
    }

    @Test
    @DisplayName("a series named after a year is not its own season")
    void netflixSeriesNamedAfterAYear() {
        // "1923: Season 1: Nostos" -- searching for the season from the right
        // is what keeps the series name from matching first.
        String csv = """
                Title,Date
                "1923: Season 1: Nostos",2/5/23
                """;

        ImportRow row = ImportParser.parse(csv).rows().getFirst();

        assertThat(row.titleText()).isEqualTo("1923");
        assertThat(row.seasonNumber()).isEqualTo(1);
        assertThat(row.episodeName()).isEqualTo("Nostos");
    }

    @Test
    @DisplayName("two viewings of the same film are two rows, not one")
    void letterboxdRewatchIsNotADuplicate() {
        // A Letterboxd URI names the film, not the diary entry. Using it alone
        // as the reference makes a rewatch collide with the original and
        // vanish on import.
        String csv = """
                Date,Name,Year,Letterboxd URI,Rating,Rewatch,Tags,Watched Date
                2024-02-02,Heat,1995,https://boxd.it/9z8y,4.5,No,,2024-01-30
                2024-06-02,Heat,1995,https://boxd.it/9z8y,5,Yes,,2024-06-01
                """;

        List<ImportRow> rows = ImportParser.parse(csv).rows();

        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().sourceRef()).isNotEqualTo(rows.get(1).sourceRef());
    }

    @Test
    @DisplayName("the same diary row in two exports keeps one reference")
    void letterboxdSameRowIsStillIdempotent() {
        String row = "2024-02-02,Heat,1995,https://boxd.it/9z8y,4.5,No,,2024-01-30\n";
        String header = "Date,Name,Year,Letterboxd URI,Rating,Rewatch,Tags,Watched Date\n";

        assertThat(ImportParser.parse(header + row).rows().getFirst().sourceRef())
                .isEqualTo(ImportParser.parse(header + row).rows().getFirst().sourceRef());
    }

    @Test
    @DisplayName("the real Netflix export has a profile column, and is still recognised")
    void netflixWithProfileColumn() {
        // Their download is "Profile Name,Title,Date". Demanding exactly two
        // columns read the documented file as an unknown format and imported
        // nothing at all.
        String csv = """
                Profile Name,Title,Date
                Denis,"Breaking Bad: Season 5: Ozymandias",3/4/21
                """;

        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.source()).isEqualTo(ImportSource.NETFLIX);
        assertThat(parsed.rows()).singleElement()
                .satisfies(row -> assertThat(row.episodeName()).isEqualTo("Ozymandias"));
    }

    @Test
    @DisplayName("a file with only the required column is this app's own format")
    void watchGuruTitleOnly() {
        // docs/IMPORT.md says title is the only required column, so a file
        // with just that has to be readable -- it said so.
        ImportParser.Parsed parsed = ImportParser.parse("title\nFargo\nHeat\n");

        assertThat(parsed.source()).isEqualTo(ImportSource.WATCH_GURU);
        assertThat(parsed.rows()).hasSize(2);
    }

    @Test
    @DisplayName("an unreadable date is reported, not turned into a viewing today")
    void unreadableDateIsReported() {
        // Collapsing it to null would make the row undated, and an undated row
        // imports as watched today: a typo becomes a viewing that never was.
        ImportParser.Parsed parsed = ImportParser.parse("title,watched_at\nFargo,2024-99-99\n");

        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement().asString().contains("2024-99-99");
    }

    @Test
    @DisplayName("a date before there were films, or one still to come, is reported too (#520)")
    void impossibleDateIsReported() {
        String tomorrow = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1).toString();
        String later = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(3).toString();
        ImportParser.Parsed parsed = ImportParser.parse("title,watched_at\nFargo,0204-05-01\nHeat," + later
                + "\nAlien,1895-01-01\nSeven," + tomorrow + "\nTenet,\n");

        assertThat(parsed.rows()).extracting(ImportRow::titleText).containsExactly("Alien", "Seven", "Tenet");
        assertThat(parsed.problems()).containsExactly(
                "Line 2: impossible date \"0204-05-01\"", "Line 3: impossible date \"" + later + "\"");

        assertThat(ImportParser.parse("Title,Date\n\"Heat\",\"1/2/80\"\n").problems())
                .singleElement().asString().contains("impossible date \"1/2/80\"");
    }

    @Test
    @DisplayName("an IMDb episode row is reported rather than matched against the wrong thing")
    void imdbEpisodeRowIsReported() {
        // It names the episode and nothing else. Left untyped it would match a
        // film or series of the same name and import that instead.
        String csv = """
                Const,Title,Title Type,Year,Your Rating,Date Rated
                tt2301451,Ozymandias,TV Episode,2013,10,2021-03-04
                """;

        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement().asString().contains("Ozymandias");
    }

    @Test
    @DisplayName("an unrecognised file says so, and says what it saw")
    void unknownFormat() {
        ImportParser.Parsed parsed = ImportParser.parse("Foo,Bar\n1,2\n");

        assertThat(parsed.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement().asString().contains("Foo, Bar");
    }

    @Test
    @DisplayName("one unreadable line is reported; the other four hundred still import")
    void badLineIsReportedNotFatal() {
        String csv = """
                title,year,watched_at,imdb_id
                Fargo,1996,2024-01-01,
                ,1997,2024-01-02,
                Heat,1995,2024-01-03,
                """;

        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.rows()).hasSize(2);
        assertThat(parsed.problems()).singleElement().asString().contains("Line 3");
    }

    @Test
    @DisplayName("a row with no date at all is fine; it means today")
    void missingDateIsAllowed() {
        // Absent is not the same as unreadable: one is a file that did not
        // record a date, the other is a file that recorded a wrong one.
        String csv = """
                title,watched_at
                Fargo,
                """;

        assertThat(ImportParser.parse(csv).rows().getFirst().watchedAt()).isNull();
    }

    @Test
    @DisplayName("an empty file is not an error report about columns")
    void emptyFile() {
        ImportParser.Parsed parsed = ImportParser.parse("");

        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement().asString().contains("empty");
    }

    private static String resource(String name) {
        try (var in = ImportParserTest.class.getResourceAsStream("/imports/" + name)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("TV Time movies: watched ones are viewings, the rest go to the Watchlist")
    void tvTimeMovies() {
        ImportParser.Parsed parsed = ImportParser.parse(resource("tvtime-movies-sample.json"));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).hasSize(3);

        ImportRow first = parsed.rows().getFirst();
        assertThat(first.titleText()).isEqualTo("Jurassic Park III");
        assertThat(first.imdbId()).isEqualTo("tt0163025");
        assertThat(first.titleType()).isEqualTo(TitleType.MOVIE);
        assertThat(first.year()).isEqualTo(2001);
        assertThat(first.watchedAt()).isEqualTo(LocalDate.of(2021, 9, 25));
        assertThat(first.isWatchlistOnly()).isFalse();
        assertThat(first.sourceRef()).startsWith("tvtime:movie:");

        ImportRow unwatched = parsed.rows().get(2);
        assertThat(unwatched.titleText()).isEqualTo("The Wild Robot");
        assertThat(unwatched.isWatchlistOnly()).isTrue();
        assertThat(unwatched.watchedAt()).isNull();
        assertThat(parsed.notes()).anyMatch(n -> n.startsWith("1 title you had not watched"));
    }

    @Test
    @DisplayName("TV Time series: one row per watched episode, specials left out, unstarted series to the Watchlist")
    void tvTimeSeries() {
        ImportParser.Parsed parsed = ImportParser.parse(resource("tvtime-series-sample.json"));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.problems()).isEmpty();

        List<ImportRow> finalSpace = parsed.rows().stream()
                .filter(r -> r.titleText().equals("Final Space")).toList();
        // Two regular episodes; the watched special is counted, not imported.
        assertThat(finalSpace).extracting(ImportRow::seasonNumber, ImportRow::episodeNumber)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(1, 1), org.assertj.core.groups.Tuple.tuple(1, 2));
        assertThat(finalSpace.getFirst().tvdbId()).isEqualTo(332353L);
        assertThat(finalSpace.getFirst().titleType()).isEqualTo(TitleType.TV_SERIES);
        assertThat(finalSpace.getFirst().watchedAt()).isEqualTo(LocalDate.of(2021, 9, 22));
        assertThat(finalSpace.getFirst().isEpisode()).isTrue();

        List<ImportRow> dateALive = parsed.rows().stream()
                .filter(r -> r.titleText().equals("Date A Live")).toList();
        assertThat(dateALive).singleElement().satisfies(row -> {
            assertThat(row.isWatchlistOnly()).isTrue();
            assertThat(row.isEpisode()).isFalse();
            assertThat(row.tvdbId()).isEqualTo(264663L);
        });

        // Slime: episodes 1 and 2 watched, 3 not.
        assertThat(parsed.rows().stream().filter(r -> r.titleText().startsWith("That Time"))).hasSize(2);
        assertThat(parsed.notes()).anyMatch(n -> n.startsWith("1 watched special is left out"));
        // Every ref distinct: it is what makes a second import a no-op.
        assertThat(parsed.rows().stream().map(ImportRow::sourceRef).distinct()).hasSize(parsed.rows().size());
    }

    @Test
    @DisplayName("JSON that is not a TV Time export is refused, not guessed at")
    void unknownJson() {
        ImportParser.Parsed parsed = ImportParser.parse("[{\"name\": \"x\"}]");
        assertThat(parsed.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).isNotEmpty();
    }

    @Test
    @DisplayName("an episode TV Time lists twice is imported once")
    void tvTimeDuplicates() {
        String episode = "{\"id\": {\"tvdb\": 42}, \"number\": 1, \"is_watched\": true, \"watched_at\": \"2022-01-01T00:00:00Z\"}";
        String show = "{\"uuid\": \"%s\", \"id\": {\"tvdb\": 7}, \"title\": \"Twice\", \"seasons\": "
                + "[{\"number\": 1, \"is_specials\": false, \"episodes\": [" + episode + "]}]}";
        ImportParser.Parsed parsed = ImportParser.parse("[" + show.formatted("a") + "," + show.formatted("b") + "]");

        assertThat(parsed.rows()).hasSize(1);
        assertThat(parsed.notes()).anyMatch(n -> n.startsWith("1 entry appears twice"));
    }

    @Test
    @DisplayName("Letterboxd's watchlist.csv goes to the Watchlist: same columns as watched.csv, told apart by name")
    void letterboxdWatchlistByName() {
        String csv = """
                Date,Name,Year,Letterboxd URI
                2024-01-02,Heat,1995,https://boxd.it/2a1
                """;

        ImportParser.Parsed asWatchlist = ImportParser.parse(csv, "watchlist.csv");
        ImportParser.Parsed asWatched = ImportParser.parse(csv, "watched.csv");

        assertThat(asWatchlist.rows()).singleElement().satisfies(row -> {
            assertThat(row.isWatchlistOnly()).isTrue();
            assertThat(row.watchedAt()).isNull();
        });
        assertThat(asWatchlist.notes()).isNotEmpty();
        assertThat(asWatched.rows()).singleElement()
                .satisfies(row -> assertThat(row.isWatchlistOnly()).isFalse());
    }

    @Test
    @DisplayName("IMDb's WATCHLIST.csv goes to the Watchlist; another list (check-ins) and a ratings export do not")
    void imdbWatchlist() {
        String list = """
                Position,Const,Created,Modified,Description,Title,URL,Title Type,IMDb Rating,Runtime (mins),Year,Your Rating,Date Rated
                1,tt0113277,2024-01-01,2024-01-01,,Heat,https://www.imdb.com/title/tt0113277/,Movie,8.3,170,1995,,
                """;
        assertThat(ImportParser.parse(list, "WATCHLIST.csv").rows()).singleElement()
                .satisfies(row -> assertThat(row.isWatchlistOnly()).isTrue());
        assertThat(ImportParser.parse(list, "Check-ins.csv").rows()).singleElement()
                .satisfies(row -> assertThat(row.isWatchlistOnly()).isFalse());

        String ratings = """
                Const,Your Rating,Date Rated,Title,URL,Title Type,IMDb Rating,Runtime (mins),Year
                tt0113277,9,2024-01-01,Heat,https://www.imdb.com/title/tt0113277/,Movie,8.3,170,1995
                """;
        assertThat(ImportParser.parse(ratings, "ratings.csv").rows()).singleElement()
                .satisfies(row -> assertThat(row.isWatchlistOnly()).isFalse());
    }

    private static byte[] zip(java.util.Map<String, String> files) throws java.io.IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        try (var out = new java.util.zip.ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                out.putNextEntry(new java.util.zip.ZipEntry(file.getKey()));
                out.write(file.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test
    @DisplayName("a Letterboxd ZIP: diary viewings, watched films without a diary entry, ratings joined in, watchlist apart")
    void letterboxdZip() throws Exception {
        var files = new java.util.LinkedHashMap<String, String>();
        // The export's own deleted/ folder reuses the names; it must not stand in,
        // even when it comes first in the archive.
        files.put("deleted/diary.csv", "Date,Name,Year,Letterboxd URI,Rating,Rewatch,Tags,Watched Date\n2020-01-01,Deleted,2000,x,,,,2020-01-01\n");
        files.put("lists/watchlist.csv", "Date,Name,Year,Letterboxd URI\n2020-01-01,AList,2000,y\n");
        files.put("diary.csv", """
                Date,Name,Year,Letterboxd URI,Rating,Rewatch,Tags,Watched Date
                2024-03-02,Heat,1995,https://boxd.it/d1,,,,2024-03-01
                """);
        files.put("watched.csv", """
                Date,Name,Year,Letterboxd URI
                2023-05-05,Heat,1995,https://boxd.it/f1
                2023-06-06,Fargo,1996,https://boxd.it/f2
                """);
        files.put("ratings.csv", """
                Date,Name,Year,Letterboxd URI,Rating
                2023-06-06,Heat,1995,https://boxd.it/f1,4.5
                """);
        files.put("watchlist.csv", """
                Date,Name,Year,Letterboxd URI
                2024-01-01,Alien,1979,https://boxd.it/f3
                2024-01-01,Fargo,1996,https://boxd.it/f2
                """);
        files.put("likes/films.csv", "Date,Name,Year,Letterboxd URI\n2024-01-01,Ignored,2000,x\n");
        files.put("lists/best-of-2024.csv", LETTERBOXD_LIST);
        files.put("deleted/lists/gone.csv", LETTERBOXD_LIST.replace("Best of 2024", "Gone"));
        files.put("__MACOSX/._diary.csv", "junk");

        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files));

        assertThat(parsed.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).extracting(ImportRow::titleText, ImportRow::isWatchlistOnly)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Heat", false),
                        org.assertj.core.groups.Tuple.tuple("Fargo", false),
                        // Fargo is watched already, so only Alien is wanted.
                        org.assertj.core.groups.Tuple.tuple("Alien", true),
                        // The list's own films, watched or not, and the deleted one's not at all.
                        org.assertj.core.groups.Tuple.tuple("Sinners", false),
                        org.assertj.core.groups.Tuple.tuple("Heat", false));
        assertThat(parsed.rows().subList(3, 5)).allSatisfy(row -> {
            assertThat(row.listName()).isEqualTo("Best of 2024");
            assertThat(row.watchedAt()).isNull();
        });
        ImportRow heat = parsed.rows().getFirst();
        assertThat(heat.watchedAt()).isEqualTo(LocalDate.of(2024, 3, 1));
        assertThat(heat.rating()).isEqualByComparingTo("9");
        assertThat(parsed.rows().get(1).watchedAt()).isEqualTo(LocalDate.of(2023, 6, 6));
    }

    @Test
    @DisplayName("a ZIP that is not a Letterboxd export is refused with a reason")
    void foreignZip() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(java.util.Map.of("notes.txt", "hello")));
        assertThat(parsed.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(parsed.problems()).isNotEmpty();
    }

    @Test
    @DisplayName("a Letterboxd export unpacked and zipped again, inside one folder, still reads")
    void letterboxdZipInOneFolder() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(java.util.Map.of(
                "letterboxd-me-2024/watched.csv", "Date,Name,Year,Letterboxd URI\n2023-06-06,Fargo,1996,https://boxd.it/f2\n",
                // Its lists come along, from their folder inside that folder.
                "letterboxd-me-2024/lists/best-of-2024.csv", LETTERBOXD_LIST)));
        assertThat(parsed.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).extracting(ImportRow::titleText, ImportRow::listName).containsExactly(
                org.assertj.core.groups.Tuple.tuple("Fargo", null),
                org.assertj.core.groups.Tuple.tuple("Sinners", "Best of 2024"),
                org.assertj.core.groups.Tuple.tuple("Heat", "Best of 2024"));
    }

    private static final String LETTERBOXD_LIST = """
            Letterboxd list export v7
            Date,Name,Tags,URL,Description
            2024-12-30,Best of 2024,,https://boxd.it/list1,"Mine: ranked"

            Position,Name,Year,URL,Description
            1,Sinners,2025,https://boxd.it/s1,
            2,Heat,1995,https://boxd.it/f1,"Still the best"
            """;

    @Test
    @DisplayName("a Letterboxd list on its own goes to a list of its name, in order, none watched (#256)")
    void letterboxdList() {
        ImportParser.Parsed parsed = ImportParser.parse(LETTERBOXD_LIST, "best-of-2024.csv");
        assertThat(parsed.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).extracting(ImportRow::titleText, ImportRow::year, ImportRow::listName)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Sinners", 2025, "Best of 2024"),
                        org.assertj.core.groups.Tuple.tuple("Heat", 1995, "Best of 2024"));
        assertThat(parsed.rows()).allSatisfy(row -> {
            assertThat(row.recordsNoViewing()).isTrue();
            assertThat(row.isWatchlistOnly()).isFalse();
            assertThat(row.titleType()).isEqualTo(TitleType.MOVIE);
        });
        assertThat(parsed.notes()).anyMatch(note -> note.contains("Best of 2024"));
    }

    @Test
    @DisplayName("an IMDb list goes to a list named after the file; watchlist and check-ins keep their meaning (#256)")
    void imdbList() {
        String csv = """
                Position,Const,Created,Modified,Description,Title,Original Title,URL,Title Type,IMDb Rating,Runtime (mins),Year,Genres,Num Votes,Release Date,Directors,Your Rating,Date Rated
                1,tt0113277,2024-01-01,2024-01-01,,Heat,Heat,https://www.imdb.com/title/tt0113277/,Movie,8.3,170,1995,Crime,700000,1995-12-15,Michael Mann,,
                """;
        assertThat(ImportParser.parse(csv, "Christmas: films.csv").rows())
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.listName()).isEqualTo("Christmas: films");
                    assertThat(row.imdbId()).isEqualTo("tt0113277");
                });
        assertThat(ImportParser.parse(csv, "WATCHLIST.csv").rows().getFirst().isWatchlistOnly()).isTrue();
        assertThat(ImportParser.parse(csv, "CHECKINS.csv").rows().getFirst().recordsNoViewing()).isFalse();
        assertThat(ImportParser.parse(csv, null).rows().getFirst().recordsNoViewing()).isFalse();
        assertThat(ImportParser.parse(csv, "ls012345678.csv").rows().getFirst().listName()).isEqualTo("IMDb list");
    }

    @Test
    @DisplayName("a list name survives the reference, colons and spaces included")
    void listNameInReference() {
        ImportRow row = new ImportRow("imdb:tt1", "Heat", 1995, "tt1", TitleType.MOVIE,
                null, null, null, LocalDate.of(2024, 1, 1), null).asListEntry("Best of: 2024 + more");
        assertThat(row.sourceRef()).startsWith("list:Best%20of%3A%202024%20%2B%20more:imdb:tt1");
        assertThat(row.listName()).isEqualTo("Best of: 2024 + more");
        assertThat(row.watchedAt()).isNull();
        String longName = "Die schönsten Filme über Weihnachten 🎄 ".repeat(5);
        ImportRow capped = row.asListEntry(longName);
        assertThat(capped.listName().codePointCount(0, capped.listName().length())).isLessThanOrEqualTo(100);
        assertThat(capped.sourceRef().length()).isLessThanOrEqualTo(1024);
        assertThat(new ImportRow("list:broken", "x", null, null, null, null, null, null, null, null).listName())
                .isNull();
    }

    @Test
    @DisplayName("a ZIP of the lists folder alone reads (#256)")
    void letterboxdListsOnly() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(java.util.Map.of("lists/best.csv", LETTERBOXD_LIST)));
        assertThat(parsed.source()).isEqualTo(ImportSource.LETTERBOXD);
        assertThat(parsed.rows()).hasSize(2).allSatisfy(row -> assertThat(row.listName()).isEqualTo("Best of 2024"));
    }

    @Test
    @DisplayName("our own export reads back: a title guarded against spreadsheet formulas loses the guard")
    void ownExportReadsBack() {
        String csv = "\uFEFFtitle,year,type,imdb_id,season,episode,watched_at,rating,tmdb_id\r\n"
                + "'+1,2013,movie,,,,2024-01-15,7,1\r\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv);

        assertThat(parsed.source()).isEqualTo(ImportSource.WATCH_GURU);
        ImportRow row = parsed.rows().getFirst();
        assertThat(row.titleText()).isEqualTo("+1");
        assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2024, 1, 15));
    }

    @Test
    @DisplayName("TodoMovies backup: watched movies are viewings on the day added, the rest Watchlist, lists kept")
    void todoMovies() {
        ImportParser.Parsed parsed = ImportParser.parse(resource("todomovies-sample.todomovieslist"),
                "TodoMovies_4.1_DB.todomovieslist");

        assertThat(parsed.source()).isEqualTo(ImportSource.TODO_MOVIES);
        assertThat(parsed.problems()).isEmpty();
        // Priest and Deadpool are each in the file twice and imported once;
        // the unwatched movie is on a list too.
        assertThat(parsed.rows()).hasSize(4);

        // Priest's first copy is unwatched and its second watched: the order
        // of the file must not turn the viewing into a Watchlist entry.
        ImportRow priest = parsed.rows().getFirst();
        assertThat(priest.titleText()).isEqualTo("Priest");
        assertThat(priest.recordsNoViewing()).isFalse();
        assertThat(priest.rating()).isEqualByComparingTo("6");
        // The watched copy's date (insertionDate 478394000), not the unwatched one's.
        assertThat(priest.watchedAt()).isEqualTo(LocalDate.of(2016, 2, 28));
        assertThat(priest.year()).isEqualTo(2011);

        ImportRow deadpool = parsed.rows().get(1);
        assertThat(deadpool.titleText()).isEqualTo("Deadpool");
        assertThat(deadpool.tmdbId()).isEqualTo(293660L);
        assertThat(deadpool.imdbId()).isEqualTo("tt1431045");
        assertThat(deadpool.titleType()).isEqualTo(TitleType.MOVIE);
        // Released at local midnight on New Year's Day: 2015-12-31 23:00 UTC.
        assertThat(deadpool.year()).isEqualTo(2016);
        // insertionDate 479419900 s after 2001-01-01 UTC.
        assertThat(deadpool.watchedAt()).isEqualTo(LocalDate.of(2016, 3, 11));
        assertThat(deadpool.rating()).isNull();
        assertThat(deadpool.sourceRef()).isEqualTo("todomovies:movie:293660");

        ImportRow unwatched = parsed.rows().get(2);
        assertThat(unwatched.titleText()).isEqualTo("Die Unfassbaren 2");
        assertThat(unwatched.isWatchlistOnly()).isTrue();
        assertThat(unwatched.watchedAt()).isNull();

        ImportRow listed = parsed.rows().get(3);
        assertThat(listed.listName()).isEqualTo("Kino");
        assertThat(listed.tmdbId()).isEqualTo(291805L);

        assertThat(parsed.notes()).anyMatch(n -> n.contains("2 viewings fall on 2 days"));
        assertThat(parsed.notes()).anyMatch(n -> n.startsWith("1 movie you had not watched"));
        assertThat(parsed.notes()).anyMatch(n -> n.contains("Kino"));
        assertThat(parsed.notes()).anyMatch(n -> n.startsWith("2 movies appear twice"));
    }

    @Test
    @DisplayName("TodoMovies backup: a movie that is in the file more than once is on the lists of every copy")
    void todoMoviesListsOfEveryCopy() {
        String copy = """
                {"Attrs": {"title": "Heat", "tmdbID": 949, "isWatched": %d},
                 "Rels": {"lists": {"Items": ["/MovieList/p%d"]}}}""";
        String list = """
                {"ObjectID": "/MovieList/p%d", "Attrs": {"name": "%s"}}""";

        // Not watched, then watched twice: every way two copies are put together.
        ImportParser.Parsed parsed = ImportParser.parse("{\"MovieList\": ["
                + list.formatted(1, "Kino") + "," + list.formatted(2, "Sofa") + "," + list.formatted(3, "Zug")
                + "], \"Movie\": [" + copy.formatted(0, 1) + "," + copy.formatted(1, 2) + ","
                + copy.formatted(1, 3) + "]}", "TodoMovies.todomovieslist");

        assertThat(parsed.source()).isEqualTo(ImportSource.TODO_MOVIES);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).hasSize(4);
        assertThat(parsed.rows().getFirst().recordsNoViewing()).isFalse();
        assertThat(parsed.rows().stream().map(ImportRow::listName).filter(java.util.Objects::nonNull))
                .containsExactlyInAnyOrder("Kino", "Sofa", "Zug");
    }

    @Test
    @DisplayName("TodoMovies backup: the note counts the viewings first, then the days they fall on")
    void todoMoviesDates() {
        String movie = """
                {"Attrs": {"title": "M%1$d", "tmdbID": %1$d, "isWatched": 1, "insertionDate": {"Value": %2$d}}}""";

        ImportParser.Parsed parsed = ImportParser.parse("{\"MovieList\": [], \"Movie\": ["
                + movie.formatted(1, 478394000) + "," + movie.formatted(2, 478394000) + ","
                + movie.formatted(3, 479419900) + "]}", "TodoMovies.todomovieslist");

        assertThat(parsed.notes()).anyMatch(n -> n.contains("3 viewings fall on 2 days"));
    }

    @Test
    @DisplayName("A byte-order mark does not hide a JSON export")
    void byteOrderMark() {
        ImportParser.Parsed parsed = ImportParser.parse("\uFEFF" + resource("todomovies-sample.todomovieslist"));

        assertThat(parsed.source()).isEqualTo(ImportSource.TODO_MOVIES);
    }

    @Test
    @DisplayName("A JSON object that is not a TodoMovies backup is reported, not guessed at")
    void jsonObjectNotTodoMovies() {
        ImportParser.Parsed parsed = ImportParser.parse("{\"Movie\": 3}");

        assertThat(parsed.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement().asString().startsWith("Unrecognised JSON");
    }
}

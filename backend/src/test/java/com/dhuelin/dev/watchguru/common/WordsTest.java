package com.dhuelin.dev.watchguru.common;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the server says, in the language of the app that asks (#424).
 *
 * <p>The second half checks the files themselves, the way the apps'
 * translation check does for theirs: a sentence missing from one language, or
 * one that lost a value on the way, would otherwise only be found by somebody
 * reading that language.
 */
class WordsTest {

    private static final Pattern VALUE = Pattern.compile("\\{(\\d+)}");

    @Test
    void outsideAnyWorkTheSentencesAreEnglish() {
        assertThat(Words.say("import.empty")).isEqualTo("The file is empty.");
        assertThat(Words.language()).isEqualTo("en");
    }

    @Test
    void workIsSaidInItsLanguage() {
        String said = Words.in("de", () -> Words.say("import.empty"));

        assertThat(said).isEqualTo(Words.sayIn("de", "import.empty")).isNotEqualTo("The file is empty.");
        // And only for as long as it lasts.
        assertThat(Words.say("import.empty")).isEqualTo("The file is empty.");
    }

    @Test
    void aLanguageWithoutAFileIsEnglish() {
        assertThat(Words.in("ja", () -> Words.say("import.empty"))).isEqualTo("The file is empty.");
        assertThat(Words.in(null, () -> Words.say("import.empty"))).isEqualTo("The file is empty.");
        assertThat(Words.in("../../etc", Words::language)).isEqualTo("en");
    }

    @Test
    void aKeyNobodyWroteIsSaidAsItIsRatherThanThrown() {
        assertThat(Words.say("import.no.such.sentence", 3)).isEqualTo("import.no.such.sentence");
    }

    @Test
    void valuesGoWhereTheSentencePutsThem() {
        assertThat(Words.say("import.line", "12", "no title")).isEqualTo("Line 12: no title");
        // A value is never read as a sentence: braces in it stay as they are.
        assertThat(Words.say("import.line", "{1}", "{0}")).isEqualTo("Line {1}: {0}");
    }

    @Test
    void aCountPicksBetweenOneAndMany() {
        assertThat(Words.say("import.note.undated", 1))
                .isEqualTo("1 row has no date. It will be recorded as watched today.");
        assertThat(Words.say("import.note.undated", 2))
                .isEqualTo("2 rows have no date. They will be recorded as watched today.");
        assertThat(Words.say("import.note.undated", 0L)).startsWith("0 rows have");
    }

    @Test
    void frenchAndPortugueseCountNoneAsOne() {
        String one = Words.sayIn("fr", "import.note.undated", 1);
        assertThat(Words.sayIn("fr", "import.note.undated", 0)).isEqualTo(one.replaceFirst("1", "0"));
        assertThat(Words.sayIn("fr", "import.note.undated", 2)).isNotEqualTo(one.replaceFirst("1", "2"));
        String um = Words.sayIn("pt", "import.note.undated", 1);
        assertThat(Words.sayIn("pt", "import.note.undated", 0)).isEqualTo(um.replaceFirst("1", "0"));
        // German and Spanish do not.
        assertThat(Words.sayIn("de", "import.note.undated", 0))
                .isEqualTo(Words.sayIn("de", "import.note.undated", 5).replaceFirst("5", "0"));
        assertThat(Words.sayIn("es", "import.note.undated", 0))
                .isEqualTo(Words.sayIn("es", "import.note.undated", 5).replaceFirst("5", "0"));
    }

    @Test
    void wholeNumbersAreGroupedAsTheLanguageWritesThem() {
        assertThat(Words.say("import.limit.rows", 300_000)).isEqualTo("more than 300,000 rows");
        assertThat(Words.sayIn("de", "import.limit.rows", 300_000)).contains("300.000");
        // A narrow no-break space in French, as its typography has it.
        assertThat(Words.sayIn("fr", "import.limit.rows", 300_000)).contains("300\u202f000");
        // A number given as text is an id or a line, and is left alone.
        assertThat(Words.say("import.line", "12345", "x")).isEqualTo("Line 12345: x");
    }

    @Test
    void aKeptSentenceIsSaidInTheLanguageOfWhoeverReadsIt() {
        String kept = Words.kept(() -> Words.say("sync.unmatched", 1200, "A, B"));

        assertThat(Words.isKept(kept)).isTrue();
        assertThat(Words.tell(kept)).isEqualTo("1,200 entries could not be matched, including A, B.");
        assertThat(Words.in("de", () -> Words.tell(kept))).isEqualTo(Words.sayIn("de", "sync.unmatched", 1200, "A, B"));
        assertThat(Words.inEnglish(kept)).isEqualTo(Words.tell(kept));
        // The count still picks the form.
        String one = Words.kept(() -> Words.say("sync.unmatched", 1, "A"));
        assertThat(Words.tell(one)).isEqualTo("1 entry could not be matched: A.");
    }

    @Test
    void keptSentencesCanBeJoinedAndPutIntoOneAnother() {
        String kept = Words.kept(() -> String.join(" ", Words.say("sync.more"),
                Words.say("sync.plex.server_unreachable", "NAS, " + Words.say("sync.plex.your_server"))));

        for (String language : allLanguages()) {
            assertThat(Words.tellIn(language, kept)).as(language).isEqualTo(Words.sayIn(language, "sync.more") + " "
                    + Words.sayIn(language, "sync.plex.server_unreachable",
                            "NAS, " + Words.sayIn(language, "sync.plex.your_server")));
        }
        // Passed on inside the work that keeps, it stays kept.
        assertThat(Words.kept(() -> Words.tell(kept))).isEqualTo(kept);
    }

    @Test
    void aTextWithoutAKeptSentenceIsToldAsItIs() {
        assertThat(Words.tell("Trakt could not be reached.")).isEqualTo("Trakt could not be reached.");
        assertThat(Words.tell("")).isEmpty();
        assertThat(Words.tell(null)).isNull();
        assertThat(Words.isKept(null)).isFalse();
    }

    @Test
    void aKeptSentenceThatIsNotWholeIsStillReadable() {
        String kept = Words.kept(() -> Words.say("sync.unmatched", 2, "A, B"));
        for (int end = 0; end <= kept.length(); end++) {
            assertThat(Words.tell(kept.substring(0, end))).as("cut at " + end).doesNotContainPattern("\\p{Cntrl}");
            assertThat(Words.tell(kept.substring(end))).as("from " + end).doesNotContainPattern("\\p{Cntrl}");
        }
        // A value with one of the marks in it, and sentences nested past reason.
        for (String title : List.of("A\u0002B", "A\u0003B", "A\u001fB", "A\u0003B\u0002")) {
            String marked = Words.kept(() -> Words.say("sync.unmatched", 1, title));
            assertThat(Words.tell(marked)).isEqualTo("1 entry could not be matched: AB.");
        }
        String deep = "x";
        for (int i = 0; i < 10; i++) {
            deep = "\u0002sync.catalogue_unreachable\u001ft" + deep + "\u0003";
        }
        assertThat(Words.tell(deep)).doesNotContainPattern("\\p{Cntrl}");
    }

    @Test
    void aNoteCountsOnlyWhileItSaysWhatIsBesideIt() {
        String note = Words.kept(() -> Words.say("sync.more"));
        String english = Words.sayIn("en", "sync.more");

        assertThat(Words.in("de", () -> Words.toldOr(note, english))).isEqualTo(Words.sayIn("de", "sync.more"));
        // Written since by a version that knows only the English column.
        assertThat(Words.in("de", () -> Words.toldOr(note, "Something else."))).isEqualTo("Something else.");
        assertThat(Words.in("de", () -> Words.toldOr(note, null))).isNull();
        assertThat(Words.in("de", () -> Words.toldOr(null, english))).isEqualTo(english);
    }

    @Test
    void everyLanguageHasEverySentenceAndNoneOfItsOwn() {
        Set<String> english = Words.keys("en");
        assertThat(english).isNotEmpty();
        for (String language : Words.LANGUAGES) {
            assertThat(Words.keys(language)).as(language).containsExactlyInAnyOrderElementsOf(english);
        }
    }

    @Test
    void everySentenceTheCodeAsksForIsWritten() throws IOException {
        // A mistyped key would be shown to the user as it is.
        Pattern literal = Pattern.compile("\"((?:import|sync)\\.[a-z_.]*[a-z_])\"");
        Set<String> asked = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                Matcher key = literal.matcher(Files.readString(file));
                while (key.find()) {
                    asked.add(key.group(1));
                }
            }
        }
        assertThat(asked).hasSizeGreaterThan(60)
                .allSatisfy(key -> assertThat(Words.has("en", key)).as(key).isTrue());
    }

    @Test
    void noKeyIsWrittenTwiceInOneFile() throws IOException {
        for (String language : allLanguages()) {
            String name = language.equals("en") ? "words" : "words_" + language;
            long lines = Files.readAllLines(Path.of("src/main/resources/words", name + ".properties")).stream()
                    .filter(line -> line.startsWith("import.") || line.startsWith("sync.")).count();
            assertThat(Words.keys(language)).as(language).hasSize((int) lines);
        }
    }

    @Test
    void aSentenceThatCountsHasBothForms() {
        for (String language : allLanguages()) {
            for (String key : Words.keys(language)) {
                if (key.endsWith(".one")) {
                    String other = key.substring(0, key.length() - 4) + ".other";
                    assertThat(Words.keys(language)).as(language + " " + key).contains(other);
                    assertThat(values(pattern(language, key))).as(language + " " + key)
                            .isEqualTo(values(pattern(language, other)));
                }
                if (key.endsWith(".other") && !key.equals("import.tv_time.kind.other")) {
                    assertThat(Words.keys(language)).as(language + " " + key)
                            .contains(key.substring(0, key.length() - 6) + ".one");
                }
            }
        }
    }

    @Test
    void aTranslationTakesTheValuesOfTheEnglishSentence() {
        for (String language : Words.LANGUAGES) {
            for (String key : Words.keys("en")) {
                assertThat(values(pattern(language, key)))
                        .as(language + " " + key)
                        .isEqualTo(values(pattern("en", key)));
            }
        }
    }

    @Test
    void noSentenceIsEmptyOrLeftInEnglishByMistake() {
        // The same text as English is fine for a name ("IMDb list" is not),
        // so only the long ones are looked at: a sentence of several words
        // that reads the same in two languages was not translated.
        for (String language : Words.LANGUAGES) {
            for (String key : Words.keys("en")) {
                String english = pattern("en", key);
                String translated = pattern(language, key);
                assertThat(translated).as(language + " " + key).isNotBlank();
                if (english.split(" ").length >= 6) {
                    assertThat(translated).as(language + " " + key).isNotEqualTo(english);
                }
            }
        }
    }

    private static List<String> allLanguages() {
        List<String> all = new ArrayList<>(Words.LANGUAGES);
        all.add("en");
        return all;
    }

    /** The sentence as written in the file, values not filled in. */
    private static String pattern(String language, String key) {
        // Asked without values: a place for one is then left as written.
        // A key that ends in .one or .other is asked for by its whole name.
        return Words.sayIn(language, key);
    }

    private static Set<String> values(String pattern) {
        Set<String> values = new TreeSet<>();
        Matcher matcher = VALUE.matcher(pattern);
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }
}

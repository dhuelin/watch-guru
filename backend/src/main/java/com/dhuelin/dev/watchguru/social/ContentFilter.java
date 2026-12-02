package com.dhuelin.dev.watchguru.social;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses handles and names that contain objectionable words.
 *
 * <p>Required by both stores for user-generated content, and the first line
 * only: reports and moderators are the second. The list and how it matches are
 * explained at the top of {@code social/blocked-words.txt}.
 */
@Component
public class ContentFilter {

    private static final String LIST = "social/blocked-words.txt";

    /**
     * Endings that leave the word they are added to as offensive as before.
     * Deliberately few: "y", "er", "es" and "ed" turn "spic" into "Spicy",
     * "Spicer", "spices" and "spiced".
     */
    private static final List<String> SUFFIXES =
            List.of("heads", "head", "ings", "ing", "s");

    private final Set<String> words = new HashSet<>();
    private final Set<String> alone = new HashSet<>();
    private final List<String> anywhere;
    private final Set<String> innocent;

    public ContentFilter() {
        this(load());
    }

    ContentFilter(List<String> entries) {
        List<String> substrings = new ArrayList<>();
        List<String> allowed = new ArrayList<>();
        for (String entry : entries) {
            switch (entry.charAt(0)) {
                case '*' -> substrings.add(normalise(entry.substring(1)));
                case '~' -> alone.add(normalise(entry.substring(1)));
                case '+' -> allowed.add(normalise(entry.substring(1)));
                default -> words.add(normalise(entry));
            }
        }
        this.anywhere = List.copyOf(substrings);
        this.innocent = Set.copyOf(allowed);
    }

    /** Whether {@code text} may be shown to other users. */
    public boolean allows(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        List<String> segments = segments(normalise(text));
        for (String segment : segments) {
            // Letters only, so "F_U_C_K" and "xXfuckXx" are caught. Innocent
            // words that contain a blocked one are taken out first, but only
            // when they stand as a word of their own: "the_therapist" passes,
            // "the_rapist" spells the same letters and does not.
            String letters = withoutInnocent(segment);
            for (String fragment : anywhere) {
                if (letters.contains(fragment)) {
                    return false;
                }
            }
        }
        List<String> all = new ArrayList<>();
        for (String segment : segments) {
            for (String word : segment.split("[^\\p{L}]+")) {
                if (!word.isEmpty()) {
                    all.add(word);
                }
            }
        }
        for (String word : all) {
            if (matches(word, words) || (all.size() == 1 && matches(word, alone))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The text split on spaces, with runs of single characters joined back
     * together: "Nikki Kerr" is two names, "f u c k" is one word spelt out.
     */
    private static List<String> segments(String normalised) {
        List<String> out = new ArrayList<>();
        StringBuilder spelt = new StringBuilder();
        for (String part : normalised.trim().split("\\s+")) {
            if (part.codePointCount(0, part.length()) == 1) {
                spelt.append(part);
                continue;
            }
            if (!spelt.isEmpty()) {
                out.add(spelt.toString());
                spelt.setLength(0);
            }
            out.add(part);
        }
        if (!spelt.isEmpty()) {
            out.add(spelt.toString());
        }
        return out;
    }

    private String withoutInnocent(String segment) {
        StringBuilder rest = new StringBuilder();
        for (String part : segment.split("[^\\p{L}]+")) {
            if (!innocent.contains(part) && !(part.endsWith("s") && innocent.contains(part.substring(0, part.length() - 1)))) {
                rest.append(part);
            }
        }
        return rest.toString();
    }

    private static boolean matches(String word, Set<String> list) {
        if (list.contains(word)) {
            return true;
        }
        for (String suffix : SUFFIXES) {
            if (word.length() > suffix.length() + 2 && word.endsWith(suffix)
                    && list.contains(word.substring(0, word.length() - suffix.length()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lower case, compatibility forms folded (fullwidth and mathematical
     * letters become plain ones), accents stripped, the Cyrillic letters that
     * pass for Latin ones swapped back, and the usual digits-for-letters
     * undone, so "Ƒ4GG0T", "ｆｕｃｋ" and "fцck" all read as what they mean.
     */
    static String normalise(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(folded.length());
        for (char c : folded.toCharArray()) {
            out.append(switch (c) {
                case '0', 'о' -> 'o';
                case '1', '!', 'і' -> 'i';
                case '3', 'е' -> 'e';
                case '4', '@', 'а' -> 'a';
                case '5', '$', 'ѕ' -> 's';
                case '7', 'т' -> 't';
                case 'ß' -> 's';
                case 'с' -> 'c';
                case 'р' -> 'p';
                case 'у' -> 'y';
                case 'ц' -> 'u';
                case 'х' -> 'x';
                case 'к' -> 'k';
                case 'н' -> 'h';
                case 'в' -> 'b';
                case 'м' -> 'm';
                default -> c;
            });
        }
        return out.toString();
    }

    private static List<String> load() {
        try (InputStream in = new ClassPathResource(LIST).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + LIST, e);
        }
    }
}

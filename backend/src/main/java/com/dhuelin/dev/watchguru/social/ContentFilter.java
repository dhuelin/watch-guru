package com.dhuelin.dev.watchguru.social;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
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

    private final Set<String> words = new HashSet<>();
    private final List<String> anywhere;

    public ContentFilter() {
        this(load());
    }

    ContentFilter(List<String> entries) {
        java.util.ArrayList<String> substrings = new java.util.ArrayList<>();
        for (String entry : entries) {
            if (entry.startsWith("*")) {
                substrings.add(normalise(entry.substring(1)));
            } else {
                words.add(normalise(entry));
            }
        }
        this.anywhere = List.copyOf(substrings);
    }

    /** Whether {@code text} may be shown to other users. */
    public boolean allows(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        String normalised = normalise(text);
        String letters = normalised.replaceAll("[^\\p{L}]", "");
        for (String fragment : anywhere) {
            if (letters.contains(fragment)) {
                return false;
            }
        }
        for (String word : normalised.split("[^\\p{L}]+")) {
            if (!word.isEmpty() && words.contains(word)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Lower case, accents stripped, and the usual digits-for-letters undone,
     * so "Ƒ4GG0T" and "faggot" are the same string.
     */
    static String normalise(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lower.length());
        for (char c : lower.toCharArray()) {
            out.append(switch (c) {
                case '0' -> 'o';
                case '1', '!' -> 'i';
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '$' -> 's';
                case '7' -> 't';
                case 'ß' -> 's';
                default -> c;
            });
        }
        String decomposed = Normalizer.normalize(out, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}", "");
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

package com.dhuelin.dev.watchguru.common;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Supplier;

/**
 * What the server writes for a person to read, in the language their app
 * shows (#424).
 *
 * <p>Most of what the apps show is theirs: they map a status to a sentence
 * of their own. A few texts only the server can write, because only it knows
 * what happened: what an import found in a file, why a row could not be
 * matched, why a sync stopped. Those were English for everybody.
 *
 * <p>The sentences are in {@code words/words.properties} (English) and one
 * file per language beside it, {@code words_de.properties} and so on. A
 * sentence takes its values as {@code {0}}, {@code {1}}. One that counts
 * something comes in two forms, {@code key.one} and {@code key.other}, and
 * the first number given picks between them by the language's own rule.
 * Whole numbers are written with the language's grouping, so a value that is
 * a number only by its looks (an id, a line of a file) is given as text.
 *
 * <p>Deliberately not {@link java.text.MessageFormat}: its apostrophes need
 * doubling, and doubling twice inside a plural, which French would get wrong
 * sooner or later.
 *
 * <p>The language is the request's, set once around the work by
 * {@link #in(String, Supplier)} and read wherever a sentence is made, so the
 * readers of a file need not pass it along. Outside any such work the
 * sentences are English, which is also what a missing translation falls
 * back to.
 */
public final class Words {

    /** The languages with a file of their own. English is the one they fall back to. */
    public static final List<String> LANGUAGES = List.of("de", "es", "fr", "pt");

    private static final String ENGLISH = "en";

    /** Languages where none and one take the singular: "0 film", "1 film", "2 films". */
    private static final Set<String> ONE_FROM_ZERO = Set.of("fr", "pt");

    private static final ScopedValue<String> LANGUAGE = ScopedValue.newInstance();

    private static final Map<String, Map<String, String>> SENTENCES = load();

    private Words() {
    }

    /**
     * Runs the work with everything it says in this language.
     *
     * @param language an ISO 639-1 code; null or one without a file means English
     */
    public static <T> T in(String language, Supplier<T> work) {
        return ScopedValue.where(LANGUAGE, known(language)).call(work::get);
    }

    /** The language of the work under way. */
    public static String language() {
        return LANGUAGE.isBound() ? LANGUAGE.get() : ENGLISH;
    }

    /** The sentence under this key, in the language of the work under way. */
    public static String say(String key, Object... with) {
        return sayIn(language(), key, with);
    }

    /** The sentence under this key in a language given by name. */
    public static String sayIn(String language, String key, Object... with) {
        String in = known(language);
        String pattern = pattern(in, key, with);
        if (pattern == null) {
            pattern = pattern(ENGLISH, key, with);
        }
        if (pattern == null) {
            // A key nobody wrote a sentence for. Said as it is rather than
            // thrown: a line of a preview is not worth failing an import.
            return key;
        }
        return filled(pattern, in, with);
    }

    /** Whether a sentence, or its two forms, exists under this key in this language. */
    static boolean has(String language, String key) {
        Map<String, String> sentences = SENTENCES.getOrDefault(language, Map.of());
        return sentences.containsKey(key) || sentences.containsKey(key + ".other");
    }

    /** The keys of a language's file, as written. */
    static Set<String> keys(String language) {
        return SENTENCES.getOrDefault(language, Map.of()).keySet();
    }

    private static String known(String language) {
        return language != null && SENTENCES.containsKey(language) ? language : ENGLISH;
    }

    private static String pattern(String language, String key, Object[] with) {
        Map<String, String> sentences = SENTENCES.get(language);
        String whole = sentences.get(key);
        if (whole != null) {
            return whole;
        }
        return sentences.get(key + (one(language, with) ? ".one" : ".other"));
    }

    /** Whether the first number among the values takes the singular in this language. */
    private static boolean one(String language, Object[] with) {
        for (Object value : with) {
            if (value instanceof Number number) {
                long count = number.longValue();
                return ONE_FROM_ZERO.contains(language) ? count == 0 || count == 1 : count == 1;
            }
        }
        return false;
    }

    private static String filled(String pattern, String language, Object[] with) {
        if (with.length == 0 || pattern.indexOf('{') < 0) {
            return pattern;
        }
        NumberFormat numbers = null;
        StringBuilder said = new StringBuilder(pattern.length() + 32);
        int at = 0;
        while (at < pattern.length()) {
            int open = pattern.indexOf('{', at);
            int close = open < 0 ? -1 : pattern.indexOf('}', open);
            Integer index = close < 0 ? null : index(pattern, open + 1, close);
            if (index == null || index >= with.length) {
                // No place for a value: the rest is said as written.
                int next = open < 0 ? pattern.length() : open + 1;
                said.append(pattern, at, next);
                at = next;
                continue;
            }
            said.append(pattern, at, open);
            Object value = with[index];
            if (value instanceof Integer || value instanceof Long) {
                if (numbers == null) {
                    numbers = NumberFormat.getIntegerInstance(Locale.forLanguageTag(language));
                }
                said.append(numbers.format(((Number) value).longValue()));
            } else {
                said.append(value);
            }
            at = close + 1;
        }
        return said.toString();
    }

    /** The number between the braces, or null when it is not one. */
    private static Integer index(String pattern, int from, int to) {
        if (from == to || to - from > 2) {
            return null;
        }
        int index = 0;
        for (int i = from; i < to; i++) {
            char c = pattern.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            index = index * 10 + (c - '0');
        }
        return index;
    }

    private static Map<String, Map<String, String>> load() {
        Map<String, Map<String, String>> all = new HashMap<>();
        all.put(ENGLISH, read("/words/words.properties"));
        for (String language : LANGUAGES) {
            all.put(language, read("/words/words_" + language + ".properties"));
        }
        return Map.copyOf(all);
    }

    private static Map<String, String> read(String resource) {
        Properties properties = new Properties();
        try (InputStream in = Words.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing " + resource);
            }
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, String> sentences = new HashMap<>();
        properties.forEach((key, value) -> sentences.put((String) key, (String) value));
        return Map.copyOf(sentences);
    }
}

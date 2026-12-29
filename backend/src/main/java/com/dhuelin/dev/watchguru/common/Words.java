package com.dhuelin.dev.watchguru.common;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.ArrayList;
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
 * <p>Some sentences are made by a job, long before anybody reads them and
 * with no request to say in which language: what a sync says on a
 * connection. Work inside {@link #kept(Supplier)} says them as a key with
 * its values instead, a text that can be joined, stored and passed on like
 * any other, and {@link #tell(String)} puts it into words for whoever reads
 * it (#540).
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

    /** The language of work whose sentences are kept rather than said. */
    private static final String KEPT = "kept";

    // A kept sentence: OPEN key (NEXT kind value)* CLOSE, where the kind is
    // NUMBER or TEXT and a text may hold kept sentences of its own. Control
    // characters, so nothing a title or a sentence is written with means
    // anything here; Postgres stores them.
    private static final char OPEN = '\u0002';
    private static final char CLOSE = '\u0003';
    private static final char NEXT = '\u001f';
    private static final char NUMBER = 'n';
    private static final char TEXT = 't';
    /** Sentences inside sentences; what is deeper is not one of ours. */
    private static final int DEEPEST = 4;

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

    /**
     * Runs the work with everything it says kept, for {@link #tell(String)}
     * to say later. What is said in there is not fit to read: a line of the
     * log takes it through {@link #inEnglish(String)}.
     */
    public static <T> T kept(Supplier<T> work) {
        return ScopedValue.where(LANGUAGE, KEPT).call(work::get);
    }

    /** Whether a text holds a kept sentence. */
    public static boolean isKept(String text) {
        return text != null && text.indexOf(OPEN) >= 0;
    }

    /**
     * Puts the kept sentences in a text into the language of the work under
     * way. Text around them stays as it is; so does everything inside
     * {@link #kept(Supplier)}, where nothing is said yet.
     */
    public static String tell(String text) {
        return KEPT.equals(language()) ? text : tellIn(language(), text);
    }

    /** As {@link #tell(String)}, in a language given by name. */
    public static String tellIn(String language, String text) {
        return text == null ? null : tellIn(known(language), text, 0);
    }

    /** A text for a place that is read in English: the log, or a column older than kept sentences. */
    public static String inEnglish(String text) {
        return tellIn(ENGLISH, text);
    }

    /**
     * A stored sentence in the language of the work under way, where the kept
     * form still says what the English one beside it says; else the English.
     */
    public static String toldOr(String kept, String english) {
        return kept != null && inEnglish(kept).equals(english) ? tell(kept) : english;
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
        if (KEPT.equals(language)) {
            return keep(key, with);
        }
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

    private static String keep(String key, Object[] with) {
        StringBuilder kept = new StringBuilder().append(OPEN).append(key);
        for (Object value : with) {
            boolean number = value instanceof Integer || value instanceof Long;
            kept.append(NEXT).append(number ? NUMBER : TEXT).append(number ? value : whole(String.valueOf(value)));
        }
        return kept.append(CLOSE).toString();
    }

    /**
     * A value as it may stand in a kept sentence. Titles and names of servers
     * come from outside: one with a stray mark in it would close or cut the
     * sentence around it, so a value whose marks do not pair up loses them.
     */
    private static String whole(String value) {
        int inside = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == OPEN) {
                inside++;
            } else if (c == CLOSE ? --inside < 0 : c == NEXT && inside == 0) {
                return unmarked(value);
            }
        }
        return inside == 0 ? value : unmarked(value);
    }

    private static String tellIn(String language, String text, int depth) {
        StringBuilder told = new StringBuilder(text.length() + 64);
        int at = 0;
        while (at < text.length()) {
            int open = text.indexOf(OPEN, at);
            int close = open < 0 || depth >= DEEPEST ? -1 : closing(text, open);
            if (close < 0) {
                // No sentence left, or one cut short: said without its marks.
                told.append(unmarked(text.substring(at)));
                break;
            }
            told.append(unmarked(text.substring(at, open)));
            told.append(tellOne(language, text.substring(open + 1, close), depth));
            at = close + 1;
        }
        return told.toString();
    }

    private static String tellOne(String language, String kept, int depth) {
        List<String> parts = parts(kept);
        Object[] with = new Object[parts.size() - 1];
        for (int i = 0; i < with.length; i++) {
            String part = parts.get(i + 1);
            String value = part.isEmpty() ? "" : part.substring(1);
            with[i] = !part.isEmpty() && part.charAt(0) == NUMBER ? number(value) : tellIn(language, value, depth + 1);
        }
        return sayIn(language, unmarked(parts.getFirst()), with);
    }

    private static Object number(String digits) {
        try {
            return Long.valueOf(digits);
        } catch (NumberFormatException e) {
            return unmarked(digits);
        }
    }

    /** Where the sentence opened here is closed, or -1. */
    private static int closing(String text, int open) {
        int inside = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == OPEN) {
                inside++;
            } else if (c == CLOSE && --inside == 0) {
                return i;
            }
        }
        return -1;
    }

    /** The key and the values, split where no inner sentence is open. */
    private static List<String> parts(String kept) {
        List<String> parts = new ArrayList<>();
        int inside = 0;
        int from = 0;
        for (int i = 0; i < kept.length(); i++) {
            char c = kept.charAt(i);
            if (c == OPEN) {
                inside++;
            } else if (c == CLOSE) {
                inside--;
            } else if (c == NEXT && inside == 0) {
                parts.add(kept.substring(from, i));
                from = i + 1;
            }
        }
        parts.add(kept.substring(from));
        return parts;
    }

    private static String unmarked(String text) {
        return text.replaceAll("[" + OPEN + CLOSE + NEXT + "]", "");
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

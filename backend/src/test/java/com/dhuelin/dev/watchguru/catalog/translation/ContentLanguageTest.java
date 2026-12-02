package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.config.TmdbProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading the language the catalogue should answer in.
 *
 * <p>The header comes from a client, so everything here is about what is
 * ignored: the canonical language in any spelling, wildcards, and anything
 * that is not a language at all. Each of those must mean "English", never an
 * error and never a new language with rows of its own.
 */
class ContentLanguageTest {

    private final ContentLanguage language = new ContentLanguage(new TmdbProperties(
            "https://api.themoviedb.org/3", "https://image.tmdb.org/t/p", "token", "en-US", "US",
            Duration.ofSeconds(2), Duration.ofSeconds(5), null, null, null));

    @Test
    @DisplayName("the app's language, reduced to its primary subtag")
    void primarySubtag() {
        assertThat(language.fromHeader("de")).contains("de");
        assertThat(language.fromHeader("de-AT")).contains("de");
        assertThat(language.fromHeader("DE-de")).contains("de");
    }

    @Test
    @DisplayName("only the first preference counts, because that is the language the app is showing")
    void firstPreferenceOnly() {
        assertThat(language.fromHeader("de-CH, fr;q=0.8, en;q=0.5")).contains("de");
        assertThat(language.fromHeader("en-GB, de;q=0.9")).isEmpty();
        assertThat(language.fromHeader("fr;q=0.4, de;q=0.9")).contains("de");
    }

    @Test
    @DisplayName("the canonical language in any spelling means no overlay")
    void canonicalIsEmpty() {
        assertThat(language.canonical()).isEqualTo("en");
        assertThat(language.fromHeader("en")).isEmpty();
        assertThat(language.fromHeader("en-US")).isEmpty();
        assertThat(language.requestedOrCurrent("en-GB")).isEmpty();
    }

    @Test
    @DisplayName("nothing that is not a language gets through, and nothing fails")
    void junkIsIgnored() {
        assertThat(language.fromHeader(null)).isEmpty();
        assertThat(language.fromHeader("")).isEmpty();
        assertThat(language.fromHeader("*")).isEmpty();
        assertThat(language.fromHeader("xx")).isEmpty();
        assertThat(language.fromHeader("x".repeat(500))).isEmpty();
        assertThat(language.fromHeader("de;q=banana")).isEmpty();
        assertThat(language.fromHeader("de\r\nX-Injected: 1")).isEmpty();
    }

    @Test
    @DisplayName("an explicit parameter wins over the header, in either spelling")
    void parameterWins() {
        assertThat(language.requestedOrCurrent("de-DE")).contains("de");
        assertThat(language.requestedOrCurrent("pt_BR")).contains("pt");
        assertThat(language.requestedOrCurrent("  ")).isEmpty();
    }

    @Test
    @DisplayName("an episode placeholder never replaces a real name")
    void episodePlaceholders() {
        assertThat(TranslationService.episodeName("Folge 4", "Ozymandias", 4)).isNull();
        assertThat(TranslationService.episodeName("Folge 4", "Episode 4", 4)).isEqualTo("Folge 4");
        assertThat(TranslationService.episodeName("Folge 4", null, 4)).isEqualTo("Folge 4");
        assertThat(TranslationService.episodeName("Der Anfang", "Pilot", 1)).isEqualTo("Der Anfang");
        // Two words ending in a different number is a real title.
        assertThat(TranslationService.episodeName("Kapitel 9", "Chapter Nine", 4)).isEqualTo("Kapitel 9");
        assertThat(TranslationService.episodeName("  ", "Pilot", 1)).isNull();
    }
}

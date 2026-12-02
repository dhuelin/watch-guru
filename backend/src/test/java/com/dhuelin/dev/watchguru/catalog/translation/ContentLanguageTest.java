package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.config.CatalogProperties;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.List;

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
            Duration.ofSeconds(2), Duration.ofSeconds(5), null, null, null),
            new CatalogProperties(Duration.ofDays(7), Duration.ofDays(1), List.of("de", "fr-CA")));

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    private void requestWithHeader(String acceptLanguage) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Accept-Language", acceptLanguage);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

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
    @DisplayName("only the languages the server offers, so a client cannot make it translate into every one")
    void onlyOfferedLanguages() {
        assertThat(language.fromHeader("fr")).contains("fr");
        assertThat(language.fromHeader("es")).isEmpty();
        assertThat(language.fromHeader("ja-JP")).isEmpty();
        assertThat(language.requestedOrCurrent("it")).isEmpty();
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
        requestWithHeader("fr");
        assertThat(language.ofCurrentRequest()).contains("fr");
        assertThat(language.requestedOrCurrent("de-DE")).contains("de");
        assertThat(language.requestedOrCurrent("de_AT")).contains("de");
        assertThat(language.requestedOrCurrent("en")).isEmpty();
        // No parameter: the header decides.
        assertThat(language.requestedOrCurrent("  ")).contains("fr");
        assertThat(language.requestedOrCurrent(null)).contains("fr");
    }

    @Test
    @DisplayName("an episode placeholder never replaces a real name")
    void episodePlaceholders() {
        assertThat(TranslationService.episodeName("Folge 4", "Ozymandias", 4)).isNull();
        assertThat(TranslationService.episodeName("Folge 4", "Episode 4", 4)).isEqualTo("Folge 4");
        assertThat(TranslationService.episodeName("Folge 4", null, 4)).isEqualTo("Folge 4");
        assertThat(TranslationService.episodeName("Der Anfang", "Pilot", 1)).isEqualTo("Der Anfang");
        assertThat(TranslationService.episodeName("Épisode 4", "Ozymandias", 4)).isNull();
        // A real name that happens to end in its number is not a placeholder.
        assertThat(TranslationService.episodeName("Teil 2", "Part Two", 2)).isEqualTo("Teil 2");
        assertThat(TranslationService.episodeName("Kapitel 9", "Chapter Nine", 4)).isEqualTo("Kapitel 9");
        assertThat(TranslationService.episodeName("  ", "Pilot", 1)).isNull();
    }
}

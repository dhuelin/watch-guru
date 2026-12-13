package com.dhuelin.dev.watchguru.provider.tmdb;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TmdbLanguageTest {

    @Test
    @DisplayName("Portuguese is asked for as Brazilian Portuguese")
    void portugueseIsBrazilian() {
        assertThat(TmdbMetadataProvider.tmdbLanguage("pt", "en-US")).isEqualTo("pt-BR");
        assertThat(TmdbMetadataProvider.tmdbLanguage("PT", "en-US")).isEqualTo("pt-BR");
    }

    @Test
    @DisplayName("other languages pass through, and none means the default")
    void otherLanguages() {
        assertThat(TmdbMetadataProvider.tmdbLanguage("fr", "en-US")).isEqualTo("fr");
        assertThat(TmdbMetadataProvider.tmdbLanguage("pt-PT", "en-US")).isEqualTo("pt-PT");
        assertThat(TmdbMetadataProvider.tmdbLanguage(null, "en-US")).isEqualTo("en-US");
        assertThat(TmdbMetadataProvider.tmdbLanguage(" ", "en-US")).isEqualTo("en-US");
    }
}

package com.dhuelin.dev.watchguru.catalog.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Which titles the apps file under Anime (#263). */
class AnimeTest {

    @Test
    void japaneseAnimationIsAnime() {
        assertThat(Anime.is(List.of(10759L, 16L), "ja")).isTrue();
    }

    @Test
    void animationFromElsewhereIsNot() {
        assertThat(Anime.is(List.of(16L), "en")).isFalse();
        assertThat(Anime.is(List.of(16L), null)).isFalse();
    }

    @Test
    void liveActionJapaneseIsNot() {
        assertThat(Anime.is(List.of(18L), "ja")).isFalse();
        assertThat(Anime.is(null, "ja")).isFalse();
    }

    @Test
    void aStoredTitle() {
        Title title = new Title(1L, TitleType.TV_SERIES, "Frieren");
        title.setOriginalLanguage("ja");
        assertThat(Anime.is(title)).isFalse();
        title.getGenres().add(new Genre(16L, "Animation"));
        assertThat(Anime.is(title)).isTrue();
    }
}

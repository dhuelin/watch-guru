package com.dhuelin.dev.watchguru.social;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ContentFilterTest {

    private final ContentFilter filter = new ContentFilter();

    @ParameterizedTest
    @ValueSource(strings = {"fuck", "xXfuckXx", "F_U_C_K", "Fück", "f4gg0t", "hurensohn99", "Dumb Ass",
            "shit_happens", "Hure", "N1GGER", "bitches", "bullshit", "dickhead", "xxbitchxx", "ｆｕｃｋ",
            "\uD835\uDC1F\uD835\uDC2E\uD835\uDC1C\uD835\uDC24", "fцck", "f u c k", "dick", "Coon",
            "wanking", "shitheads", "Scunthorpe cunt", "the_rapist"})
    void refusesObjectionableNames(String name) {
        assertThat(filter.allows(name)).as(name).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Scunthorpe", "Charles Dickens", "Hancock", "classic_films", "assassin",
            "Bassist", "Cockpit Crew", "Arschbombe? nein, Wasserball", "Jürgen", "walter_white", "Max 1955", "",
            "the_therapist", "Anna the therapist", "therapists_unite", "Nikki Kerr", "Nick Ikeda", "Kikeriki", "Margaret Ardley",
            "Dick Van Dyke", "Carrie Coon", "dick_van_dyke", "Spicy Ramen", "Phil Spicer", "fire_retardant",
            "Иван Петров", "A B Smith"})
    void keepsInnocentOnes(String name) {
        assertThat(filter.allows(name)).as(name).isTrue();
    }

    @Test
    void readsTheBundledList() {
        assertThat(new ContentFilter().allows("wichser")).isFalse();
    }
}

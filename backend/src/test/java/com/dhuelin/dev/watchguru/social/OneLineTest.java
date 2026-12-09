package com.dhuelin.dev.watchguru.social;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** What names and notes keep of the format characters typed into them. */
class OneLineTest {

    @Test
    @DisplayName("an emoji built with zero-width joiners stays whole")
    void emojiSequencesSurvive() {
        String family = "👨‍👩‍👧"; // man ZWJ woman ZWJ girl
        String technologist = "👩‍💻";
        String technologistMedium = "\uD83D\uDC69\uD83C\uDFFD\u200D\uD83D\uDCBB"; // skin tone, then ZWJ
        assertThat(SocialService.oneLine(technologistMedium)).isEqualTo(technologistMedium);
        String rainbowFlag = "🏳️‍🌈"; // white flag VS16 ZWJ rainbow
        assertThat(SocialService.oneLine("We " + family + " " + technologist + " " + rainbowFlag))
                .isEqualTo("We " + family + " " + technologist + " " + rainbowFlag);
    }

    @Test
    @DisplayName("format characters between letters still go, so they cannot hide a word or fake a direction")
    void formatCharactersOut() {
        assertThat(SocialService.oneLine("ba‍d wo​rd")).isEqualTo("bad word");
        assertThat(SocialService.oneLine("‮evil")).isEqualTo("evil");
        assertThat(SocialService.oneLine("👨‍x")).isEqualTo("👨x");
    }
}

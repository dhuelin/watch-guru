package com.dhuelin.dev.watchguru.streaming.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which names are another service again (#537), in the shapes TMDB uses for
 * them, and which only look close.
 */
class StreamingServiceDuplicateTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "Paramount Plus Amazon Channel",
            "Shudder Amazon Channel",
            "MGM Plus Amazon Channels",
            "AMC Plus Apple TV Channel ",
            "Paramount Plus Apple TV Channel",
            "Starz Roku Premium Channel",
            "Netflix basic with Ads",
            "Netflix Standard with Ads",
            "Amazon Prime Video with Ads",
    })
    void duplicates(String name) {
        assertThat(StreamingServicePicker.isDuplicate(name)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Netflix",
            "Amazon Prime Video",
            "Amazon Video",
            "Apple TV",
            "Apple TV Plus",
            "Roku",
            "YouTube",
            "Discovery Channel",
            "History Channel",
            "Sky Go",
    })
    void services(String name) {
        assertThat(StreamingServicePicker.isDuplicate(name)).isFalse();
    }
}

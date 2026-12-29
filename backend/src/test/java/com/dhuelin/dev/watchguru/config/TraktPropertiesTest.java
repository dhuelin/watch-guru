package com.dhuelin.dev.watchguru.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Trakt's three addresses as settings: what is given, what is left out, what is wrong. */
class TraktPropertiesTest {

    private static TraktProperties bound(Map<String, String> settings) {
        return new Binder(new MapConfigurationPropertySource(settings))
                .bind("watch-guru.trakt", TraktProperties.class)
                .orElseGet(() -> new Binder(new MapConfigurationPropertySource(Map.of("watch-guru.trakt.client-id", "")))
                        .bind("watch-guru.trakt", TraktProperties.class).get());
    }

    private static TraktProperties with(String baseUrl, String authBaseUrl, String authorizeUrl) {
        return new TraktProperties("id", "secret", baseUrl, authBaseUrl, authorizeUrl, "", 100, 20,
                Duration.ofMinutes(10), Duration.ofSeconds(5), Duration.ofSeconds(15), "watchguru://trakt/callback",
                200, Duration.ofSeconds(1), Duration.ofHours(24));
    }

    @Test
    @DisplayName("a client id alone is enough: Trakt issues new applications no secret (#556)")
    void configuredWithoutASecret() {
        TraktProperties properties = bound(Map.of("watch-guru.trakt.client-id", "id"));

        assertThat(properties.isConfigured()).isTrue();
        assertThat(properties.hasClientSecret()).isFalse();
        assertThat(bound(Map.of("watch-guru.trakt.client-id", "id", "watch-guru.trakt.client-secret", "s"))
                .hasClientSecret()).isTrue();
        assertThat(bound(Map.of("watch-guru.trakt.client-id", " ", "watch-guru.trakt.client-secret", "s"))
                .isConfigured()).isFalse();
    }

    @Test
    @DisplayName("nothing set means Trakt's two hosts of today")
    void defaults() {
        TraktProperties properties = bound(Map.of("watch-guru.trakt.client-id", "id"));

        assertThat(properties.baseUrl()).isEqualTo("https://api.trakt.tv");
        assertThat(properties.authBaseUrl()).isEqualTo("https://auth.trakt.tv");
        assertThat(properties.authorizeUrl()).isEqualTo("https://auth.trakt.tv/oauth/authorize");
    }

    @Test
    @DisplayName("an empty setting counts as not set, not as an empty address")
    void emptyIsNotSet() {
        // What an environment variable that exists but is empty arrives as.
        TraktProperties properties = bound(Map.of(
                "watch-guru.trakt.base-url", "",
                "watch-guru.trakt.auth-base-url", "  ",
                "watch-guru.trakt.authorize-url", ""));

        assertThat(properties.baseUrl()).isEqualTo("https://api.trakt.tv");
        assertThat(properties.authBaseUrl()).isEqualTo("https://auth.trakt.tv");
        assertThat(properties.authorizeUrl()).isEqualTo("https://auth.trakt.tv/oauth/authorize");
    }

    @Test
    @DisplayName("spaces around an address and a closing slash are dropped")
    void tidiesAddresses() {
        TraktProperties properties = with(" https://api.example.test/ ", "https://auth.example.test//",
                "\thttps://auth.example.test/oauth/authorize\n");

        assertThat(properties.baseUrl()).isEqualTo("https://api.example.test");
        assertThat(properties.authBaseUrl()).isEqualTo("https://auth.example.test");
        assertThat(properties.authorizeUrl()).isEqualTo("https://auth.example.test/oauth/authorize");
    }

    @Test
    @DisplayName("something that is no web address stops the start-up, naming the setting")
    void refusesWhatIsNoAddress() {
        assertThatThrownBy(() -> with("https://api.trakt.tv", "auth.trakt.tv", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("watch-guru.trakt.auth-base-url");
        assertThatThrownBy(() -> with("ftp://api.trakt.tv", "", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("watch-guru.trakt.base-url");
        assertThatThrownBy(() -> with("", "", "https://auth trakt tv/oauth/authorize"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("watch-guru.trakt.authorize-url");
    }
}

package com.dhuelin.dev.watchguru.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** Two files say how long stopping may take, and only one of them can be tried here (#451). */
class ShutdownTest {

    @Test
    @DisplayName("Fly waits longer than the app gives its running requests")
    void flyWaitsForRunningRequests() throws IOException {
        Object app = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yaml")).stream()
                .map(source -> source.getProperty("spring.lifecycle.timeout-per-shutdown-phase"))
                .filter(java.util.Objects::nonNull).findFirst().orElseThrow();
        String fly = Files.readString(Path.of("fly.toml"));
        Matcher timeout = Pattern.compile("(?m)^kill_timeout = (\\d+)$").matcher(fly);

        assertThat(timeout.find()).isTrue();
        assertThat(Duration.ofSeconds(Long.parseLong(timeout.group(1))))
                .isGreaterThanOrEqualTo(DurationStyle.detectAndParse(app.toString()).plusSeconds(5));
        assertThat(fly).containsPattern("(?m)^kill_signal = \"SIGTERM\"$");
    }
}

package com.dhuelin.dev.watchguru.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** How a moment arrives on the wire from either app. */
class QueryInstantConverterTest {

    private final QueryInstantConverter converter = new QueryInstantConverter();

    @Test
    @DisplayName("what Android sends is read back, with and without seconds")
    void asAndroidWritesIt() {
        for (String moment : new String[] {
                "2026-01-01T12:00:00Z", "2026-01-01T12:00:05Z", "2026-01-01T12:00:05.123456Z"}) {
            String sent = OffsetDateTime.parse(moment).toString();
            assertThat(converter.convert(sent)).isEqualTo(Instant.parse(moment));
        }
        assertThat(converter.convert("2026-01-01T12:00Z")).isEqualTo(Instant.parse("2026-01-01T12:00:00Z"));
    }

    @Test
    @DisplayName("what the iPhone sends is read, and an offset is honoured")
    void millisecondsAndOffsets() {
        assertThat(converter.convert("2026-01-01T12:00:00.000Z")).isEqualTo(Instant.parse("2026-01-01T12:00:00Z"));
        assertThat(converter.convert("2026-01-01T14:00+02:00")).isEqualTo(Instant.parse("2026-01-01T12:00:00Z"));
    }

    @Test
    @DisplayName("nonsense and far-off years are refused, an empty value is none")
    void refusals() {
        assertThatThrownBy(() -> converter.convert("noon")).isInstanceOf(DateTimeParseException.class);
        assertThatThrownBy(() -> converter.convert("+999999999-12-31T00:00Z"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(converter.convert(" ")).isNull();
    }
}

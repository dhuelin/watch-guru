package com.dhuelin.dev.watchguru.config;

import org.springframework.core.convert.converter.Converter;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * Reads an {@code Instant} query parameter as both apps write one.
 *
 * <p>Android sends an {@code OffsetDateTime} as its {@code toString}, which
 * leaves the seconds out when they are zero: {@code 2026-01-01T20:00Z}.
 * {@code Instant.parse}, which Spring would use, refuses that, and a viewing
 * at a full minute is common: an import without a time puts it at noon.
 */
@Component
public class QueryInstantConverter implements Converter<String, Instant> {

    @Override
    public Instant convert(@NonNull String source) {
        String value = source.trim();
        if (value.isEmpty()) {
            return null;
        }
        OffsetDateTime moment = OffsetDateTime.parse(value);
        // Outside of what the database keeps and date arithmetic can hold.
        if (moment.getYear() < 1 || moment.getYear() > 9999) {
            throw new IllegalArgumentException("Not a year of this calendar: " + moment.getYear());
        }
        return moment.toInstant();
    }
}

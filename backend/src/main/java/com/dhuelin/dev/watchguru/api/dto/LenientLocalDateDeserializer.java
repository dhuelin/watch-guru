package com.dhuelin.dev.watchguru.api.dto;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * Reads a date that arrives as a date, or as a date-time.
 *
 * <p>Not leniency for its own sake. The Swift client is generated from this
 * project's own OpenAPI document, and the generator maps every date to
 * {@code Date} and encodes all of them with an ISO-8601 date-time formatter --
 * so an import row dated {@code 2024-01-15} leaves the phone as
 * {@code 2024-01-15T00:00:00.000Z} and a strict {@code LocalDate} parser
 * answers 400. The Kotlin client sends a plain date. Both are correct clients of the
 * same document, so the server takes both rather than making one of them wrong.
 *
 * <p>The time is discarded, deliberately: it is an artefact of the encoding,
 * not something the user typed. Which day they meant is already the only
 * question a date-only field asks. A date-time with an offset is the day it
 * names at that offset, and one without an offset the day it names.
 *
 * <p>A Jackson 3 class ({@code tools.jackson}), like the mapper that reads the
 * requests. As a Jackson 2 class it compiled and was never asked (#528): the
 * mapper does not look at a Jackson 2 annotation.
 */
public class LenientLocalDateDeserializer extends ValueDeserializer<LocalDate> {

    @Override
    public LocalDate deserialize(JsonParser parser, DeserializationContext context) {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            // A number, an array, an object, true or false: no date in any shape.
            return (LocalDate) context.handleUnexpectedToken(LocalDate.class, parser);
        }
        String text = parser.getString();
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        try {
            // By the look of it rather than by trying each shape in turn:
            // a parse that fails throws, and every date from an iPhone would
            // otherwise fail once before it is read.
            if (trimmed.indexOf('T') < 0 && trimmed.indexOf('t') < 0) {
                return LocalDate.parse(trimmed);
            }
            try {
                return OffsetDateTime.parse(trimmed).toLocalDate();
            } catch (DateTimeParseException withoutAnOffset) {
                return LocalDateTime.parse(trimmed).toLocalDate();
            }
        } catch (DateTimeParseException notADate) {
            // A mapping error, which the API answers with 400 like any other
            // value of the wrong shape.
            throw context.weirdStringException(trimmed, LocalDate.class, "not a date or a date-time");
        }
    }
}

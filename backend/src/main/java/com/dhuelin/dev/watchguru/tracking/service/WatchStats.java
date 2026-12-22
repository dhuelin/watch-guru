package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Aggregated view of everything a user has watched.
 *
 * @param currentStreakDays consecutive days up to today with at least one viewing
 * @param longestStreakDays longest such run in the whole history
 * @param byDay             every day with a viewing in the last
 *                          {@value StatsService#DAYS_OF_ACTIVITY} days, oldest first,
 *                          whatever the period: the activity grid always shows
 *                          the same half year. Optional in the schema so a client
 *                          built against a server without it still decodes
 * @param anime             what of the period was anime (#263), label "anime":
 *                          viewings and minutes; the apps show it only when
 *                          there is some. Optional in the schema, as above
 */
public record WatchStats(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long totalMinutes,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long totalMovieViewings,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long totalEpisodeViewings,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long distinctTitles,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long minutesLast30Days,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long minutesLast365Days,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int currentStreakDays,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int longestStreakDays,
        Instant firstWatchedAt,
        Instant lastWatchedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Map<WatchStatus, Long> byStatus,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Bucket> byGenre,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Bucket> byService,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Bucket> topTitles,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<MonthBucket> byMonth,
        @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) List<DayBucket> byDay,
        @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) Bucket anime
) {
    /** A named slice of the history. */
    public record Bucket(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String label,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long viewings,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long minutes) {
    }

    /** One calendar month of viewing. */
    public record MonthBucket(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int year,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int month,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long viewings,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long minutes) {
    }

    /** One local calendar day of viewing. */
    public record DayBucket(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate date,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long viewings,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long minutes) {
    }

    /** Convenience for the UI: total watch time expressed in whole hours. */
    public long totalHours() {
        return totalMinutes / 60;
    }
}

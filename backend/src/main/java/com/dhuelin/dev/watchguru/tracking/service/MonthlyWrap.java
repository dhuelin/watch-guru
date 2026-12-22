package com.dhuelin.dev.watchguru.tracking.service;

import java.util.List;

/**
 * Last month in one card (#257): what Up Next shows in the first days of a
 * month, and what can be shared as a story.
 *
 * @param year      the calendar year of the month, where the user is
 * @param month     1 to 12
 * @param topTitles up to three, heaviest first
 */
public record MonthlyWrap(int year, int month, long minutes, long films, long episodes, long titles,
                          List<Title> topTitles) {

    /** A title of the month, with its poster path for the card. */
    public record Title(long titleId, String name, String posterPath, long minutes) {
    }
}

package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.catalog.domain.Anime;
import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Reporting over the viewing history.
 *
 * <p>All figures come from {@code watch_event}, which is append-only, so
 * changing a title's current status never rewrites the past.
 */
@Service
public class StatsService {

    /** The longest monthly series anybody is given: ten years. */
    static final int MAX_MONTHS = 120;

    private static final int TOP_TITLE_LIMIT = 10;
    private static final Duration THIRTY_DAYS = Duration.ofDays(30);
    private static final Duration ONE_YEAR = Duration.ofDays(365);
    /** 26 weeks: the span of the activity grid on the Stats screen. */
    static final int DAYS_OF_ACTIVITY = 182;

    private final WatchEventRepository events;
    private final WatchlistItemRepository items;
    private final AppUserRepository users;
    private final CatalogText text;
    private final DatabaseZones zones;

    public StatsService(WatchEventRepository events, WatchlistItemRepository items, AppUserRepository users,
                        CatalogText text, DatabaseZones zones) {
        this.events = events;
        this.items = items;
        this.users = users;
        this.text = text;
        this.zones = zones;
    }

    /** Titles a monthly wrap names. */
    private static final int WRAP_TITLES = 3;

    /**
     * Last calendar month where the user is (#257), whatever today is: the
     * apps decide when to show it.
     */
    @Transactional(readOnly = true)
    public MonthlyWrap lastMonth(Long userId) {
        AppUser user = users.findById(userId).orElseThrow(() -> NotFoundException.of("User", userId));
        LocalDate first = LocalDate.now(user.zone()).withDayOfMonth(1).minusMonths(1);
        Instant from = first.atStartOfDay(user.zone()).toInstant();
        Instant to = first.plusMonths(1).atStartOfDay(user.zone()).toInstant();

        List<Object[]> totals = events.totalsBetween(userId, from, to);
        Object[] row = totals.isEmpty() ? new Object[] {0L, 0L, 0L, 0L} : totals.get(0);
        List<Object[]> top = events.topTitlesBetween(userId, from, to, PageRequest.of(0, WRAP_TITLES));
        text.prefetchTitleIds(top.stream().map(r -> asLong(r[0])).toList());
        List<MonthlyWrap.Title> titles = top.stream()
                .map(r -> new MonthlyWrap.Title(asLong(r[0]), text.titleName(asLong(r[0]), (String) r[1]),
                        (String) r[2], asLong(r[3])))
                .toList();
        return new MonthlyWrap(first.getYear(), first.getMonthValue(),
                asLong(row[0]), asLong(row[1]), asLong(row[2]), asLong(row[3]), titles);
    }

    /** The profile's figures strip, without the rest of the statistics (#258). */
    public record Strip(long minutesLast365Days, long films, long episodes, int currentStreakDays) {
    }

    /**
     * Only the four figures a profile strip shows: a public web page asks
     * for these on every cache miss, and the full statistics read the whole
     * history a dozen more ways.
     */
    @Transactional(readOnly = true)
    public Strip strip(Long userId) {
        AppUser user = users.findById(userId).orElseThrow(() -> NotFoundException.of("User", userId));
        Instant now = Instant.now();
        List<LocalDate> watchDays = events.distinctWatchDays(userId, zones.nameOf(user.zone()));
        return new Strip(
                events.minutesWatchedSince(userId, now.minus(ONE_YEAR)),
                events.countMovieViewings(userId, null),
                events.countEpisodeViewings(userId, null),
                currentStreak(watchDays, LocalDate.now(user.zone())));
    }

    @Transactional(readOnly = true)
    public WatchStats forUser(Long userId, int monthsOfHistory) {
        return forUser(userId, monthsOfHistory, StatsPeriod.ALL_TIME);
    }

    /**
     * @param monthsOfHistory how far back the monthly series runs, when the
     *                        period does not already decide it
     * @param period          which slice of the history every other figure is
     *                        about. Scoping the totals but not the breakdowns
     *                        would produce a screen whose parts do not add up
     *                        -- "4 hours this month" above a genre list of the
     *                        last decade
     */
    @Transactional(readOnly = true)
    public WatchStats forUser(Long userId, int monthsOfHistory, StatsPeriod period) {
        AppUser user = users.findById(userId).orElseThrow(() -> NotFoundException.of("User", userId));
        Instant now = Instant.now();
        Instant from = period.from(user.zone(), LocalDate.now(user.zone()));

        Map<WatchStatus, Long> byStatus = new EnumMap<>(WatchStatus.class);
        items.countByStatus(userId).forEach(row -> byStatus.put(row.getStatus(), row.getCount()));

        // The monthly series follows the period where the period is shorter
        // than the requested window: asking for twelve months of bars under a
        // "this month" heading would draw eleven bars the figures above
        // exclude.
        Instant monthlyFrom = from != null
                ? from
                // Whole months, or the first bar would be a part of one.
                // Bounded both ways: the number is the caller's, and a huge
                // one is a date no calendar or database has.
                : LocalDate.now(user.zone()).withDayOfMonth(1)
                        .minusMonths(Math.clamp(monthsOfHistory, 1, MAX_MONTHS))
                        .atStartOfDay(user.zone()).toInstant();

        // Streaks are deliberately whole-history: see distinctWatchDays.
        List<LocalDate> watchDays = events.distinctWatchDays(userId, zones.nameOf(user.zone()));

        return new WatchStats(
                events.totalMinutesWatched(userId, from),
                events.countMovieViewings(userId, from),
                events.countEpisodeViewings(userId, from),
                events.countDistinctTitles(userId, from),
                events.minutesWatchedSince(userId, now.minus(THIRTY_DAYS)),
                events.minutesWatchedSince(userId, now.minus(ONE_YEAR)),
                currentStreak(watchDays, LocalDate.now(user.zone())),
                longestStreak(watchDays),
                events.firstWatchedAt(userId),
                events.lastWatchedAt(userId),
                byStatus,
                toGenreBuckets(events.totalsByGenre(userId, from)),
                toBuckets(events.totalsByService(userId, from)),
                toTitleBuckets(events.topTitles(userId, from, PageRequest.of(0, TOP_TITLE_LIMIT))),
                toMonthBuckets(events.monthlyTotals(userId, zones.nameOf(user.zone()), monthlyFrom)),
                toDayBuckets(events.dailyTotals(userId, zones.nameOf(user.zone()),
                        LocalDate.now(user.zone()).minusDays(DAYS_OF_ACTIVITY - 1L)
                                .atStartOfDay(user.zone()).toInstant())),
                animeBucket(events.animeTotals(userId, from, Anime.ANIMATION_GENRE, Anime.LANGUAGE)));
    }

    /**
     * Days watched in an unbroken run ending today or yesterday.
     *
     * <p>Yesterday still counts so the streak does not appear broken simply
     * because the user has not watched anything yet today.
     */
    static int currentStreak(List<LocalDate> descendingDays, LocalDate today) {
        if (descendingDays.isEmpty()) {
            return 0;
        }
        LocalDate mostRecent = descendingDays.getFirst();
        if (mostRecent.isBefore(today.minusDays(1))) {
            return 0;
        }

        int streak = 1;
        LocalDate expected = mostRecent.minusDays(1);
        for (LocalDate day : descendingDays.subList(1, descendingDays.size())) {
            if (day.equals(expected)) {
                streak++;
                expected = day.minusDays(1);
            } else if (day.isBefore(expected)) {
                break;
            }
        }
        return streak;
    }

    /** Longest unbroken run of watch days anywhere in the history. */
    static int longestStreak(List<LocalDate> descendingDays) {
        if (descendingDays.isEmpty()) {
            return 0;
        }
        int longest = 1;
        int current = 1;
        for (int i = 1; i < descendingDays.size(); i++) {
            LocalDate previous = descendingDays.get(i - 1);
            LocalDate day = descendingDays.get(i);
            if (day.equals(previous.minusDays(1))) {
                current++;
                longest = Math.max(longest, current);
            } else if (!day.equals(previous)) {
                current = 1;
            }
        }
        return longest;
    }

    private static List<WatchStats.Bucket> toBuckets(List<Object[]> rows) {
        return rows.stream()
                .map(row -> new WatchStats.Bucket(
                        (String) row[0], asLong(row[1]), asLong(row[2])))
                .toList();
    }

    /** Rows of (id, canonical name, count, minutes), named in the request's language. */
    private List<WatchStats.Bucket> toTitleBuckets(List<Object[]> rows) {
        text.prefetchTitleIds(rows.stream().map(row -> asLong(row[0])).toList());
        return rows.stream()
                .map(row -> new WatchStats.Bucket(
                        text.titleName(asLong(row[0]), (String) row[1]), asLong(row[2]), asLong(row[3])))
                .toList();
    }

    /** As {@link #toTitleBuckets}, for genres. */
    private List<WatchStats.Bucket> toGenreBuckets(List<Object[]> rows) {
        return rows.stream()
                .map(row -> new WatchStats.Bucket(
                        text.genreName(asLong(row[0]), (String) row[1]), asLong(row[2]), asLong(row[3])))
                .toList();
    }

    /** The one row of {@code [viewings, minutes]}; none at all reads as zero. */
    private static WatchStats.Bucket animeBucket(List<Object[]> rows) {
        Object[] row = rows.isEmpty() ? new Object[] {0L, 0L} : rows.get(0);
        return new WatchStats.Bucket("anime", asLong(row[0]), asLong(row[1]));
    }

    private static List<WatchStats.MonthBucket> toMonthBuckets(List<Object[]> rows) {
        return rows.stream()
                .map(row -> new WatchStats.MonthBucket(
                        (int) asLong(row[0]), (int) asLong(row[1]), asLong(row[2]), asLong(row[3])))
                .toList();
    }

    private static List<WatchStats.DayBucket> toDayBuckets(List<Object[]> rows) {
        return rows.stream()
                .map(row -> new WatchStats.DayBucket(asLocalDate(row[0]), asLong(row[1]), asLong(row[2])))
                .toList();
    }

    /** A native {@code date} column arrives as java.sql.Date or LocalDate depending on the driver. */
    private static LocalDate asLocalDate(Object value) {
        return value instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) value;
    }

    /** Aggregate results arrive as Integer, Long or BigDecimal depending on the function. */
    private static long asLong(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }
}

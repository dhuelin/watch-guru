package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Tells whether a viewing that a sync or an import reports is one that is
 * already recorded (#409).
 *
 * <p>Every source names a viewing in its own way, so the unique index on
 * (user, origin, origin_ref) only catches a source repeating itself. One
 * evening in front of the television can arrive three times: from Plex, from
 * Trakt because Plex scrobbles there, and from the person ticking the episode
 * by hand. Recorded each time, the second and third count as rewatches, and
 * watch time, statistics and the Friends feed double.
 *
 * <p>Two rules, decided on what was watched and when, never on who says so:
 * <ol>
 *   <li><b>The same viewing, reported twice.</b> A viewing of the same episode
 *   or film within {@link #WINDOW} of the reported one is the same viewing,
 *   whoever recorded it. A file's row has a day and no time, and its day can
 *   be one off (see {@link #DAY_WINDOW}), so for a row it is anything from
 *   the day before to the day after.</li>
 *   <li><b>History about what is already marked.</b> When another source (the
 *   person by hand, a file, another linked service) marked the episode or
 *   film watched here <em>at or after</em> the reported time, the report is
 *   history about something already marked, and adds nothing: a person ticks
 *   an episode after watching it, often days later, and an import or a first
 *   sync replays years that were marked long ago, under dates of their own.
 *   A viewing reported for a time <em>after</em> the mark was made is news,
 *   and is recorded as the rewatch it is.</li>
 * </ol>
 *
 * <p>So history from a second source fills gaps, as a Plex "Full sync" has
 * always done (#187), and only one source's own history keeps the rewatches
 * in it. What that gives up is a rewatch from before the second source was
 * connected, which only that source knows: two sources that both bring
 * history for one episode cannot be told apart from one viewing noted twice
 * under different dates (ticked late, marked "on release day", a day the
 * file shifted), and doubled statistics are the worse mistake.
 *
 * <p>Only for what a sync or an import brings. What a person logs by hand is
 * always recorded: that is their word, not a report to be weighed.
 */
@Component
public class SameViewing {

    /**
     * How far apart two reports of one viewing can be when both have a time.
     * One source stamps the start and another the end, and a check-in can be
     * made hours later; a real second viewing within half a day is the rare
     * case this trades away, as the per-day reference of a media server
     * already does.
     */
    public static final Duration WINDOW = Duration.ofHours(12);

    /**
     * The same for a file's row, counted from midday of its day: the day
     * before, the day itself and the day after. A file's day is not always
     * the day the person watched. TV Time writes an instant that is read as a
     * day in UTC, which is tomorrow for an evening in the Americas and
     * yesterday for a morning in the Pacific; and an episode that ended near
     * midnight is ticked on the next day.
     */
    public static final Duration DAY_WINDOW = Duration.ofHours(36);

    /** Stands for "no linked service" where one is compared: no service has this id. */
    private static final long NO_SERVICE = -1L;

    private final WatchEventRepository watchEvents;

    public SameViewing(WatchEventRepository watchEvents) {
        this.watchEvents = watchEvents;
    }

    /**
     * For a report with a time, from a linked service: a webhook, a sync.
     *
     * @param episodeId the episode, or null for a film
     * @param watchedAt when the reported viewing happened; null means now
     * @param serviceId the linked service that reports it
     */
    public boolean reported(Long userId, Long titleId, Long episodeId, Instant watchedAt, Long serviceId) {
        return recorded(userId, titleId, episodeId, watchedAt == null ? Instant.now() : watchedAt,
                WatchOrigin.STREAMING_SYNC, serviceId == null ? NO_SERVICE : serviceId, WINDOW);
    }

    /**
     * For a file's row, which knows a day.
     *
     * @param episodeId the episode, or null for a film
     * @param midday    midday of the row's day, where the person lives
     */
    public boolean inAFile(Long userId, Long titleId, Long episodeId, Instant midday) {
        return recorded(userId, titleId, episodeId, midday, WatchOrigin.FILE_IMPORT, NO_SERVICE, DAY_WINDOW);
    }

    private boolean recorded(Long userId, Long titleId, Long episodeId, Instant at, WatchOrigin origin,
                             long serviceId, Duration window) {
        Instant from = at.minus(window);
        Instant to = at.plus(window);
        return episodeId != null
                ? watchEvents.episodeViewingRecorded(userId, titleId, episodeId, from, to, at, origin, serviceId)
                : watchEvents.filmViewingRecorded(userId, titleId, from, to, at, origin, serviceId);
    }
}

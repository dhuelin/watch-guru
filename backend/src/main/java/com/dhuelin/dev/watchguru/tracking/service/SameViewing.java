package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * <p>Decided on what was watched and on what is already here for it, never
 * on a source's own name for a viewing.
 *
 * <p><b>A linked service</b> (a webhook, a sync) reports viewings with a
 * time, and goes on reporting:
 * <ol>
 *   <li><b>The same viewing, reported twice.</b> A viewing of the same episode
 *   or film within {@link #WINDOW} of the reported one is the same viewing,
 *   whoever recorded it.</li>
 *   <li><b>History about what is already marked.</b> When another source (the
 *   person by hand, a file, another linked service) marked the episode or
 *   film watched here <em>at or after</em> the reported time, the report is
 *   history about something already marked, and adds nothing: a person ticks
 *   an episode after watching it, often days later, and a first sync replays
 *   years that were marked long ago, under dates of their own. A viewing
 *   reported for a time <em>after</em> the mark was made is news, and is
 *   recorded as the rewatch it is.</li>
 * </ol>
 *
 * <p><b>A file</b> is history, all of it, and its dates are often not the
 * time of a viewing: the day a film was rated, the day an episode was ticked
 * in another tracker, a day in UTC, or no date at all. So a file only fills
 * gaps: a row adds a viewing where no other source has one. Rows of one
 * tracker are left to themselves, as they always were: each is a viewing, and
 * the same row twice is caught by its reference.
 *
 * <p>So history from a second source fills gaps, as a Plex "Full sync" has
 * always done (#187), and only one source's own history keeps the rewatches
 * in it. What that gives up is a rewatch which only the second source knows:
 * for a service one that is not news, for a file any. Two sources that both
 * bring history for one episode cannot be told apart from one viewing noted
 * twice under different dates, and doubled statistics are the worse mistake.
 *
 * <p>Only for what a sync or an import brings. What a person logs by hand is
 * their word, not a report to be weighed. The one exception is an episode
 * ticked within {@link #WINDOW} of a linked service's viewing of it, which
 * {@link WatchlistService} takes for that viewing (#693): the apps offer a tick
 * only while the episode shows as unwatched.
 */
@Component
public class SameViewing {

    /**
     * How far apart two reports of one viewing can be. One source stamps the
     * start and another the end, and a check-in can be made hours later; a
     * real second viewing within half a day is the rare case this trades
     * away, as the per-day reference of a media server already does.
     */
    public static final Duration WINDOW = Duration.ofHours(12);

    /** Stands for "no linked service" where one is compared: no service has this id. */
    private static final long NO_SERVICE = -1L;

    /**
     * The tracker a file's reference starts with: {@code tvtime:},
     * {@code letterboxd:} ... Lower case, digits and hyphens: a parser whose
     * references start otherwise has no rows of its own (see {@link #ownRows}).
     */
    private static final Pattern TRACKER = Pattern.compile("^([a-z0-9-]+):");

    /** A pattern no reference fits, for a row whose reference names no tracker. */
    private static final String NO_ROWS = "";

    private final WatchEventRepository watchEvents;

    public SameViewing(WatchEventRepository watchEvents) {
        this.watchEvents = watchEvents;
    }

    /**
     * For a viewing that a linked service reports: a webhook, a sync.
     *
     * @param episodeId the episode, or null for a film
     * @param watchedAt when the reported viewing happened; null means now
     * @param serviceId the linked service that reports it
     */
    public boolean reported(Long userId, Long titleId, Long episodeId, Instant watchedAt, Long serviceId) {
        Instant at = watchedAt == null ? Instant.now() : watchedAt;
        Instant from = at.minus(WINDOW);
        Instant to = at.plus(WINDOW);
        long service = serviceId == null ? NO_SERVICE : serviceId;
        return episodeId != null
                ? watchEvents.episodeViewingRecorded(userId, titleId, episodeId, from, to, at,
                        WatchOrigin.STREAMING_SYNC, service)
                : watchEvents.filmViewingRecorded(userId, titleId, from, to, at,
                        WatchOrigin.STREAMING_SYNC, service);
    }

    /**
     * For a file's row: whether another source already has a viewing of the
     * episode or film.
     *
     * @param episodeId the episode, or null for a film
     * @param sourceRef the row's reference, which starts with its tracker
     */
    public boolean inAFile(Long userId, Long titleId, Long episodeId, String sourceRef) {
        String ownRows = ownRows(sourceRef);
        return episodeId != null
                ? watchEvents.episodeHeldByAnotherSource(userId, titleId, episodeId, WatchOrigin.FILE_IMPORT, ownRows)
                : watchEvents.filmHeldByAnotherSource(userId, titleId, WatchOrigin.FILE_IMPORT, ownRows);
    }

    /**
     * The LIKE pattern for the references of the tracker this row came from.
     * The tracker's name holds nothing LIKE reads as a wildcard. A reference
     * that names no tracker has no rows of its own, so every viewing from a
     * file counts as another source's.
     */
    static String ownRows(String sourceRef) {
        Matcher tracker = sourceRef == null ? null : TRACKER.matcher(sourceRef);
        return tracker != null && tracker.find() ? tracker.group(1) + ":%" : NO_ROWS;
    }
}

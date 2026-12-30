package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.common.WatchedDates;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.tracking.service.WatchStats;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.service.StatsPeriod;
import com.dhuelin.dev.watchguru.tracking.service.WatchHistoryService;
import com.dhuelin.dev.watchguru.tracking.service.StatsService;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.service.ComingUpService;
import com.dhuelin.dev.watchguru.streaming.plex.PlexActivitySync;
import com.dhuelin.dev.watchguru.tracking.service.UpNextService;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** Recording what was watched, reading it back, and the aggregate stats. */
@RestController
@RequestMapping("/api/v1/me")
public class WatchHistoryController {

    /** The apps read a list again in pages of this size: a smaller one would read as its end. */
    private static final int MAX_PAGE_SIZE = 200;

    private final WatchlistService watchlist;
    private final StatsService stats;
    private final UpNextService upNextService;
    private final ComingUpService comingUp;
    private final WatchHistoryService history;
    private final CurrentUserService currentUser;
    private final ApiMapper mapper;
    private final PlexActivitySync plexActivity;
    private final Clock clock;

    public WatchHistoryController(WatchlistService watchlist,
                                  StatsService stats,
                                  UpNextService upNextService,
                                  ComingUpService comingUp,
                                  WatchHistoryService history,
                                  CurrentUserService currentUser,
                                  ApiMapper mapper,
                                  PlexActivitySync plexActivity,
                                  Clock clock) {
        this.clock = clock;
        this.plexActivity = plexActivity;
        this.watchlist = watchlist;
        this.stats = stats;
        this.upNextService = upNextService;
        this.comingUp = comingUp;
        this.history = history;
        this.currentUser = currentUser;
        this.mapper = mapper;
    }

    /**
     * Records a film as watched, optionally on a past date.
     *
     * <p>Send a {@code clientRef} to make the call replay-safe: the same
     * reference twice returns the viewing already filed rather than recording a
     * second one. Without it a second call is a rewatch, which is what a second
     * call from a person means.
     */
    @PostMapping("/watch-events/movie")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "logMovieWatched")
    public Responses.WatchEventResponse logMovie(@Valid @RequestBody Requests.LogMovieWatched request) {
        return mapper.toWatchEvent(watchlist.logMovieWatched(
                currentUser.require().getId(),
                request.titleId(), when(request.watchedAt()), request.streamingServiceId(), request.clientRef()));
    }

    @PostMapping("/watch-events/episode")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "logEpisodeWatched")
    public Responses.WatchEventResponse logEpisode(@Valid @RequestBody Requests.LogEpisodeWatched request) {
        return mapper.toWatchEvent(watchlist.logEpisodeWatched(
                currentUser.require().getId(),
                request.episodeId(), when(request.watchedAt()), request.streamingServiceId(), request.clientRef()));
    }

    /**
     * Marks every aired episode up to and including the given one.
     *
     * <p>One request, not one per episode: someone catching up on a series they
     * finished years ago should not make forty calls, and doing it here keeps
     * the operation idempotent -- episodes already watched are left alone
     * rather than turned into rewatches.
     */
    @PostMapping("/watch-events/episodes/up-to")
    @Operation(operationId = "markWatchedUpTo")
    public Responses.BulkMarkResponse markUpTo(@Valid @RequestBody Requests.MarkWatchedUpTo request) {
        return mapper.toBulkMark(watchlist.markWatchedUpTo(
                currentUser.require().getId(), request.episodeId(), when(request.watchedAt())));
    }

    /**
     * Marks every aired episode of one season, leaving other seasons alone.
     *
     * <p>Idempotent like {@code up-to}: what is already watched stays as it
     * was, so finishing a half-watched season adds no rewatches.
     */
    @PostMapping("/watch-events/episodes/season")
    @Operation(operationId = "markSeasonWatched")
    public Responses.BulkMarkResponse markSeason(@Valid @RequestBody Requests.MarkSeasonWatched request) {
        return mapper.toBulkMark(watchlist.markSeasonWatched(
                currentUser.require().getId(), request.titleId(), request.seasonNumber(), when(request.watchedAt())));
    }

    /**
     * When a viewing that is being logged took place; null for now.
     *
     * <p>A date still to come is a phone whose clock is wrong: the apps offer
     * none, and send the phone's own time with a mark. It counts as now rather
     * than being refused, because the apps drop a change the server refuses,
     * and the viewing itself is real (#611).
     */
    private Instant when(Instant watchedAt) {
        return watchedAt == null || WatchedDates.stillToCome(watchedAt, clock) ? null : watchedAt;
    }

    /**
     * The next unwatched episode of every series in progress.
     *
     * <p>What the Home screen opens to. Server-side because the alternative is
     * one progress call per series, and because "what counts as next" is
     * product logic that must not be implemented twice.
     */
    @GetMapping("/up-next")
    @Operation(operationId = "getUpNext")
    public List<Responses.UpNextResponse> upNext(@RequestParam(defaultValue = "20") int limit) {
        Long userId = currentUser.require().getId();
        // Opening Up Next is when a fresh Plex sync is worth having (#187).
        // In the background: this answer does not wait, the next reload shows it.
        plexActivity.userActive(userId);
        List<UpNextService.UpNext> entries = upNextService.forUser(userId, Math.clamp(limit, 1, 50));
        mapper.prefetchUpNext(entries);
        return entries.stream()
                .map(mapper::toUpNext)
                .toList();
    }

    /**
     * Episodes of the series in the library that air between two days, both
     * inclusive, in calendar order: the Coming up calendar.
     *
     * <p>Without {@code from} the window starts today in the user's time
     * zone, and without {@code to} it runs 90 days. At most 200 days at a
     * time. Days only: the catalogue holds no air times.
     */
    @GetMapping("/coming-up")
    @Operation(operationId = "getComingUp")
    public List<Responses.ComingUpResponse> comingUp(@RequestParam(required = false) LocalDate from,
                                                     @RequestParam(required = false) LocalDate to) {
        List<ComingUpService.ComingUp> entries;
        try {
            entries = comingUp.forUser(currentUser.require(), from, to);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        mapper.prefetchComingUp(entries);
        return entries.stream().map(mapper::toComingUp).toList();
    }

    /**
     * Removes an episode from the watched history entirely.
     *
     * <p>Idempotent: unmarking something already unwatched returns 204 rather
     * than an error, so a client retrying after a dropped response does not see
     * a failure for work already done.
     *
     * @param undo true to take back a mark made a moment ago by mistake. A
     *             sync may then still bring a viewing of the episode, which it
     *             may not once somebody has said they did not watch it (#479)
     */
    @DeleteMapping("/watch-events/episodes/{episodeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "unmarkEpisode")
    public void unmarkEpisode(@PathVariable Long episodeId,
                              @RequestParam(defaultValue = "false") boolean undo) {
        watchlist.unmarkEpisode(currentUser.require().getId(), episodeId, undo);
    }

    /**
     * Deletes one history entry.
     *
     * <p>Not the same as unmarking: removing one of three rewatches leaves the
     * episode watched with a lower count. Only losing the last event for an
     * episode makes it unwatched.
     *
     * @param undo as for {@link #unmarkEpisode}
     */
    @DeleteMapping("/watch-events/{eventId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteWatchEvent")
    public void deleteWatchEvent(@PathVariable Long eventId,
                                 @RequestParam(defaultValue = "false") boolean undo) {
        watchlist.deleteWatchEvent(currentUser.require().getId(), eventId, undo);
    }

    /**
     * The viewing history, newest first, filtered by anything the timeline can
     * filter on (#22).
     *
     * <p>Dates rather than instants, because a person filtering their history
     * thinks in days, and the day they mean is the day where they are. Both
     * bounds are inclusive: {@code to=2026-09-13} includes that whole evening,
     * which the service turns into an exclusive instant at the start of the
     * next day. Inclusive-looking bounds that silently drop the last day are
     * the kind of bug nobody reports, because it looks like having watched
     * nothing.
     *
     * <p>The next page is asked for by the last row the app has,
     * {@code beforeId} and {@code beforeAt} together, with {@code page} left
     * at 0. {@code page} alone is for the app versions from before that; it
     * repeats or skips rows when the list moves while it is read (#514).
     *
     * @param type      {@code MOVIE} or {@code TV_SERIES}; omitted for both
     * @param serviceId one streaming service; omitted for all
     * @param query     a substring of the title or the episode name
     */
    @GetMapping("/history")
    @Operation(operationId = "getHistory")
    public List<Responses.WatchEventResponse> history(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) TitleType type,
            @RequestParam(required = false) Long serviceId,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(required = false) Instant beforeAt) {

        if ((beforeId == null) != (beforeAt == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "beforeId and beforeAt go together");
        }
        AppUser user = currentUser.require();
        ZoneId zone = user.zone();
        WatchHistoryService.Filter filter = new WatchHistoryService.Filter(
                WatchHistoryService.startOf(from, zone),
                WatchHistoryService.endOf(to, zone),
                type,
                serviceId,
                query);

        List<WatchEvent> events = history.list(user.getId(), filter,
                        beforeId == null ? null : new WatchHistoryService.Cursor(beforeAt, beforeId),
                        PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, MAX_PAGE_SIZE)))
                .getContent();
        mapper.prefetchEvents(events);
        return events.stream()
                .map(mapper::toWatchEvent)
                .toList();
    }

    /**
     * Corrects one entry: when it was watched, or where.
     *
     * <p>Editing rather than delete-and-relog, because the two are not the
     * same: relogging loses the event's identity, and with it whatever an
     * import or a media server recorded against it -- which is what stops the
     * same viewing arriving twice.
     *
     * <p>400 for a date still to come: here the date is the whole request, so
     * nothing is lost by saying no.
     */
    @PatchMapping("/watch-events/{eventId}")
    @Operation(operationId = "updateWatchEvent")
    public Responses.WatchEventResponse updateWatchEvent(
            @PathVariable Long eventId,
            @Valid @RequestBody Requests.UpdateWatchEvent request) {

        if (request.watchedAt() != null && WatchedDates.stillToCome(request.watchedAt(), clock)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That date is still to come");
        }

        return mapper.toWatchEvent(history.update(currentUser.require().getId(), eventId,
                request.watchedAt(), request.streamingServiceId()));
    }

    /**
     * What the person thought of an episode they just watched: a rating, a
     * mood and a note on their latest viewing of it. 404 when they have not
     * watched it.
     */
    @PutMapping("/watch-events/episodes/{episodeId}/review")
    @Operation(operationId = "reviewEpisodeWatch")
    public Responses.WatchEventResponse reviewEpisode(@PathVariable Long episodeId,
                                                     @Valid @RequestBody Requests.ReviewWatch request) {
        return mapper.toWatchEvent(history.reviewLatestEpisodeWatch(currentUser.require().getId(), episodeId,
                request.rating(), request.mood(), request.note()));
    }

    /**
     * What the person thought of one entry of their history, read back and
     * put right there (#456). Replaces rating, mood and note together.
     */
    @PutMapping("/watch-events/{eventId}/review")
    @Operation(operationId = "reviewWatchEvent")
    public Responses.WatchEventResponse reviewWatchEvent(@PathVariable Long eventId,
                                                        @Valid @RequestBody Requests.ReviewWatch request) {
        return mapper.toWatchEvent(history.reviewWatchEvent(currentUser.require().getId(), eventId,
                request.rating(), request.mood(), request.note()));
    }

    /** Last calendar month in one card (#257), for Up Next early in a month. */
    @GetMapping("/stats/wrap")
    @Operation(operationId = "getMonthlyWrap")
    public Responses.MonthlyWrapResponse monthlyWrap() {
        return mapper.toMonthlyWrap(stats.lastMonth(currentUser.require().getId()));
    }

    /**
     * Aggregate viewing statistics.
     *
     * @param months how far back the monthly time series should reach
     */
    @GetMapping("/stats")
    @Operation(operationId = "getStats")
    public WatchStats stats(@RequestParam(defaultValue = "12") int months,
                            @RequestParam(defaultValue = "ALL_TIME") StatsPeriod period) {
        return stats.forUser(currentUser.require().getId(), months, period);
    }
}

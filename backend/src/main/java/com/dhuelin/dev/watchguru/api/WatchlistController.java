package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.catalog.translation.TranslationService;
import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.tracking.service.SeriesProgressCounts;
import com.dhuelin.dev.watchguru.tracking.service.NextEpisode;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository.AiredEpisode;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.service.TitleProgress;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The signed-in user's watchlist and their progress through it.
 *
 * <p>Every method scopes to the token's user. {@code itemId} and {@code titleId}
 * still appear in paths, and {@link WatchlistService} checks that each belongs
 * to the caller -- an id in a URL is a reference, not a claim of ownership.
 */
@RestController
@RequestMapping("/api/v1/me/watchlist")
public class WatchlistController {

    private static final int MAX_PAGE_SIZE = 100;

    private final WatchlistService watchlist;
    private final EpisodeRepository episodes;
    private final EpisodeWatchRepository episodeWatches;
    private final CurrentUserService currentUser;
    private final ApiMapper mapper;
    private final TranslationService translations;
    private final ContentLanguage contentLanguage;

    public WatchlistController(WatchlistService watchlist,
                               EpisodeRepository episodes,
                               EpisodeWatchRepository episodeWatches,
                               CurrentUserService currentUser,
                               ApiMapper mapper,
                               TranslationService translations,
                               ContentLanguage contentLanguage) {
        this.watchlist = watchlist;
        this.episodes = episodes;
        this.episodeWatches = episodeWatches;
        this.currentUser = currentUser;
        this.mapper = mapper;
        this.translations = translations;
        this.contentLanguage = contentLanguage;
    }

    @GetMapping
    @Operation(operationId = "listWatchlist")
    public List<Responses.WatchlistItemResponse> list(@RequestParam(required = false) WatchStatus status,
                                                      @RequestParam(defaultValue = "0") int page,
                                                      @RequestParam(defaultValue = "20") int size) {
        Long userId = currentUser.require().getId();
        PageRequest pageable = PageRequest.of(
                Math.max(page, 0),
                Math.clamp(size, 1, MAX_PAGE_SIZE),
                Sort.by(Sort.Direction.DESC, "priority").and(Sort.by(Sort.Direction.DESC, "addedAt")));

        Page<WatchlistItem> items = watchlist.list(userId, status, pageable);

        // Progress for the whole page in one query. Fetching it per row would
        // be an N+1 on the screen users open most, which is exactly why it was
        // missing from this response and why the apps could not draw a
        // progress bar.
        Map<Long, Responses.SeriesProgress> progress = progressFor(userId, items.getContent());

        // Availability is still omitted: that one would mean a provider
        // round-trip per row, which no amount of batching fixes. Fetch a single
        // title to get its offers.
        mapper.prefetchItems(items.getContent());
        return items.getContent().stream()
                .map(item -> mapper.toWatchlistItem(
                        item, List.of(), progress.get(item.getTitle().getId())))
                .toList();
    }

    /**
     * Series progress for a page of items, keyed by title id.
     *
     * <p>Films are absent from the result rather than present with zeroes: a
     * film has no episode progress, and a zero would render as an empty
     * progress bar on something that cannot have one.
     */
    private Map<Long, Responses.SeriesProgress> progressFor(Long userId, List<WatchlistItem> items) {
        List<Long> seriesIds = items.stream()
                .map(WatchlistItem::getTitle)
                .filter(title -> title.getTitleType() == TitleType.TV_SERIES)
                .map(Title::getId)
                .toList();

        if (seriesIds.isEmpty()) {
            return Map.of();
        }

        Map<Long, AiredEpisode> next = new HashMap<>(nextEpisodes(userId, items.stream()
                .filter(item -> item.getStatus() == WatchStatus.WATCHING)
                .map(WatchlistItem::getTitle)
                .filter(title -> title.getTitleType() == TitleType.TV_SERIES)
                .map(Title::getId)
                .toList()));

        // A Watched series that has aired something since goes on with that
        // episode, here as on Up Next (#401). Asked only when the page holds
        // a Watched series at all.
        boolean anyWatched = items.stream().anyMatch(item -> item.getStatus() == WatchStatus.COMPLETED
                && item.getTitle().getTitleType() == TitleType.TV_SERIES);
        if (anyWatched) {
            // In broadcast order per series: the first row of each is its next.
            for (EpisodeRepository.NewEpisode row : episodes.findNewEpisodesOfWatchedSeries(userId)) {
                next.putIfAbsent(row.getTitleId(), new AiredEpisode(
                        row.getEpisodeId(), row.getTitleId(), row.getSeasonNumber(), row.getEpisodeNumber()));
            }
        }

        Map<Long, Responses.SeriesProgress> byTitle = new HashMap<>();
        for (SeriesProgressCounts counts : episodes.progressForTitles(userId, seriesIds)) {
            byTitle.put(counts.titleId(), mapper.toSeriesProgress(counts, next.get(counts.titleId())));
        }
        return byTitle;
    }

    /**
     * The episode each series being watched goes on with (#289), by the rule
     * Up Next uses, in two queries for the page. Series not being watched are
     * left out: a finished one shows "Watched" (and its new episode, once one
     * airs: see {@link #progressFor}), and one not started yet has no place
     * to show.
     */
    private Map<Long, AiredEpisode> nextEpisodes(Long userId, List<Long> watchingIds) {
        if (watchingIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<AiredEpisode>> aired = new HashMap<>();
        for (AiredEpisode episode : episodes.findAiredByTitleIds(watchingIds)) {
            aired.computeIfAbsent(episode.titleId(), id -> new ArrayList<>()).add(episode);
        }
        Map<Long, Map<Long, Instant>> watchedAt = new HashMap<>();
        for (Object[] row : episodeWatches.findWatchTimes(userId, watchingIds)) {
            NextEpisode.noteWatch(watchedAt.computeIfAbsent((Long) row[0], id -> new HashMap<>()),
                    (Long) row[1], (Instant) row[2]);
        }
        Map<Long, AiredEpisode> next = new HashMap<>();
        for (Long id : watchingIds) {
            AiredEpisode episode = NextEpisode.of(aired.getOrDefault(id, List.of()),
                    AiredEpisode::id, AiredEpisode::seasonNumber, watchedAt.getOrDefault(id, Map.of()));
            if (episode != null) {
                next.put(id, episode);
            }
        }
        return next;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "addToWatchlist")
    public Responses.WatchlistItemResponse add(@Valid @RequestBody Requests.AddToWatchlist request) {
        Long userId = currentUser.require().getId();
        WatchlistItem item = watchlist.add(
                userId, request.titleType(), request.providerId(), request.statusOrDefault());
        if (request.status() == WatchStatus.COMPLETED && item.getStatus() == WatchStatus.COMPLETED) {
            item = watchlist.markWatched(userId, item.getId());
        }
        // Search adds straight from a result row, without opening the title,
        // so this is the only chance before the library shows its name.
        translations.ensureTitle(item.getTitle(), contentLanguage.ofCurrentRequest());
        return mapper.toWatchlistItem(item, List.of());
    }

    @PatchMapping("/{itemId}")
    @Operation(operationId = "updateWatchlistItem")
    public Responses.WatchlistItemResponse update(@PathVariable Long itemId,
                                                  @Valid @RequestBody Requests.UpdateWatchlistItem request) {
        Long userId = currentUser.require().getId();
        // An empty body is a no-op that returns current state.
        WatchlistItem item = watchlist.get(userId, itemId);
        if (request.status() != null) {
            // Watched on a series ticks its episodes too (#168), in the same
            // transaction, so a failure cannot leave the status without them.
            item = request.status() == WatchStatus.COMPLETED
                    ? watchlist.markWatched(userId, itemId)
                    : watchlist.updateStatus(userId, itemId, request.status());
        }
        if (request.rating() != null) {
            item = watchlist.rate(userId, itemId, request.rating());
        } else if (request.clearsRating()) {
            item = watchlist.rate(userId, itemId, null);
        }
        if (request.notes() != null) {
            item = watchlist.setNotes(userId, itemId, request.notes());
        }
        return mapper.toWatchlistItem(item, List.of());
    }

    @DeleteMapping("/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "removeFromWatchlist")
    public void remove(@PathVariable Long itemId) {
        watchlist.remove(currentUser.require().getId(), itemId);
    }

    /** Aired-episode progress and the next episode to watch. */
    @GetMapping("/titles/{titleId}/progress")
    @Operation(operationId = "getTitleProgress")
    public TitleProgress progress(@PathVariable Long titleId) {
        return watchlist.progress(currentUser.require().getId(), titleId);
    }
}

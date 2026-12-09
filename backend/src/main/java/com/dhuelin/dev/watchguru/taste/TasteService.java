package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * The swipe-based taste setup (#120): which cards come next, and what a swipe
 * does.
 */
@Service
public class TasteService {

    private static final Logger log = LoggerFactory.getLogger(TasteService.class);

    /** A "don't know" card can come back after this. */
    static final Duration SKIP_COOL_DOWN = Duration.ofDays(30);
    /**
     * A "not interested" card stays out of the deck this long, doubled for
     * every further rejection of the same title. Never forever: the user asked
     * that a title can come back after a long time.
     */
    static final Duration REJECT_COOL_DOWN = Duration.ofDays(180);
    static final Duration MAX_COOL_DOWN = Duration.ofDays(720);
    /** Seen and want cards are in the library; this covers one removed from it since. */
    static final Duration LIKED_COOL_DOWN = Duration.ofDays(180);

    /** How many liked titles the next batch borrows recommendations from. */
    static final int SEEDS = 6;
    static final int MAX_DECK = 20;

    private final TasteStore store;
    private final TasteCatalog catalog;
    private final WatchlistService watchlist;
    private final WatchlistItemRepository items;
    private final Clock clock;

    public TasteService(TasteStore store, TasteCatalog catalog, WatchlistService watchlist,
                        WatchlistItemRepository items, Clock clock) {
        this.store = store;
        this.catalog = catalog;
        this.watchlist = watchlist;
        this.items = items;
        this.clock = clock;
    }

    /** One card, with the genre names in the language asked for. */
    public record Card(ProviderTitleSummary summary, List<String> genres, TasteReason reason, String becauseOf) {
    }

    public record Summary(TasteStore.Profile profile, Map<TasteVerdict, Integer> counts,
                          Map<TasteGenre, Double> topGenres) {
    }

    // ---------- the deck ----------

    @Transactional(readOnly = true)
    public List<Card> deck(long userId, int count, String language) {
        int wanted = Math.clamp(count, 1, MAX_DECK);
        Instant now = clock.instant();
        TasteStore.Profile profile = store.profile(userId);
        List<TasteStore.Swipe> swipes = store.swipes(userId);
        TasteRanker.Taste taste = TasteRanker.taste(profile.genres(), swipes, now);
        Set<String> excluded = excluded(userId, swipes, now);
        List<TitleType> types = profile.kinds().types();

        List<TasteRanker.Candidate> candidates = new ArrayList<>();
        swipes.stream().filter(s -> s.verdict().liked()).limit(SEEDS).forEach(seed ->
                safely(() -> catalog.recommendations(seed.titleType(), seed.tmdbId(), language)).stream()
                        .limit(12)
                        .forEach(s -> candidates.add(new TasteRanker.Candidate(
                                s, TasteReason.BECAUSE_YOU_LIKED, seed.title()))));

        List<TasteGenre> favourites = taste.top(3);
        // Deeper pages as the deck goes on: page one is soon all swiped.
        int depth = swipes.size() / 15;
        for (TitleType type : types) {
            List<Long> ids = TasteGenre.providerIds(type, favourites);
            if (!ids.isEmpty()) {
                addPage(candidates, discover(type, ids, false, 1 + depth % 5, language), TasteReason.YOUR_GENRES);
                addPage(candidates, discover(type, ids, true, 1 + depth % 10, language), TasteReason.YOUR_GENRES);
            }
            addPage(candidates, discover(type, List.of(), true, 1 + depth % 25, language), TasteReason.POPULAR);
            addPage(candidates, discover(type, List.of(), true, 2 + depth % 25, language), TasteReason.POPULAR);
        }

        List<TasteRanker.Candidate> suitable = candidates.stream()
                .filter(c -> types.contains(c.summary().titleType()))
                .filter(c -> !c.summary().adult())
                .filter(c -> c.summary().posterPath() != null && !c.summary().posterPath().isBlank())
                .filter(c -> !excluded.contains(key(c.summary().titleType(), c.summary().providerId())))
                .toList();

        Map<TitleType, Map<Long, String>> names = new EnumMap<>(TitleType.class);
        return TasteRanker.rank(suitable, taste, wanted, ThreadLocalRandom.current()).stream()
                .map(c -> new Card(c.summary(), genreNames(names, c.summary(), language), c.reason(), c.becauseOf()))
                .toList();
    }

    /** Titles not to show now: the library, and every swipe still in its cool-down. */
    private Set<String> excluded(long userId, List<TasteStore.Swipe> swipes, Instant now) {
        Set<String> excluded = new HashSet<>();
        store.library(userId).forEach(t -> excluded.add(key(t.titleType(), t.tmdbId())));
        for (TasteStore.Swipe swipe : swipes) {
            if (swipe.swipedAt().plus(coolDown(swipe)).isAfter(now)) {
                excluded.add(key(swipe.titleType(), swipe.tmdbId()));
            }
        }
        return excluded;
    }

    static Duration coolDown(TasteStore.Swipe swipe) {
        return switch (swipe.verdict()) {
            case SKIP -> SKIP_COOL_DOWN;
            case SEEN, WANT -> LIKED_COOL_DOWN;
            case NOT_INTERESTED -> {
                int times = Math.clamp(swipe.timesRejected(), 1, 3);
                Duration d = REJECT_COOL_DOWN.multipliedBy(1L << (times - 1));
                yield d.compareTo(MAX_COOL_DOWN) > 0 ? MAX_COOL_DOWN : d;
            }
        };
    }

    private ProviderSearchPage discover(TitleType type, List<Long> ids, boolean byVoteCount, int page,
                                        String language) {
        return safely(() -> catalog.discover(type, ids, byVoteCount, page, language),
                new ProviderSearchPage(List.of(), page, 0, 0));
    }

    private static void addPage(List<TasteRanker.Candidate> to, ProviderSearchPage page, TasteReason reason) {
        page.results().forEach(s -> to.add(new TasteRanker.Candidate(s, reason, null)));
    }

    private List<String> genreNames(Map<TitleType, Map<Long, String>> cache, ProviderTitleSummary summary,
                                    String language) {
        Map<Long, String> names = cache.computeIfAbsent(summary.titleType(),
                type -> safely(() -> catalog.genreNames(type, language), Map.of()));
        return summary.genreProviderIds().stream()
                .map(names::get)
                .filter(java.util.Objects::nonNull)
                .limit(3)
                .toList();
    }

    /**
     * A provider failure costs some cards, not the deck: one batch built from
     * the lists that did answer is better than an error screen in the middle
     * of somebody's first minutes with the app.
     */
    private static <T> T safely(Supplier<T> call, T fallback) {
        try {
            return call.get();
        } catch (MetadataProviderException e) {
            log.warn("Taste deck: a provider list failed, building the batch without it: {}", e.getMessage());
            return fallback;
        }
    }

    private static List<ProviderTitleSummary> safely(Supplier<List<ProviderTitleSummary>> call) {
        return safely(call, List.of());
    }

    // ---------- swipes ----------

    /**
     * Records a verdict and does what it means in the library.
     *
     * @param stillWatching for a series swiped as seen: in progress rather than finished
     * @return the library entry the swipe created, or null when nothing new was added
     */
    @Transactional
    public Long swipe(long userId, TitleType type, long tmdbId, TasteVerdict verdict, List<Long> genreIds,
                      String title, boolean stillWatching) {
        TasteStore.Swipe previous = store.swipe(userId, type, tmdbId).orElse(null);
        Long createdItemId = previous == null ? null : previous.createdItemId();

        if (verdict == TasteVerdict.SEEN || verdict == TasteVerdict.WANT) {
            WatchStatus status = verdict == TasteVerdict.WANT ? WatchStatus.WATCHLIST
                    : type == TitleType.TV_SERIES && stillWatching ? WatchStatus.WATCHING
                    : WatchStatus.COMPLETED;
            WatchlistItem existing = items.findByUserIdAndTmdbIds(userId, List.of(tmdbId)).stream()
                    .filter(i -> i.getTitle().getTitleType() == type)
                    .findFirst().orElse(null);
            if (existing == null) {
                createdItemId = watchlist.add(userId, type, tmdbId, status).getId();
            } else if (existing.getId().equals(createdItemId) && existing.getStatus() != status) {
                // Changed their mind on a card this deck added: follow it.
                watchlist.updateStatus(userId, existing.getId(), status);
            }
            // Anything else was in the library before the deck: left as it is.
        } else if (createdItemId != null) {
            removeQuietly(userId, createdItemId);
            createdItemId = null;
        }

        int rejected = (previous == null ? 0 : previous.timesRejected())
                + (verdict == TasteVerdict.NOT_INTERESTED ? 1 : 0);
        store.saveSwipe(userId, new TasteStore.Swipe(type, tmdbId, verdict,
                genreIds == null ? List.of() : genreIds.stream().limit(10).toList(),
                title, rejected, createdItemId, clock.instant()));
        return createdItemId;
    }

    /** Takes a swipe back, and the library entry it added if there was one. */
    @Transactional
    public void undo(long userId, TitleType type, long tmdbId) {
        store.swipe(userId, type, tmdbId).ifPresent(swipe -> {
            if (swipe.createdItemId() != null) {
                removeQuietly(userId, swipe.createdItemId());
            }
            store.deleteSwipe(userId, type, tmdbId);
        });
    }

    private void removeQuietly(long userId, long itemId) {
        try {
            watchlist.remove(userId, itemId);
        } catch (NotFoundException alreadyGone) {
            // Removed from the library by hand since: nothing to take back.
        }
    }

    // ---------- profile ----------

    @Transactional
    public void savePreferences(long userId, TasteKinds kinds, Set<TasteGenre> genres) {
        store.savePreferences(userId, kinds, genres);
    }

    @Transactional
    public void finish(long userId) {
        store.markOnboarded(userId, clock.instant());
    }

    @Transactional(readOnly = true)
    public Summary summary(long userId) {
        List<TasteStore.Swipe> swipes = store.swipes(userId);
        TasteStore.Profile profile = store.profile(userId);
        Map<TasteVerdict, Integer> counts = new EnumMap<>(TasteVerdict.class);
        for (TasteVerdict v : TasteVerdict.values()) {
            counts.put(v, 0);
        }
        swipes.forEach(s -> counts.merge(s.verdict(), 1, Integer::sum));
        TasteRanker.Taste taste = TasteRanker.taste(profile.genres(), swipes, clock.instant());
        return new Summary(profile, counts, taste.shares(5));
    }

    static String key(TitleType type, long tmdbId) {
        return type + ":" + tmdbId;
    }
}

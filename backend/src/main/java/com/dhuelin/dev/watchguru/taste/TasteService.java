package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

    /**
     * Not transactional on purpose: the provider calls below can take a few
     * seconds, and the reads are three small independent queries that need no
     * shared snapshot. Holding a pooled connection across TMDB would let a few
     * slow decks starve the rest of the API. (The connection the request
     * used to look up the caller is released too: see
     * hibernate.connection.handling_mode in application.yaml.)
     */
    public List<Card> deck(long userId, int count, String language) {
        int wanted = Math.clamp(count, 1, MAX_DECK);
        Instant now = clock.instant();
        TasteStore.Profile profile = store.profile(userId);
        List<TasteStore.Swipe> swipes = store.swipes(userId);
        TasteRanker.Taste taste = TasteRanker.taste(profile.genres(), swipes, now);
        Set<String> excluded = excluded(userId, swipes, now);
        List<TitleType> types = profile.kinds().types();

        // Every list is independent, so they are fetched side by side: a
        // dozen sequential TMDB round trips would keep the first card waiting.
        List<Supplier<List<TasteRanker.Candidate>>> lists = new ArrayList<>();
        Failures failed = new Failures();
        swipes.stream().filter(s -> s.verdict().liked()).limit(SEEDS).forEach(seed ->
                lists.add(() -> safely(() -> catalog.recommendations(seed.titleType(), seed.tmdbId(), language),
                                List.<ProviderTitleSummary>of(), failed)
                        .stream()
                        .limit(12)
                        .map(s -> new TasteRanker.Candidate(s, TasteReason.BECAUSE_YOU_LIKED, seed.title()))
                        .toList()));

        List<TasteGenre> favourites = taste.top(3);
        // Deeper pages as the deck goes on: page one is soon all swiped.
        int depth = (int) swipes.stream().filter(s -> !s.swipedAt().equals(UNDONE)).count() / 15;
        for (TitleType type : types) {
            List<Long> ids = TasteGenre.providerIds(type, favourites);
            if (!ids.isEmpty()) {
                lists.add(() -> page(discover(type, ids, false, 1 + depth % 5, language, failed), TasteReason.YOUR_GENRES));
                lists.add(() -> page(discover(type, ids, true, 1 + depth % 10, language, failed), TasteReason.YOUR_GENRES));
            }
            lists.add(() -> page(discover(type, List.of(), true, 1 + depth % 25, language, failed), TasteReason.POPULAR));
            lists.add(() -> page(discover(type, List.of(), true, 2 + depth % 25, language, failed), TasteReason.POPULAR));
        }
        Map<TitleType, Map<Long, String>> names = new EnumMap<>(TitleType.class);
        List<CompletableFuture<Void>> genreLists = new ArrayList<>();

        List<TasteRanker.Candidate> candidates = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<List<TasteRanker.Candidate>>> pending = lists.stream()
                    .map(list -> CompletableFuture.supplyAsync(list, pool))
                    .toList();
            for (TitleType type : types) {
                genreLists.add(CompletableFuture.runAsync(() -> {
                    Map<Long, String> found = safely(() -> catalog.genreNames(type, language), Map.of());
                    synchronized (names) {
                        names.put(type, found);
                    }
                }, pool));
            }
            // Joined in the order they were asked for, so the ranking does not
            // depend on which answer came back first.
            pending.forEach(f -> candidates.addAll(f.join()));
            genreLists.forEach(CompletableFuture::join);
        }
        // Every list failed: an empty deck would read as "you have sorted
        // everything" and leave nothing to retry, so it is an error instead.
        if (failed.count.get() == lists.size()) {
            // The first failure, so a missing TMDB token still answers 503.
            throw failed.first.get();
        }

        List<TasteRanker.Candidate> suitable = candidates.stream()
                .filter(c -> types.contains(c.summary().titleType()))
                .filter(c -> !c.summary().adult())
                .filter(c -> c.summary().posterPath() != null && !c.summary().posterPath().isBlank())
                .filter(c -> !excluded.contains(key(c.summary().titleType(), c.summary().providerId())))
                .toList();

        return TasteRanker.rank(suitable, taste, wanted, ThreadLocalRandom.current()).stream()
                .map(c -> new Card(c.summary(), genreNames(names, c.summary()), c.reason(), c.becauseOf()))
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
                                        String language, Failures failed) {
        return safely(() -> catalog.discover(type, ids, byVoteCount, page, language),
                new ProviderSearchPage(List.of(), page, 0, 0), failed);
    }

    private static List<TasteRanker.Candidate> page(ProviderSearchPage page, TasteReason reason) {
        return page.results().stream().map(s -> new TasteRanker.Candidate(s, reason, null)).toList();
    }

    private static List<String> genreNames(Map<TitleType, Map<Long, String>> names, ProviderTitleSummary summary) {
        Map<Long, String> forType = names.getOrDefault(summary.titleType(), Map.of());
        return summary.genreProviderIds().stream()
                .map(forType::get)
                .filter(java.util.Objects::nonNull)
                .limit(3)
                .toList();
    }

    /** The deck's lists that failed, and the first failure. */
    private static final class Failures {
        final AtomicInteger count = new AtomicInteger();
        final AtomicReference<RuntimeException> first = new AtomicReference<>();
    }

    /**
     * A provider failure costs some cards, not the deck: one batch built from
     * the lists that did answer is better than an error screen in the middle
     * of somebody's first minutes with the app. Failures are counted, so a
     * deck where every list failed can answer an error instead.
     */
    private static <T> T safely(Supplier<T> call, T fallback, Failures failed) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            failed.first.compareAndSet(null, e);
            failed.count.incrementAndGet();
            logFailure(e);
            return fallback;
        }
    }

    private static <T> T safely(Supplier<T> call, T fallback) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            logFailure(e);
            return fallback;
        }
    }

    private static void logFailure(RuntimeException e) {
        if (e instanceof MetadataProviderException) {
            log.warn("Taste deck: a provider list failed, building the batch without it: {}", e.getMessage());
        } else {
            // Now that the lists run on their own threads, anything unexpected
            // would otherwise fail the join and with it the whole deck.
            log.warn("Taste deck: a provider list failed unexpectedly", e);
        }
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
        // Before anything is read: a request that timed out in the app may
        // still be running here when the next one about the same card arrives,
        // and the last to finish must have seen what the other one did.
        store.takeTurn(userId, type, tmdbId);
        WatchlistItem existing = items.findByUserIdAndTmdbIds(userId, List.of(tmdbId)).stream()
                .filter(i -> i.getTitle().getTitleType() == type)
                .findFirst().orElse(null);
        TasteStore.Swipe previous = store.swipe(userId, type, tmdbId).orElse(null);
        Long createdItemId = previous == null ? null : previous.createdItemId();
        if (existing != null && !items.lockAndRefresh(existing)) {
            // Taken out by hand at this moment: as if it had been before.
            createdItemId = existing.getId().equals(createdItemId) ? null : createdItemId;
            existing = null;
        }

        if (verdict == TasteVerdict.SEEN || verdict == TasteVerdict.WANT) {
            WatchStatus status = verdict == TasteVerdict.WANT ? WatchStatus.WATCHLIST
                    : type == TitleType.TV_SERIES && stillWatching ? WatchStatus.WATCHING
                    : WatchStatus.COMPLETED;
            if (existing == null) {
                WatchlistService.Added added = watchlist.addOrFind(userId, type, tmdbId, status);
                // Made by a tap or a sync a moment ago, it is not this deck's to take out again.
                createdItemId = added.created() ? added.item().getId() : null;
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

    /**
     * Takes a swipe back, and the library entry it added if there was one.
     * Rejections from earlier sessions are kept, so undoing today's "not for
     * me" does not reset how long that title stays away next time.
     */
    @Transactional
    public void undo(long userId, TitleType type, long tmdbId) {
        store.takeTurn(userId, type, tmdbId);
        store.swipe(userId, type, tmdbId).ifPresent(swipe -> {
            if (swipe.createdItemId() != null) {
                removeQuietly(userId, swipe.createdItemId());
            }
            int earlierRejections = swipe.timesRejected()
                    - (swipe.verdict() == TasteVerdict.NOT_INTERESTED ? 1 : 0);
            if (earlierRejections <= 0) {
                store.deleteSwipe(userId, type, tmdbId);
            } else {
                // A neutral verdict whose cool-down is long over: the card can
                // come straight back, and the count survives.
                store.saveSwipe(userId, new TasteStore.Swipe(type, tmdbId, TasteVerdict.SKIP, swipe.genreIds(),
                        swipe.title(), earlierRejections, null, UNDONE));
            }
        });
    }

    /** The time an undone swipe is stored at, which no cool-down reaches. */
    static final Instant UNDONE = Instant.EPOCH;

    private void removeQuietly(long userId, long itemId) {
        // Checked first rather than caught: the library's own remove is
        // transactional, and a NotFoundException thrown inside it would mark
        // this transaction rollback-only even if it were caught here.
        items.findById(itemId)
                .filter(item -> item.getUser().getId().equals(userId))
                // Taken out by hand at this moment is gone as well.
                .filter(items::lockAndRefresh)
                .ifPresent(item -> watchlist.remove(userId, itemId));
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
        swipes.stream()
                .filter(s -> !s.swipedAt().equals(UNDONE))
                .forEach(s -> counts.merge(s.verdict(), 1, Integer::sum));
        TasteRanker.Taste taste = TasteRanker.taste(profile.genres(), swipes, clock.instant());
        return new Summary(profile, counts, taste.shares(5));
    }

    static String key(TitleType type, long tmdbId) {
        return type + ":" + tmdbId;
    }
}

package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TasteRankerTest {

    private static final Instant NOW = Instant.parse("2026-12-09T00:00:00Z");
    private static final long CRIME = 80, SCIFI = 878, COMEDY = 35, ROMANCE = 10749, DRAMA = 18;

    private static ProviderTitleSummary film(long id, int votes, Long... genres) {
        return new ProviderTitleSummary(id, TitleType.MOVIE, "Film " + id, null, null, null, "/p.jpg", null,
                "en", null, votes, null, false, List.of(genres));
    }

    private static TasteStore.Swipe swipe(long id, TasteVerdict verdict, Long... genres) {
        return new TasteStore.Swipe(TitleType.MOVIE, id, verdict, List.of(genres), "Film " + id, 0, null, NOW);
    }

    /** Forty well-known films, evenly over four genres, all equally famous. */
    private static List<TasteRanker.Candidate> pool() {
        List<TasteRanker.Candidate> pool = new ArrayList<>();
        long[] genres = {CRIME, SCIFI, COMEDY, ROMANCE};
        for (int i = 0; i < 40; i++) {
            pool.add(new TasteRanker.Candidate(film(1000 + i, 20_000, genres[i % 4]), TasteReason.POPULAR, null));
        }
        return pool;
    }

    private static long count(List<TasteRanker.Candidate> deck, long genre) {
        return deck.stream().filter(c -> c.summary().genreProviderIds().contains(genre)).count();
    }

    @Test
    @DisplayName("after twenty swipes the deck leans to the genres that were liked")
    void leansTowardsLikedGenres() {
        List<TasteStore.Swipe> swipes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            swipes.add(swipe(i, TasteVerdict.WANT, CRIME));
            swipes.add(swipe(100 + i, TasteVerdict.NOT_INTERESTED, ROMANCE));
        }
        TasteRanker.Taste taste = TasteRanker.taste(Set.of(), swipes, NOW);

        List<TasteRanker.Candidate> deck = TasteRanker.rank(pool(), taste, 10, new Random(1));

        assertThat(deck).hasSize(10);
        assertThat(count(deck, CRIME)).isGreaterThanOrEqualTo(7);
        assertThat(count(deck, ROMANCE)).isZero();
    }

    @Test
    @DisplayName("a learned taste still keeps a card or two from outside it")
    void keepsExploring() {
        List<TasteStore.Swipe> swipes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            swipes.add(swipe(i, TasteVerdict.SEEN, CRIME));
        }
        TasteRanker.Taste taste = TasteRanker.taste(Set.of(), swipes, NOW);

        List<TasteRanker.Candidate> deck = TasteRanker.rank(pool(), taste, 10, new Random(2));

        assertThat(deck).anyMatch(c -> c.reason() == TasteReason.SOMETHING_NEW
                && !c.summary().genreProviderIds().contains(CRIME));
    }

    @Test
    @DisplayName("with nothing swiped yet, famous titles come first")
    void startsWithFamousTitles() {
        List<TasteRanker.Candidate> pool = List.of(
                new TasteRanker.Candidate(film(1, 50, DRAMA), TasteReason.POPULAR, null),
                new TasteRanker.Candidate(film(2, 30_000, DRAMA), TasteReason.POPULAR, null),
                new TasteRanker.Candidate(film(3, 200, DRAMA), TasteReason.POPULAR, null));
        TasteRanker.Taste empty = TasteRanker.taste(Set.of(), List.of(), NOW);

        List<TasteRanker.Candidate> deck = TasteRanker.rank(pool, empty, 3, new Random(3));

        assertThat(deck.getFirst().summary().providerId()).isEqualTo(2L);
    }

    @Test
    @DisplayName("quick-pick genres steer the very first cards")
    void quickPicksSteerFirstCards() {
        TasteRanker.Taste taste = TasteRanker.taste(Set.of(TasteGenre.SCIFI), List.of(), NOW);

        List<TasteRanker.Candidate> deck = TasteRanker.rank(pool(), taste, 5, new Random(4));

        assertThat(count(deck, SCIFI)).isGreaterThanOrEqualTo(4);
    }

    @Test
    @DisplayName("a liked series counts for films of the same genre")
    void sharedGenreKeys() {
        TasteStore.Swipe series = new TasteStore.Swipe(TitleType.TV_SERIES, 1, TasteVerdict.WANT,
                List.of(10765L), "Show", 0, null, NOW);
        TasteRanker.Taste taste = TasteRanker.taste(Set.of(), List.of(series), NOW);

        assertThat(taste.affinity(film(9, 1000, SCIFI))).isPositive();
    }

    @Test
    @DisplayName("old verdicts count for less")
    void verdictsDecay() {
        TasteStore.Swipe old = new TasteStore.Swipe(TitleType.MOVIE, 1, TasteVerdict.SEEN, List.of(CRIME),
                "Old", 0, null, NOW.minus(Duration.ofDays(180)));
        TasteRanker.Taste taste = TasteRanker.taste(Set.of(), List.of(old), NOW);

        assertThat(taste.weights().get(TasteGenre.CRIME)).isCloseTo(0.5, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    @DisplayName("a rejected title comes back after its cool-down, later each time")
    void rejectionCoolDown() {
        TasteStore.Swipe once = new TasteStore.Swipe(TitleType.MOVIE, 1, TasteVerdict.NOT_INTERESTED,
                List.of(), null, 1, null, NOW);
        TasteStore.Swipe twice = new TasteStore.Swipe(TitleType.MOVIE, 1, TasteVerdict.NOT_INTERESTED,
                List.of(), null, 2, null, NOW);
        TasteStore.Swipe often = new TasteStore.Swipe(TitleType.MOVIE, 1, TasteVerdict.NOT_INTERESTED,
                List.of(), null, 9, null, NOW);

        assertThat(TasteService.coolDown(once)).isEqualTo(Duration.ofDays(180));
        assertThat(TasteService.coolDown(twice)).isEqualTo(Duration.ofDays(360));
        assertThat(TasteService.coolDown(often)).isEqualTo(Duration.ofDays(720));
    }
}

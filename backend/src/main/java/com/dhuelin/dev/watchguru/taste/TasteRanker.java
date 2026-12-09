package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * Turns what somebody swiped into a taste, and a pile of candidate titles
 * into the next cards.
 *
 * <p>No Spring and no I/O, so the part that decides whether the deck "gets
 * better" is tested on its own with fixed data.
 *
 * <p>The idea: early on the deck shows titles almost everybody recognises, so
 * a swipe is an answer rather than "don't know". Every swipe moves weight onto
 * the genres of that title, and as the weights fill in, a candidate's fit to
 * them counts for more and its fame for less. A few cards in every batch come
 * from outside the person's favourite genres, so one early run of crime
 * dramas does not turn the whole deck into crime dramas.
 */
public final class TasteRanker {

    /** A quick-pick genre counts like one liked title. */
    static final double PICK_WEIGHT = 1.0;
    /** A verdict's weight halves over this long: tastes change. */
    static final Duration HALF_LIFE = Duration.ofDays(180);
    /** After this many signals the taste counts fully and fame least. */
    static final int LEARNED_AFTER = 30;

    private TasteRanker() {
    }

    public record Candidate(ProviderTitleSummary summary, TasteReason reason, String becauseOf) {

        String key() {
            return summary.titleType() + ":" + summary.providerId();
        }
    }

    /** Genre weights plus how many real signals they come from. */
    public record Taste(Map<TasteGenre, Double> weights, int signals) {

        /** How well a title fits, from -1 (only disliked genres) to 1. */
        public double affinity(ProviderTitleSummary summary) {
            Set<TasteGenre> keys = TasteGenre.of(summary.titleType(), summary.genreProviderIds());
            if (keys.isEmpty() || weights.isEmpty()) {
                return 0;
            }
            double max = Math.max(1.0, weights.values().stream().mapToDouble(Math::abs).max().orElse(1));
            double sum = 0;
            for (TasteGenre key : keys) {
                sum += weights.getOrDefault(key, 0.0);
            }
            return sum / keys.size() / max;
        }

        /** The liked genres, strongest first. */
        public List<TasteGenre> top(int n) {
            return weights.entrySet().stream()
                    .filter(e -> e.getValue() > 0)
                    .sorted(Map.Entry.<TasteGenre, Double>comparingByValue().reversed())
                    .limit(n)
                    .map(Map.Entry::getKey)
                    .toList();
        }

        /** Share of each liked genre among all liked weight, strongest first. */
        public Map<TasteGenre, Double> shares(int n) {
            double total = weights.values().stream().filter(v -> v > 0).mapToDouble(Double::doubleValue).sum();
            Map<TasteGenre, Double> shares = new java.util.LinkedHashMap<>();
            if (total <= 0) {
                return shares;
            }
            for (TasteGenre key : top(n)) {
                shares.put(key, weights.get(key) / total);
            }
            return shares;
        }
    }

    public static Taste taste(Set<TasteGenre> picks, List<TasteStore.Swipe> swipes, Instant now) {
        Map<TasteGenre, Double> weights = new EnumMap<>(TasteGenre.class);
        for (TasteGenre pick : picks) {
            weights.merge(pick, PICK_WEIGHT, Double::sum);
        }
        int signals = 0;
        for (TasteStore.Swipe swipe : swipes) {
            double weight = swipe.verdict().weight();
            if (weight == 0) {
                continue;
            }
            signals++;
            double ageDays = Math.max(0, Duration.between(swipe.swipedAt(), now).toHours() / 24.0);
            double decayed = weight * Math.pow(0.5, ageDays / HALF_LIFE.toDays());
            for (TasteGenre key : TasteGenre.of(swipe.titleType(), swipe.genreIds())) {
                weights.merge(key, decayed, Double::sum);
            }
        }
        return new Taste(weights, signals);
    }

    /**
     * The best {@code count} candidates, in the order to show them.
     *
     * @param random a little jitter, so two decks from the same taste are not
     *               identical and ties do not always break the same way
     */
    public static List<Candidate> rank(Collection<Candidate> candidates, Taste taste, int count,
                                       RandomGenerator random) {
        double learned = Math.min(taste.signals(), LEARNED_AFTER) / (double) LEARNED_AFTER;
        Set<TasteGenre> favourites = new HashSet<>(taste.top(3));

        List<Scored> scored = new ArrayList<>();
        for (Candidate c : dedupe(candidates)) {
            double affinity = taste.affinity(c.summary());
            double score = affinity * (1 + learned)
                    + recognisability(c.summary()) * (1 - 0.6 * learned)
                    + switch (c.reason()) {
                        case BECAUSE_YOU_LIKED -> 0.6;
                        case YOUR_GENRES -> 0.2;
                        default -> 0;
                    }
                    + random.nextDouble() * 0.25;
            scored.add(new Scored(c, score, affinity));
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed());

        // Exploration only once there is a taste to explore away from.
        int exploreSlots = taste.signals() >= 5 && !favourites.isEmpty() ? Math.max(1, count / 5) : 0;
        List<Candidate> explore = scored.stream()
                .filter(s -> s.affinity() >= -0.1)
                .filter(s -> TasteGenre.of(s.candidate().summary().titleType(),
                        s.candidate().summary().genreProviderIds()).stream().noneMatch(favourites::contains))
                .sorted(Comparator.comparingDouble((Scored s) -> recognisability(s.candidate().summary())).reversed())
                .limit(exploreSlots)
                .map(s -> new Candidate(s.candidate().summary(), TasteReason.SOMETHING_NEW, null))
                .toList();
        Set<String> exploreKeys = new HashSet<>();
        explore.forEach(c -> exploreKeys.add(c.key()));

        List<Candidate> main = scored.stream()
                .map(Scored::candidate)
                .filter(c -> !exploreKeys.contains(c.key()))
                .limit(Math.max(0, count - explore.size()))
                .toList();

        // Every fifth card is the new one, rather than all of them at the end.
        List<Candidate> deck = new ArrayList<>(main);
        int at = 3;
        for (Candidate c : explore) {
            deck.add(Math.min(at, deck.size()), c);
            at += 5;
        }
        return deck.size() > count ? deck.subList(0, count) : deck;
    }

    /** 0 for an unknown title, about 1 for one with tens of thousands of votes. */
    static double recognisability(ProviderTitleSummary summary) {
        int votes = summary.voteCount() == null ? 0 : summary.voteCount();
        return Math.min(1.0, Math.log10(1 + votes) / 4.5);
    }

    private static List<Candidate> dedupe(Collection<Candidate> candidates) {
        Map<String, Candidate> byKey = new java.util.LinkedHashMap<>();
        for (Candidate c : candidates) {
            byKey.merge(c.key(), c, (a, b) -> a.reason() == TasteReason.BECAUSE_YOU_LIKED ? a : b.reason()
                    == TasteReason.BECAUSE_YOU_LIKED ? b : a);
        }
        return new ArrayList<>(byKey.values());
    }

    private record Scored(Candidate candidate, double score, double affinity) {
    }
}

package com.dhuelin.dev.watchguru.provider;

import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

/**
 * Asks the provider for several seasons of one series side by side.
 *
 * <p>One after the other, a series of thirty seasons kept the person who
 * opened it waiting for thirty answers in a row (#708).
 */
public final class SeasonFetch {

    /**
     * How many requests one caller has open at a time. Enough to bring a long
     * series down to a few rounds, and few enough that several people opening
     * one at once stay below what TMDB allows per second.
     */
    static final int AT_ONCE = 6;

    private SeasonFetch() {
    }

    /**
     * Returns once every season was answered or failed.
     *
     * @return an answer for each number, in the order they were given
     */
    public static Map<Integer, Answer> all(MetadataProvider provider, long seriesProviderId,
                                           Collection<Integer> seasonNumbers, String language) {
        Map<Integer, Answer> answers = new LinkedHashMap<>();
        Semaphore places = new Semaphore(AT_ONCE);
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Map<Integer, Future<Answer>> asked = new LinkedHashMap<>();
            for (Integer number : seasonNumbers) {
                asked.computeIfAbsent(number, n -> threads.submit(() -> {
                    places.acquire();
                    try {
                        return new Answer(provider.fetchSeason(seriesProviderId, n, language), null);
                    } catch (RuntimeException e) {
                        return new Answer(null, e);
                    } finally {
                        places.release();
                    }
                }));
            }
            asked.forEach((number, answer) -> answers.put(number, join(answer)));
        }
        return answers;
    }

    private static Answer join(Future<Answer> answer) {
        try {
            return answer.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Answer(null, new IllegalStateException("Interrupted while asking for a season", e));
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("Could not ask for a season", e.getCause());
        }
    }

    /** What came back for one season: the season, or why it did not come. */
    public record Answer(ProviderSeasonDetail detail, RuntimeException failure) {

        /** The season, or the failure thrown, as if it had been asked for here. */
        public ProviderSeasonDetail get() {
            if (failure != null) {
                throw failure;
            }
            return detail;
        }
    }
}

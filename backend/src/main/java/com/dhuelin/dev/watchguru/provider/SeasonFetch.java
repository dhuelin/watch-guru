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
     * How many of these requests are open at a time, for everybody together:
     * TMDB allows about 40 a second, and answers in a tenth of one. Fewer than
     * the failures in a row that open the circuit
     * ({@code watch-guru.tmdb.circuit-breaker}), so that a short outage is
     * waited out by the retries, as it was one after the other.
     */
    static final int AT_ONCE = 4;

    private static final Semaphore PLACES = new Semaphore(AT_ONCE, true);

    private SeasonFetch() {
    }

    /**
     * Returns once every season was answered or failed.
     *
     * <p>The first one is asked for alone: after an outage the circuit lets a
     * single request through, and turned the others away while it was out.
     *
     * @return an answer for each number, in the order they were given
     */
    public static Map<Integer, Answer> all(MetadataProvider provider, long seriesProviderId,
                                           Collection<Integer> seasonNumbers, String language) {
        Map<Integer, Answer> answers = new LinkedHashMap<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Map<Integer, Future<Answer>> asked = new LinkedHashMap<>();
            for (Integer number : seasonNumbers) {
                boolean first = asked.isEmpty();
                Future<Answer> answer = asked.computeIfAbsent(number, n -> threads.submit(() -> {
                    PLACES.acquire();
                    try {
                        return new Answer(provider.fetchSeason(seriesProviderId, n, language), null);
                    } catch (RuntimeException e) {
                        return new Answer(null, e);
                    } finally {
                        PLACES.release();
                    }
                }));
                if (first) {
                    join(answer);
                }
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
            return new Answer(null,
                    new MetadataProviderException("Interrupted while asking for a season", e, true));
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

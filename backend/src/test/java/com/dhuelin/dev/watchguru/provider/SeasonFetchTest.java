package com.dhuelin.dev.watchguru.provider;

import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.resilience.CircuitBreaker;
import com.dhuelin.dev.watchguru.provider.resilience.ResilientCaller;
import com.dhuelin.dev.watchguru.provider.resilience.RetryPolicy;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Timeout(20)
class SeasonFetchTest {

    private final MetadataProvider provider = mock(MetadataProvider.class);

    @Test
    @DisplayName("asks for several seasons at once, never more than the limit")
    void sideBySide() {
        CountDownLatch full = new CountDownLatch(SeasonFetch.AT_ONCE);
        AtomicInteger open = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        when(provider.fetchSeason(eq(7L), anyInt(), eq("de"))).thenAnswer(call -> {
            if (call.<Integer>getArgument(1) == 0) {
                // The first goes alone; the others start once it is back.
                assertThat(full.getCount()).isEqualTo(SeasonFetch.AT_ONCE);
                return new ProviderSeasonDetail(null, List.of());
            }
            most.accumulateAndGet(open.incrementAndGet(), Math::max);
            full.countDown();
            // Nobody goes on before the limit is reached: one after the other
            // this would never end.
            full.await();
            open.decrementAndGet();
            return new ProviderSeasonDetail(null, List.of());
        });

        List<Integer> numbers = IntStream.rangeClosed(0, 30).boxed().toList();
        Map<Integer, SeasonFetch.Answer> answers = SeasonFetch.all(provider, 7L, numbers, "de");

        assertThat(answers.keySet()).containsExactlyElementsOf(numbers);
        assertThat(answers.values()).allSatisfy(answer -> assertThat(answer.get()).isNotNull());
        assertThat(most.get()).isEqualTo(SeasonFetch.AT_ONCE);
    }

    @Test
    @DisplayName("a season that fails does not take the others with it")
    void oneFails() {
        ProviderSeasonDetail two = new ProviderSeasonDetail(null, List.of());
        when(provider.fetchSeason(7L, 1, null)).thenThrow(new IllegalStateException("down"));
        when(provider.fetchSeason(7L, 2, null)).thenReturn(two);

        Map<Integer, SeasonFetch.Answer> answers = SeasonFetch.all(provider, 7L, List.of(1, 2), null);

        assertThatThrownBy(() -> answers.get(1).get()).hasMessage("down");
        assertThat(answers.get(2).get()).isSameAs(two);
    }

    @Test
    @DisplayName("after an outage every season arrives, though the circuit lets one request through first")
    void afterAnOutage() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2027-01-01T09:00:00Z"));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> now.get());
        CircuitBreaker breaker = new CircuitBreaker("tmdb", 1, Duration.ofSeconds(30), clock);
        ResilientCaller caller = new ResilientCaller(
                new RetryPolicy(3, Duration.ofMillis(1), Duration.ofMillis(2), Duration.ofMillis(2)),
                breaker, new SimpleMeterRegistry());
        when(provider.fetchSeason(eq(7L), anyInt(), eq("de"))).thenAnswer(call -> caller.call("season", () -> {
            pause();
            return new ProviderSeasonDetail(null, List.of());
        }));
        breaker.recordFailure();
        now.updateAndGet(at -> at.plusSeconds(31));

        Map<Integer, SeasonFetch.Answer> answers =
                SeasonFetch.all(provider, 7L, IntStream.rangeClosed(1, 12).boxed().toList(), "de");

        assertThat(answers.values()).hasSize(12).allSatisfy(answer -> assertThat(answer.failure()).isNull());
    }

    @Test
    @DisplayName("fewer at once than the failures in a row that open the circuit")
    void staysBelowTheCircuitThreshold() throws Exception {
        try (InputStream file = getClass().getResourceAsStream("/application.yaml")) {
            String yaml = new String(file.readAllBytes(), StandardCharsets.UTF_8);
            Matcher threshold = Pattern.compile("failure-threshold: (\\d+)").matcher(yaml);
            assertThat(threshold.find()).isTrue();
            assertThat(SeasonFetch.AT_ONCE).isLessThan(Integer.parseInt(threshold.group(1)));
        }
    }

    private static void pause() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("no seasons, no requests")
    void none() {
        assertThat(SeasonFetch.all(provider, 7L, List.of(), null)).isEmpty();
        verifyNoInteractions(provider);
    }
}

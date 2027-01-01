package com.dhuelin.dev.watchguru.provider;

import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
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
    @DisplayName("no seasons, no requests")
    void none() {
        assertThat(SeasonFetch.all(provider, 7L, List.of(), null)).isEmpty();
        verifyNoInteractions(provider);
    }
}

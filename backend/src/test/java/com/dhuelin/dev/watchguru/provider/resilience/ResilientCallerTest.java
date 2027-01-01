package com.dhuelin.dev.watchguru.provider.resilience;

import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.UpstreamUnavailableException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClientException;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResilientCallerTest {

    private final List<Duration> slept = new ArrayList<>();
    private MeterRegistry meters;
    private CircuitBreaker breaker;
    private ResilientCaller caller;

    @BeforeEach
    void setUp() {
        slept.clear();
        meters = new SimpleMeterRegistry();
        breaker = new CircuitBreaker("tmdb", 3, Duration.ofSeconds(30),
                Clock.fixed(java.time.Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        caller = new ResilientCaller(
                new RetryPolicy(3, Duration.ofMillis(250), Duration.ofSeconds(4), Duration.ofSeconds(10)),
                breaker,
                meters,
                slept::add);
    }

    private static HttpServerErrorException serverError() {
        return HttpServerErrorException.create(
                HttpStatus.BAD_GATEWAY, "Bad Gateway", new HttpHeaders(), new byte[0], null);
    }

    @Test
    @DisplayName("a call that works is returned unchanged and not slept on")
    void successPassesThrough() {
        assertThat(caller.call("search", () -> "results")).isEqualTo("results");
        assertThat(slept).isEmpty();
    }

    @Test
    @DisplayName("a transient failure is retried and the second attempt is returned")
    void retriesUntilSuccess() {
        AtomicInteger attempts = new AtomicInteger();

        String result = caller.call("search", () -> {
            if (attempts.incrementAndGet() == 1) {
                throw serverError();
            }
            return "results";
        });

        assertThat(result).isEqualTo("results");
        assertThat(attempts).hasValue(2);
        assertThat(slept).containsExactly(Duration.ofMillis(250));
    }

    @Test
    @DisplayName("retries stop at the configured maximum")
    void stopsAtMaxAttempts() {
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> caller.call("search", () -> {
            attempts.incrementAndGet();
            throw serverError();
        })).isInstanceOf(MetadataProviderException.class);

        assertThat(attempts).hasValue(3);
        assertThat(slept).containsExactly(Duration.ofMillis(250), Duration.ofMillis(500));
    }

    @Test
    @DisplayName("a rate-limited call honours Retry-After instead of the computed backoff")
    void honoursRetryAfter() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, "2");
        AtomicInteger attempts = new AtomicInteger();

        caller.call("search", () -> {
            if (attempts.incrementAndGet() == 1) {
                throw HttpClientErrorException.create(
                        HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests", headers, new byte[0], null);
            }
            return "results";
        });

        assertThat(slept).containsExactly(Duration.ofSeconds(2));
    }

    @Test
    @DisplayName("a 404 fails immediately without retrying or tripping the breaker")
    void notFoundIsNotRetriedAndDoesNotTripTheBreaker() {
        AtomicInteger attempts = new AtomicInteger();

        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> caller.call("detail", () -> {
                attempts.incrementAndGet();
                throw HttpClientErrorException.create(
                        HttpStatus.NOT_FOUND, "Not Found", new HttpHeaders(), new byte[0], null);
            })).isInstanceOf(MetadataProviderException.class);
        }

        assertThat(attempts).hasValue(5);
        assertThat(slept).isEmpty();
        // Missing titles are normal upstream behaviour. Counting them as
        // failures would open the circuit on a perfectly healthy provider.
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("a failure says whether asking again later can go differently")
    void failuresSayWhetherTheyAreTemporary() {
        // An answer: asking again gets the same.
        assertThatThrownBy(() -> caller.call("detail", () -> {
            throw HttpClientErrorException.create(
                    HttpStatus.NOT_FOUND, "Not Found", new HttpHeaders(), new byte[0], null);
        })).isInstanceOfSatisfying(MetadataProviderException.class,
                e -> assertThat(e.isTemporary()).isFalse());

        // No answer, three times over; and then not even asked.
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> caller.call("detail", () -> {
                throw serverError();
            })).isInstanceOfSatisfying(MetadataProviderException.class,
                    e -> assertThat(e.isTemporary()).isTrue());
        }
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThatThrownBy(() -> caller.call("detail", () -> "never asked"))
                .isInstanceOfSatisfying(MetadataProviderException.class,
                        e -> assertThat(e.isTemporary()).isTrue());
    }

    @Test
    @DisplayName("an answer that broke off, or could not be read, says nothing about what was asked for")
    void brokenAnswerIsTemporary() {
        // How Spring's RestClient reports a body that broke off or stalled
        // while it was read: not a ResourceAccessException, and no status.
        AtomicInteger attempts = new AtomicInteger();
        assertThatThrownBy(() -> caller.call("detail", () -> {
            attempts.incrementAndGet();
            throw new RestClientException("Error while extracting response for type [TitleDetail]",
                    new HttpMessageNotReadableException("I/O error while reading input message",
                            new MockClientHttpResponse(new byte[0], HttpStatus.OK)));
        })).isInstanceOfSatisfying(MetadataProviderException.class,
                e -> assertThat(e.isTemporary()).isTrue());
        // Not retried here, and not a mark against the upstream either.
        assertThat(attempts).hasValue(1);
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("only an answer about what was asked for is final: a refused token is not \"no such title\"")
    void onlyAnAnswerAboutTheRequestIsFinal() {
        for (HttpStatus status : List.of(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN, HttpStatus.REQUEST_TIMEOUT)) {
            assertThatThrownBy(() -> caller.call("detail", () -> {
                throw HttpClientErrorException.create(status, status.getReasonPhrase(), new HttpHeaders(), new byte[0], null);
            })).as("%s", status).isInstanceOfSatisfying(MetadataProviderException.class,
                    e -> assertThat(e.isTemporary()).isTrue());
        }
        for (HttpStatus status : List.of(HttpStatus.BAD_REQUEST, HttpStatus.NOT_FOUND, HttpStatus.GONE,
                HttpStatus.UNPROCESSABLE_ENTITY)) {
            assertThatThrownBy(() -> caller.call("detail", () -> {
                throw HttpClientErrorException.create(status, status.getReasonPhrase(), new HttpHeaders(), new byte[0], null);
            })).as("%s", status).isInstanceOfSatisfying(MetadataProviderException.class,
                    e -> assertThat(e.isTemporary()).isFalse());
        }
        // None of these says the upstream is down.
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("exhausted retries count as one circuit failure, not one per attempt")
    void exhaustedRetriesCountOnce() {
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> caller.call("search", () -> {
                throw serverError();
            })).isInstanceOf(MetadataProviderException.class);
        }

        // Two exhausted calls, six attempts. If each attempt counted, the
        // breaker would already be open.
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("once the circuit opens, calls fail fast without touching the upstream")
    void openCircuitFailsFast() {
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> caller.call("search", () -> {
                throw serverError();
            })).isInstanceOf(MetadataProviderException.class);
        }
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.OPEN);

        AtomicInteger attemptsAfterOpen = new AtomicInteger();
        assertThatThrownBy(() -> caller.call("search", () -> {
            attemptsAfterOpen.incrementAndGet();
            return "results";
        })).isInstanceOf(UpstreamUnavailableException.class);

        // The point of the breaker: the upstream is not called at all.
        assertThat(attemptsAfterOpen).hasValue(0);
    }

    @Test
    @DisplayName("outcomes are recorded so upstream health is visible")
    void recordsMetrics() {
        caller.call("search", () -> "results");

        assertThat(meters.find("watchguru.provider.call")
                .tag("operation", "search").tag("outcome", "success").timer())
                .isNotNull()
                .satisfies(timer -> assertThat(timer.count()).isEqualTo(1));
    }

    /** A breaker that has been open for its whole interval: the next call is the probe. */
    private ResilientCaller afterAnOutage(ResilientCaller.Sleeper sleeper) {
        java.time.Instant start = java.time.Instant.parse("2026-01-01T00:00:00Z");
        java.util.concurrent.atomic.AtomicReference<java.time.Instant> now =
                new java.util.concurrent.atomic.AtomicReference<>(start);
        Clock clock = org.mockito.Mockito.mock(Clock.class);
        org.mockito.Mockito.when(clock.instant()).thenAnswer(call -> now.get());
        breaker = new CircuitBreaker("tmdb", 1, Duration.ofSeconds(30), clock);
        breaker.recordFailure();
        now.set(start.plusSeconds(31));
        return new ResilientCaller(
                new RetryPolicy(3, Duration.ofMillis(250), Duration.ofSeconds(4), Duration.ofSeconds(10)),
                breaker, meters, sleeper);
    }

    @Test
    @DisplayName("a 404 as the first answer after an outage closes the circuit (#710)")
    void refusedProbeCloses() {
        ResilientCaller recovering = afterAnOutage(slept::add);

        assertThatThrownBy(() -> recovering.call("title", () -> {
            throw HttpClientErrorException.create(
                    HttpStatus.NOT_FOUND, "Not Found", new HttpHeaders(), new byte[0], null);
        })).isInstanceOf(MetadataProviderException.class);

        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(recovering.call("search", () -> "results")).isEqualTo("results");
    }

    @Test
    @DisplayName("a probe whose answer could not be read leaves the next caller to try (#710)")
    void unreadableProbeGivesItsPlaceBack() {
        ResilientCaller recovering = afterAnOutage(slept::add);

        assertThatThrownBy(() -> recovering.call("title", () -> {
            throw new RestClientException("body broke off");
        })).isInstanceOf(MetadataProviderException.class);

        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
        assertThat(recovering.call("search", () -> "results")).isEqualTo("results");
    }

    @Test
    @DisplayName("an interrupted probe leaves the next caller to try (#710)")
    void interruptedProbeGivesItsPlaceBack() {
        ResilientCaller recovering = afterAnOutage(duration -> {
            throw new InterruptedException();
        });

        assertThatThrownBy(() -> recovering.call("title", () -> {
            throw serverError();
        })).isInstanceOf(MetadataProviderException.class);
        assertThat(Thread.interrupted()).isTrue();

        assertThat(recovering.call("search", () -> "results")).isEqualTo("results");
    }
}

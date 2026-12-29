package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.config.ImportProperties;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Previews and their continuations are heavy, so only a few are in work at once, for all accounts together. */
class ImportPreviewConcurrencyTest {

    private final CurrentUserService users = mock(CurrentUserService.class);
    private final ImportService imports = mock(ImportService.class);
    private final ImportController controller = new ImportController(users, imports, mock(ImportProperties.class),
            mock(ContentLanguage.class));

    @Test
    void aPreviewBeyondTheCapIsTurnedAwayBeforeAnythingIsRead() {
        assertThat(controller.previews.availablePermits()).isEqualTo(ImportController.CONCURRENT_PREVIEWS);
        controller.previews.acquireUninterruptibly(ImportController.CONCURRENT_PREVIEWS);

        assertThatThrownBy(() -> controller.preview(null))
                .isInstanceOf(ImportController.ImportsBusyException.class);
        verifyNoInteractions(users, imports);
        assertThat(controller.previews.availablePermits()).isZero();
    }

    @Test
    void aPreviewBeyondTheCapDoesNotWait() throws Exception {
        controller.previews.acquireUninterruptibly(ImportController.CONCURRENT_PREVIEWS);
        Throwable[] thrown = new Throwable[1];
        Thread asking = Thread.ofPlatform().daemon().start(() -> {
            try {
                controller.preview(null);
            } catch (RuntimeException e) {
                thrown[0] = e;
            }
        });

        boolean waited = false;
        while (asking.isAlive()) {
            waited |= controller.previews.hasQueuedThreads();
        }
        asking.join();

        assertThat(waited).isFalse();
        assertThat(thrown[0]).isInstanceOf(ImportController.ImportsBusyException.class);
    }

    @Test
    void aFailedPreviewGivesItsSlotBack() {
        when(users.require()).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> controller.preview(null)).isInstanceOf(IllegalStateException.class);
        assertThat(controller.previews.availablePermits()).isEqualTo(ImportController.CONCURRENT_PREVIEWS);
    }

    private static final ImportService.Preview PREVIEW = new ImportService.Preview(
            ImportSource.TV_TIME, List.of(), List.of(), List.of(), 0, 0, 0, null);

    private void signedIn() {
        when(users.require()).thenReturn(new AppUser("importer@example.com", "Importer"));
    }

    @Test
    void aContinuationTakesOneOfTheSameSlotsAndGivesItBack() {
        signedIn();
        when(imports.resume(any(), eq("next"), anyInt(), any())).thenAnswer(call -> {
            assertThat(controller.previews.availablePermits()).isEqualTo(ImportController.CONCURRENT_PREVIEWS - 1);
            return PREVIEW;
        });

        assertThat(controller.resume("next").totalRows()).isZero();

        assertThat(controller.previews.availablePermits()).isEqualTo(ImportController.CONCURRENT_PREVIEWS);
    }

    @Test
    void aFailedContinuationGivesItsSlotBack() {
        signedIn();
        when(imports.resume(any(), any(), anyInt(), any())).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> controller.resume("next")).isInstanceOf(IllegalStateException.class);
        assertThat(controller.previews.availablePermits()).isEqualTo(ImportController.CONCURRENT_PREVIEWS);
    }

    @Test
    void aContinuationWaitsForASlotWhereAPreviewIsTurnedAway() throws Exception {
        signedIn();
        when(imports.resume(any(), any(), anyInt(), any())).thenReturn(PREVIEW);
        controller.previews.acquireUninterruptibly(ImportController.CONCURRENT_PREVIEWS);

        CompletableFuture<Object> waiting = CompletableFuture.supplyAsync(() -> controller.resume("next"));
        while (!controller.previews.hasQueuedThreads() && !waiting.isDone()) {
            Thread.onSpinWait();
        }
        assertThat(waiting).isNotDone();
        verifyNoInteractions(imports);

        controller.previews.release();
        assertThat(waiting.get(5, TimeUnit.SECONDS)).isNotNull();
        assertThat(controller.previews.availablePermits()).isEqualTo(1);
    }

    @Test
    void aFileThatComesInDoesNotPassOneThatWaits() throws Exception {
        assertThat(controller.previews.isFair()).isTrue();
        controller.previews.acquireUninterruptibly(ImportController.CONCURRENT_PREVIEWS);
        // Somebody waits for both slots, and one comes free: not enough for them yet.
        Thread waiter = Thread.ofPlatform().daemon().start(
                () -> controller.previews.acquireUninterruptibly(ImportController.CONCURRENT_PREVIEWS));
        while (!controller.previews.hasQueuedThreads()) {
            Thread.onSpinWait();
        }
        controller.previews.release();
        assertThat(controller.previews.availablePermits()).isEqualTo(1);

        assertThatThrownBy(() -> controller.preview(null))
                .isInstanceOf(ImportController.ImportsBusyException.class);
        verifyNoInteractions(users, imports);

        controller.previews.release();
        waiter.join(5_000);
        assertThat(waiter.isAlive()).isFalse();
    }

    @Test
    void aContinuationThatGetsNoSlotIsToldBusyAndTakesNone() throws Exception {
        controller.previews.acquireUninterruptibly(ImportController.CONCURRENT_PREVIEWS);
        Throwable[] thrown = new Throwable[1];
        boolean[] stillInterrupted = new boolean[1];
        Thread waiting = Thread.ofPlatform().daemon().start(() -> {
            try {
                controller.resume("next");
            } catch (RuntimeException e) {
                thrown[0] = e;
            }
            stillInterrupted[0] = Thread.currentThread().isInterrupted();
        });
        while (!controller.previews.hasQueuedThreads() && waiting.isAlive()) {
            Thread.onSpinWait();
        }

        // The request is given up before a slot comes free.
        waiting.interrupt();
        waiting.join(5_000);

        assertThat(thrown[0]).isInstanceOf(ImportController.ImportsBusyException.class);
        assertThat(stillInterrupted[0]).isTrue();
        verifyNoInteractions(users, imports);
        assertThat(controller.previews.availablePermits()).isZero();
    }

    @Test
    void aContinuationWaitsTenSecondsAtTheMost() {
        // With the fifteen a batch may take, inside the thirty an app waits for an answer.
        assertThat(ImportController.CONTINUATION_WAIT_SECONDS).isEqualTo(10);
    }

    @Test
    void theNextBatchSpeaksTheLanguageToo() {
        ContentLanguage language = mock(ContentLanguage.class);
        when(language.ofCurrentRequest()).thenReturn(Optional.of("de"));
        when(imports.resume(any(), any(), anyInt(), any())).thenAnswer(asked -> new ImportService.Preview(
                ImportSource.UNKNOWN, List.of(), List.of(Words.say("import.empty")), List.of(), 0, 0, 0, null));

        assertThat(new ImportController(users, imports, mock(ImportProperties.class), language)
                .resume("x").problems()).containsExactly("Die Datei ist leer.");
    }

    @Test
    void busyIsA429ProblemWithRetryAfter() {
        ResponseEntity<ProblemDetail> response =
                new ApiExceptionHandler().onImportsBusy(new ImportController.ImportsBusyException());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))
                .isEqualTo(Long.toString(ImportController.BUSY_RETRY_SECONDS));
        assertThat(response.getBody().getStatus()).isEqualTo(429);
    }
}

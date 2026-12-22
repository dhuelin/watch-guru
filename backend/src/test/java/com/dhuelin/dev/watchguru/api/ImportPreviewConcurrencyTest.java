package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.config.ImportProperties;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Previews are heavy, so only a few are read at once, for all accounts together. */
class ImportPreviewConcurrencyTest {

    private final CurrentUserService users = mock(CurrentUserService.class);
    private final ImportService imports = mock(ImportService.class);
    private final ImportController controller = new ImportController(users, imports, mock(ImportProperties.class));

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
    void aFailedPreviewGivesItsSlotBack() {
        when(users.require()).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> controller.preview(null)).isInstanceOf(IllegalStateException.class);
        assertThat(controller.previews.availablePermits()).isEqualTo(ImportController.CONCURRENT_PREVIEWS);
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

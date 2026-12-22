package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.config.ImportProperties;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.Semaphore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** Previews are heavy, so only a few are read at once, for all accounts together. */
class ImportPreviewConcurrencyTest {

    @Test
    void aPreviewBeyondTheCapIsTurnedAwayBeforeAnythingIsRead() {
        CurrentUserService users = mock(CurrentUserService.class);
        ImportService imports = mock(ImportService.class);
        ImportController controller = new ImportController(users, imports, mock(ImportProperties.class));
        Semaphore previews = (Semaphore) ReflectionTestUtils.getField(controller, "previews");
        assertThat(previews.availablePermits()).isEqualTo(ImportController.CONCURRENT_PREVIEWS);
        previews.acquireUninterruptibly(ImportController.CONCURRENT_PREVIEWS);

        assertThatThrownBy(() -> controller.preview(null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        verifyNoInteractions(users, imports);
        assertThat(previews.availablePermits()).isZero();
    }
}

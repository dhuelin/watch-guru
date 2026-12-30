package com.dhuelin.dev.watchguru.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.dhuelin.dev.watchguru.common.ProblemCode;
import com.dhuelin.dev.watchguru.security.password.PasswordAuthException;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

/** How long a refused email sign-in step tells the caller to wait. */
class RetryAfterTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    private String retryAfter(Duration wait) {
        return handler.onPasswordAuth(new PasswordAuthException(
                HttpStatus.TOO_MANY_REQUESTS, ProblemCode.TOO_MANY_ATTEMPTS, "Too many tries.", wait))
                .getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
    }

    @Test
    @DisplayName("the wait is rounded up to whole seconds, so a caller that waits that long is not refused once more")
    void roundedUp() {
        assertThat(retryAfter(Duration.ofMillis(59_500))).isEqualTo("60");
        assertThat(retryAfter(Duration.ofSeconds(900))).isEqualTo("900");
        assertThat(retryAfter(Duration.ofMillis(400))).isEqualTo("1");
        assertThat(retryAfter(Duration.ZERO)).isEqualTo("1");
    }

    @Test
    @DisplayName("a row changed at the same moment is a conflict to try again, not a server error (#500)")
    void versionConflict() {
        assertThat(handler.onVersionConflict(new ObjectOptimisticLockingFailureException("item", 1L)).getStatus())
                .isEqualTo(409);
    }

    @Test
    @DisplayName("a refusal without a wait names none")
    void noneWithoutAWait() {
        assertThat(handler.onPasswordAuth(new PasswordAuthException(
                HttpStatus.BAD_REQUEST, ProblemCode.INVALID_CODE, "That code is not right."))
                .getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
    }
}

package com.dhuelin.dev.watchguru.security.password;

import com.dhuelin.dev.watchguru.common.ProblemCode;
import org.springframework.http.HttpStatus;

import java.time.Duration;

/** A refused email sign-in step (#213), with a stable code the apps map to their own words. */
public class PasswordAuthException extends RuntimeException {

    private final HttpStatus status;
    private final ProblemCode code;
    private final Duration retryAfter;

    public PasswordAuthException(HttpStatus status, ProblemCode code, String message) {
        this(status, code, message, null);
    }

    /** @param retryAfter how long until the same request can succeed, sent as {@code Retry-After}; or null */
    public PasswordAuthException(HttpStatus status, ProblemCode code, String message, Duration retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }

    public HttpStatus status() {
        return status;
    }

    public ProblemCode code() {
        return code;
    }
}

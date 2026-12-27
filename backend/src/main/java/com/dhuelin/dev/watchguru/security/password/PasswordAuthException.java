package com.dhuelin.dev.watchguru.security.password;

import org.springframework.http.HttpStatus;

import java.time.Duration;

/**
 * A refused email sign-in step (#213), with a stable code the apps map to
 * their own words: {@code invalid_credentials}, {@code invalid_code},
 * {@code invalid_email}, {@code weak_password}, {@code too_many_attempts},
 * {@code too_many_codes}, {@code account_conflict}, {@code not_available}.
 */
public class PasswordAuthException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Duration retryAfter;

    public PasswordAuthException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    /** @param retryAfter how long until the same request can succeed, sent as {@code Retry-After}; or null */
    public PasswordAuthException(HttpStatus status, String code, String message, Duration retryAfter) {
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

    public String code() {
        return code;
    }
}

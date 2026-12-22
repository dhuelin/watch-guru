package com.dhuelin.dev.watchguru.security.password;

import org.springframework.http.HttpStatus;

/**
 * A refused email sign-in step (#213), with a stable code the apps map to
 * their own words: {@code invalid_credentials}, {@code invalid_code},
 * {@code weak_password}, {@code too_many_attempts}, {@code account_conflict}.
 */
public class PasswordAuthException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public PasswordAuthException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}

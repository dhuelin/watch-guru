package com.dhuelin.dev.watchguru.social;

import org.springframework.http.HttpStatus;

/**
 * A social request that cannot be done, with a stable {@link #code} the apps
 * can branch on. The message is for logs and for a developer reading the
 * response; the apps show their own localised text for each code.
 */
public class SocialException extends RuntimeException {

    /** The feature is switched off on this server. */
    public static final String DISABLED = "social_disabled";
    /** The caller has no social profile yet. */
    public static final String PROFILE_REQUIRED = "social_profile_required";
    /** The caller has not accepted the current community guidelines. */
    public static final String GUIDELINES_REQUIRED = "guidelines_not_accepted";
    public static final String HANDLE_TAKEN = "handle_taken";
    public static final String HANDLE_INVALID = "handle_invalid";
    /** A handle or name the content filter or the reserved list refused. */
    public static final String NOT_ALLOWED = "content_not_allowed";
    public static final String USER_NOT_FOUND = "user_not_found";
    public static final String SELF = "not_yourself";

    private final HttpStatus status;
    private final String code;

    public SocialException(HttpStatus status, String code, String message) {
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

    static SocialException notFound() {
        // One answer for "does not exist", "has blocked you" and "is private",
        // so that the response cannot be used to tell them apart.
        return new SocialException(HttpStatus.NOT_FOUND, USER_NOT_FOUND, "No such user.");
    }
}

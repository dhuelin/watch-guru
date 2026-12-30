package com.dhuelin.dev.watchguru.common;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Why a request was refused, for the apps to branch on: the {@code code} of a
 * problem response. Part of the published contract (#476), and installed apps
 * know these words: add to them, never rename one.
 */
public enum ProblemCode {

    /** Something else is being saved; the same request may go through in a moment. */
    BUSY,

    // Email sign-in (#213).
    INVALID_CREDENTIALS,
    INVALID_CODE,
    INVALID_EMAIL,
    WEAK_PASSWORD,
    TOO_MANY_ATTEMPTS,
    TOO_MANY_CODES,
    ACCOUNT_CONFLICT,
    NOT_AVAILABLE,

    // Friends and quizzes; described in SocialException.
    SOCIAL_DISABLED,
    SOCIAL_PROFILE_REQUIRED,
    GUIDELINES_NOT_ACCEPTED,
    HANDLE_TAKEN,
    HANDLE_INVALID,
    CONTENT_NOT_ALLOWED,
    USER_NOT_FOUND,
    NOT_YOURSELF,
    PROFILE_HIDDEN,
    SOCIAL_BANNED,
    TOO_MANY_FOLLOWS,
    TOO_MANY_REPORTS,
    TOO_MANY_RECOMMENDATIONS,
    RECIPIENTS_INVALID,
    NOTE_INVALID,
    TITLE_NOT_FOUND,
    RECOMMENDATION_NOT_FOUND,
    PROFILE_PRIVATE,
    QUIZ_NOT_FOUND,
    QUIZ_INVALID,
    TOO_MANY_QUIZZES,
    QUIZ_OWN,
    QUIZ_NOT_TAKEN,
    CONNECTIONS_PRIVATE,
    NAME_INVALID;

    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }
}

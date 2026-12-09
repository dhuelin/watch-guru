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
    /** A moderator has hidden the caller: they can manage their own profile, not reach others. */
    public static final String HIDDEN = "profile_hidden";
    /** A moderator has barred the caller from having a profile. */
    public static final String BANNED = "social_banned";
    public static final String TOO_MANY_FOLLOWS = "too_many_follows";
    public static final String TOO_MANY_REPORTS = "too_many_reports";
    public static final String TOO_MANY_RECOMMENDATIONS = "too_many_recommendations";
    /** No recipients, or more than one recommendation may go to. */
    public static final String RECIPIENTS_INVALID = "recipients_invalid";
    /** A recommendation's note is too long. */
    public static final String NOTE_INVALID = "note_invalid";
    /** The title does not exist, or may not be recommended (adult titles). */
    public static final String TITLE_NOT_FOUND = "title_not_found";
    public static final String RECOMMENDATION_NOT_FOUND = "recommendation_not_found";
    /** Writing a quiz needs a profile other people can see. */
    public static final String PROFILE_PRIVATE = "profile_private";
    public static final String QUIZ_NOT_FOUND = "quiz_not_found";
    /** A quiz that is not three to fifteen well-formed questions. */
    public static final String QUIZ_INVALID = "quiz_invalid";
    public static final String TOO_MANY_QUIZZES = "too_many_quizzes";
    /** Rating or flagging one's own quiz. */
    public static final String QUIZ_OWN = "quiz_own";
    /** Rating or flagging a quiz before taking it. */
    public static final String QUIZ_NOT_TAKEN = "quiz_not_taken";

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

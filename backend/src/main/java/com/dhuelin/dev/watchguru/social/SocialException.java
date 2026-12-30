package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.common.ProblemCode;
import org.springframework.http.HttpStatus;

/**
 * A social request that cannot be done, with a stable {@link #code} the apps
 * can branch on. The message is for logs and for a developer reading the
 * response; the apps show their own localised text for each code.
 */
public class SocialException extends RuntimeException {

    /** The feature is switched off on this server. */
    public static final ProblemCode DISABLED = ProblemCode.SOCIAL_DISABLED;
    /** The caller has no social profile yet. */
    public static final ProblemCode PROFILE_REQUIRED = ProblemCode.SOCIAL_PROFILE_REQUIRED;
    /** The caller has not accepted the current community guidelines. */
    public static final ProblemCode GUIDELINES_REQUIRED = ProblemCode.GUIDELINES_NOT_ACCEPTED;
    public static final ProblemCode HANDLE_TAKEN = ProblemCode.HANDLE_TAKEN;
    public static final ProblemCode HANDLE_INVALID = ProblemCode.HANDLE_INVALID;
    /** A handle or name the content filter or the reserved list refused. */
    public static final ProblemCode NOT_ALLOWED = ProblemCode.CONTENT_NOT_ALLOWED;
    public static final ProblemCode USER_NOT_FOUND = ProblemCode.USER_NOT_FOUND;
    public static final ProblemCode SELF = ProblemCode.NOT_YOURSELF;
    /** A moderator has hidden the caller: they can manage their own profile, not reach others. */
    public static final ProblemCode HIDDEN = ProblemCode.PROFILE_HIDDEN;
    /** A moderator has barred the caller from having a profile. */
    public static final ProblemCode BANNED = ProblemCode.SOCIAL_BANNED;
    public static final ProblemCode TOO_MANY_FOLLOWS = ProblemCode.TOO_MANY_FOLLOWS;
    public static final ProblemCode TOO_MANY_REPORTS = ProblemCode.TOO_MANY_REPORTS;
    public static final ProblemCode TOO_MANY_RECOMMENDATIONS = ProblemCode.TOO_MANY_RECOMMENDATIONS;
    /** No recipients, or more than one recommendation may go to. */
    public static final ProblemCode RECIPIENTS_INVALID = ProblemCode.RECIPIENTS_INVALID;
    /** A recommendation's note is too long. */
    public static final ProblemCode NOTE_INVALID = ProblemCode.NOTE_INVALID;
    /** The title does not exist, or may not be recommended (adult titles). */
    public static final ProblemCode TITLE_NOT_FOUND = ProblemCode.TITLE_NOT_FOUND;
    public static final ProblemCode RECOMMENDATION_NOT_FOUND = ProblemCode.RECOMMENDATION_NOT_FOUND;
    /** Writing a quiz needs a profile other people can see. */
    public static final ProblemCode PROFILE_PRIVATE = ProblemCode.PROFILE_PRIVATE;
    public static final ProblemCode QUIZ_NOT_FOUND = ProblemCode.QUIZ_NOT_FOUND;
    /** A quiz that is not three to fifteen well-formed questions. */
    public static final ProblemCode QUIZ_INVALID = ProblemCode.QUIZ_INVALID;
    public static final ProblemCode TOO_MANY_QUIZZES = ProblemCode.TOO_MANY_QUIZZES;
    /** Rating or flagging one's own quiz. */
    public static final ProblemCode QUIZ_OWN = ProblemCode.QUIZ_OWN;
    /** Rating or flagging a quiz before taking it. */
    public static final ProblemCode QUIZ_NOT_TAKEN = ProblemCode.QUIZ_NOT_TAKEN;

    private final HttpStatus status;
    private final ProblemCode code;

    public SocialException(HttpStatus status, ProblemCode code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public ProblemCode code() {
        return code;
    }

    static SocialException notFound() {
        // One answer for "does not exist", "has blocked you" and "is private",
        // so that the response cannot be used to tell them apart.
        return new SocialException(HttpStatus.NOT_FOUND, USER_NOT_FOUND, "No such user.");
    }
}

package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.common.DatabaseTrouble;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.common.ProblemCode;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.MetadataProviderNotConfiguredException;
import com.dhuelin.dev.watchguru.security.AccountConflictException;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.security.RequestBodyLimitFilter;
import com.dhuelin.dev.watchguru.security.session.SessionService;
import com.dhuelin.dev.watchguru.streaming.mediaserver.MediaServerLinkService;
import com.dhuelin.dev.watchguru.streaming.mediaserver.WebhookAuthenticationException;
import com.dhuelin.dev.watchguru.streaming.plex.PlexConnectionService;
import com.dhuelin.dev.watchguru.streaming.plex.PlexException;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktConnectionService;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktException;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.util.DisconnectedClientHelper;

import java.util.stream.Collectors;

/**
 * Maps every exception onto an RFC 9457 problem response: the application's
 * own below, and through the base class what Spring raises itself, a missing
 * parameter or an unknown path, which used to be answered in Boot's own shape
 * without the message (#476).
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail onNotFound(NotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    /**
     * A sign-in whose email address already belongs to a different account.
     *
     * <p>409 rather than quietly creating a second account: to the user, a
     * duplicate account is indistinguishable from having lost everything they
     * ever tracked.
     */
    /**
     * A provider token this service will not accept, at the exchange endpoint.
     *
     * <p>401 with a deliberately flat message. Saying which check failed --
     * unknown issuer, bad signature, wrong audience, expired -- would tell an
     * attacker probing the endpoint exactly how far they got.
     */
    @ExceptionHandler(JwtException.class)
    ProblemDetail onBadProviderToken(JwtException e) {
        log.debug("Rejected a provider token at the exchange endpoint: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
                "That sign-in could not be verified. Please try again.");
    }

    /** A refresh token that is unknown, spent, revoked or expired. */
    @ExceptionHandler(SessionService.InvalidSessionException.class)
    ProblemDetail onInvalidSession(SessionService.InvalidSessionException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, e.getMessage());
    }

    /**
     * A still-valid access token for an account that has since been deleted.
     *
     * <p>401 rather than 404: from the client's point of view this is a dead
     * session, and the correct response is to sign in again rather than to
     * retry the call.
     */
    @ExceptionHandler(ImportController.ImportsBusyException.class)
    org.springframework.http.ResponseEntity<ProblemDetail> onImportsBusy(ImportController.ImportsBusyException e) {
        return org.springframework.http.ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(org.springframework.http.HttpHeaders.RETRY_AFTER,
                        Long.toString(ImportController.BUSY_RETRY_SECONDS))
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
    }

    @ExceptionHandler(CurrentUserService.SessionUserGoneException.class)
    ProblemDetail onSessionUserGone(CurrentUserService.SessionUserGoneException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, e.getMessage());
    }

    /**
     * A webhook delivery whose token opens nothing.
     *
     * <p>401 and one flat message for every cause. The caller is somebody's
     * Plex server, or somebody guessing; neither needs to learn whether the
     * link exists, whether the secret was close, or whether it was
     * disconnected.
     */
    @ExceptionHandler(WebhookAuthenticationException.class)
    ProblemDetail onWebhookRejected(WebhookAuthenticationException e) {
        log.debug("Rejected a webhook delivery: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
                "That webhook URL is not valid.");
    }

    /**
     * Trakt cannot be connected here: no application registered, no key to
     * seal the token with, or an authorisation link that has expired.
     *
     * <p>409 rather than 500, because nothing is broken -- the request cannot
     * be honoured in this deployment's current state, and the message says
     * which state that is.
     */
    @ExceptionHandler(TraktConnectionService.NotAvailableException.class)
    ProblemDetail onTraktUnavailable(TraktConnectionService.NotAvailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /**
     * A media server connection that cannot be made as asked for -- today,
     * only a Jellyfin or Emby link with no username to filter on.
     *
     * <p>409 rather than 400: the request is well formed, and what is missing
     * is something only the user can supply.
     */
    @ExceptionHandler(MediaServerLinkService.NotAvailableException.class)
    ProblemDetail onMediaServerRefused(MediaServerLinkService.NotAvailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** A Plex sign-in that cannot start or finish; 409 for Trakt's reason. */
    @ExceptionHandler(PlexConnectionService.NotAvailableException.class)
    ProblemDetail onPlexUnavailable(PlexConnectionService.NotAvailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** plex.tv refused or could not be reached. */
    @ExceptionHandler(PlexException.class)
    ProblemDetail onPlexFailure(PlexException e) {
        log.warn("Plex call failed: {}", e.getMessage());
        return e.isAuthFailure()
                ? ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                        "Your Plex sign-in has expired. Sign in with Plex again.")
                : ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                        "Plex could not be reached. Try again in a few minutes.");
    }

    /** Trakt itself refused or could not be reached. */
    @ExceptionHandler(TraktException.class)
    ProblemDetail onTraktFailure(TraktException e) {
        log.warn("Trakt call failed: {}", e.getMessage());
        return e.isAuthFailure()
                ? ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                        "Trakt access has expired. Connect Trakt again.")
                : ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                        "Trakt could not be reached. Try again in a few minutes.");
    }

    /**
     * A social request that cannot be done. The {@code code} property is what
     * the apps branch on; the detail is English for a developer.
     */
    @ExceptionHandler(com.dhuelin.dev.watchguru.social.SocialException.class)
    ProblemDetail onSocial(com.dhuelin.dev.watchguru.social.SocialException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
        problem.setProperty("code", e.code().wire());
        return problem;
    }

    /** A refused email sign-in step (#213), with a code the apps map to their own words. */
    @ExceptionHandler(com.dhuelin.dev.watchguru.security.password.PasswordAuthException.class)
    org.springframework.http.ResponseEntity<ProblemDetail> onPasswordAuth(
            com.dhuelin.dev.watchguru.security.password.PasswordAuthException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
        problem.setProperty("code", e.code().wire());
        var answer = org.springframework.http.ResponseEntity.status(e.status());
        if (e.retryAfter() != null) {
            answer.header(org.springframework.http.HttpHeaders.RETRY_AFTER,
                    // Rounded up: a caller that waits exactly this long is not refused once more.
                    Long.toString(Math.max(1, (e.retryAfter().toMillis() + 999) / 1000)));
        }
        return answer.body(problem);
    }

    @ExceptionHandler(AccountConflictException.class)
    ProblemDetail onAccountConflict(AccountConflictException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /**
     * A write the database refused because of what is already there.
     *
     * <p>409 rather than 500: the request is well formed and the service is
     * healthy -- it lost a race with an identical one, which is what two
     * retries of the same queued viewing arriving together look like. Logged at
     * warn all the same, because a violation that is *not* a race is a bug and
     * a quiet 409 would hide it.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail onDataIntegrityViolation(DataIntegrityViolationException e) {
        // The cause's class, not the exception: Postgres puts the offending
        // values in its message -- an email address, for one -- and those do
        // not belong in the logs.
        log.warn("A write was refused by a database constraint: {}",
                e.getMostSpecificCause().getClass().getName());
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "That change conflicts with something already recorded.");
    }

    /**
     * The row changed between reading and writing it. 409, which the apps'
     * queues send again, and not the 500 that says something is broken (#500).
     */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail onVersionConflict(OptimisticLockingFailureException e) {
        log.warn("A write met another one of the same row: {}", e.getClass().getSimpleName());
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "That was changed at the same moment. Please try again.");
    }

    /**
     * A lock not won within {@code lock_timeout}, or a deadlock's loser: the
     * same request may well go through in a moment (#500). The code and the
     * header tell the apps this 503 from the one for a catalogue that is down.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    org.springframework.http.ResponseEntity<ProblemDetail> onLockNotWon(PessimisticLockingFailureException e) {
        return busy(e);
    }

    /**
     * The same from plain SQL: Spring does not know Postgres' state for a
     * lock timeout and calls it uncategorized. Any other is as unexpected as
     * the rest.
     */
    @ExceptionHandler(UncategorizedSQLException.class)
    org.springframework.http.ResponseEntity<ProblemDetail> onUncategorized(
            UncategorizedSQLException e, WebRequest request, HttpServletResponse response) throws Exception {
        return DatabaseTrouble.isLockTimeout(e) ? busy(e) : onAnythingElse(e, request, response);
    }

    /**
     * What nothing above expects: logged here, since nothing is thrown past
     * this for the container to log, and answered without a word of it.
     *
     * <p>Rethrown once an answer is on its way: the container then breaks the
     * connection off, where a normal end would pass half an export off as a
     * whole one.
     *
     * <p>Because this matches everything, Spring no longer looks at causes:
     * an exception handled above has to arrive here as itself, not wrapped.
     */
    @ExceptionHandler(Exception.class)
    org.springframework.http.ResponseEntity<ProblemDetail> onAnythingElse(
            Exception e, WebRequest request, HttpServletResponse response) throws Exception {
        if (response.isCommitted()) {
            throw e;
        }
        logFailure(e, request);
        return org.springframework.http.ResponseEntity.internalServerError()
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Something went wrong. Please try again later."));
    }

    /** Not ours: Spring Security turns these into its 401 and 403. */
    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    void onSecurity(Exception e) throws Exception {
        throw e;
    }

    /**
     * What the base class answers with a 500, such as a response that cannot
     * be written as JSON, it answers without a word in the log. A phone that
     * hung up is no failure, and half an answer is broken off, as above.
     */
    @Override
    protected org.springframework.http.ResponseEntity<Object> handleExceptionInternal(
            Exception e, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (status.is5xxServerError() && !DisconnectedClientHelper.isClientDisconnectedException(e)) {
            if (e instanceof RuntimeException failure && request instanceof ServletWebRequest web
                    && web.getResponse() != null && web.getResponse().isCommitted()) {
                throw failure;
            }
            logFailure(e, request);
        }
        return super.handleExceptionInternal(e, body, headers, status, request);
    }

    private static void logFailure(Exception e, WebRequest request) {
        // The route's pattern, never the address: a webhook's holds its secret.
        log.error("A request failed: {}", request.getAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST), e);
    }

    private static org.springframework.http.ResponseEntity<ProblemDetail> busy(DataAccessException e) {
        // The class only: Postgres puts the row it waited for in its message.
        log.warn("A lock was not won: {}", e.getMostSpecificCause().getClass().getName());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Something else is still being saved. Please try again in a moment.");
        problem.setProperty("code", ProblemCode.BUSY.wire());
        return org.springframework.http.ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(org.springframework.http.HttpHeaders.RETRY_AFTER, "5")
                .body(problem);
    }

    /**
     * A body that ran past {@link RequestBodyLimitFilter}'s cap while being
     * read: 413, the same answer a declared oversize length gets.
     */
    @Override
    protected org.springframework.http.ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof RequestBodyLimitFilter.BodyTooLargeException) {
                return handleExceptionInternal(e, ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE,
                        "That request is too large."), headers, HttpStatus.CONTENT_TOO_LARGE, request);
            }
        }
        return super.handleHttpMessageNotReadable(e, headers, status, request);
    }

    @Override
    protected org.springframework.http.ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return handleExceptionInternal(e, ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                detail.isBlank() ? "Request validation failed" : detail), headers, status, request);
    }

    /**
     * Missing provider configuration is our fault, not the provider's, so it is
     * reported as 503 rather than 502.
     */
    @ExceptionHandler(MetadataProviderNotConfiguredException.class)
    ProblemDetail onProviderNotConfigured(MetadataProviderNotConfiguredException e) {
        log.error("Metadata provider is not configured: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    /**
     * Upstream metadata failures are reported as 502: the request was valid but
     * the provider could not answer it.
     */
    @ExceptionHandler(MetadataProviderException.class)
    ProblemDetail onProviderFailure(MetadataProviderException e) {
        log.warn("Metadata provider failure: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }
}

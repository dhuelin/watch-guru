package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.config.ImportProperties;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportParser;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.function.Supplier;

/**
 * Reading an existing viewing history in from another service.
 *
 * <p>Two calls, never one. The preview is what the user agrees to; the commit
 * writes only what came back from them. An import that silently marked four
 * hundred titles watched -- some of them wrongly -- would be worse than no
 * import at all, and undoing it by hand is the worst first hour a tracking app
 * can offer.
 */
@RestController
@RequestMapping("/api/v1/me/imports")
public class ImportController {

    /**
     * Previews read in parallel, for everybody together. The body (up to
     * 12 MB) is already parsed when this is checked, but decoding, inflating
     * a ZIP to up to 30 MB, parsing and matching come after, and they are
     * most of the memory; the per-account budget in RateLimitFilter does not
     * stop several accounts doing it at once on one small machine. An import
     * is rare and a retry a few seconds later is cheap. A continuation takes
     * one of the same slots, as it matches the rows of its file that still
     * wait, and it waits for one: its file is already here, and an app from
     * before #592 that is told to come back later has to start again.
     */
    static final int CONCURRENT_PREVIEWS = 2;
    /** About one preview's provider lookups (lookup-time-per-request). */
    static final long BUSY_RETRY_SECONDS = 15;
    /**
     * How long a continuation waits for a slot. With the time a batch takes
     * (lookup-time-per-request) it stays inside what the apps wait for an
     * answer, 30 seconds on Android.
     */
    static final long CONTINUATION_WAIT_SECONDS = 10;
    /** In the order they asked: a continuation that waits is served before a file that comes in. */
    final java.util.concurrent.Semaphore previews = new java.util.concurrent.Semaphore(CONCURRENT_PREVIEWS, true);

    private final CurrentUserService currentUser;
    private final ImportService imports;
    private final ImportProperties properties;
    private final ContentLanguage language;

    public ImportController(CurrentUserService currentUser,
                            ImportService imports,
                            ImportProperties properties,
                            ContentLanguage language) {
        this.currentUser = currentUser;
        this.imports = imports;
        this.properties = properties;
        this.language = language;
    }

    /**
     * The work of an import, with what it says about the file in the
     * language the app shows (#424): its notes, its problems, why a row found
     * no title, the name of a list nobody named.
     */
    private <T> T said(Supplier<T> work) {
        return Words.in(language.ofCurrentRequest().orElse(null), work);
    }

    /**
     * Reads a file and says what it would do. Writes nothing.
     *
     * <p>A big file is matched a batch at a time: the answer then carries a
     * {@code continuation} and the client asks {@link #resume} for the rest.
     */
    @PostMapping("/preview")
    @Operation(operationId = "previewImport")
    public Responses.ImportPreviewResponse preview(@Valid @RequestBody Requests.PreviewImport request) {
        if (!slot(0)) {
            throw new ImportsBusyException();
        }
        try {
            AppUser user = currentUser.require();
            return said(() -> toResponse(imports.start(user, read(request),
                    properties.providerLookupsPerImport(), properties.lookupTimePerRequest(),
                    Boolean.TRUE.equals(request.stepwise()), Boolean.TRUE.equals(request.paged()))));
        } finally {
            previews.release();
        }
    }

    /** Text as text; a ZIP arrives base64-encoded, since the body is JSON. */
    private static ImportParser.Parsed read(Requests.PreviewImport request) {
        if (request.contentBase64() != null && !request.contentBase64().isBlank()) {
            byte[] zip;
            try {
                // Strict: a MIME decoder skips what it does not understand,
                // so junk would read as an empty archive rather than a 400.
                zip = java.util.Base64.getDecoder().decode(request.contentBase64().replaceAll("\\s", ""));
            } catch (IllegalArgumentException e) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "contentBase64 is not base64");
            }
            return ImportParser.parseZip(zip);
        }
        if (request.content() == null || request.content().isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "content or contentBase64 is required");
        }
        return ImportParser.parse(request.content(), request.fileName());
    }

    /** Matches the next batch of a file a preview started. 404 once it has expired. */
    @PostMapping("/preview/{continuation}")
    @Operation(operationId = "continueImportPreview")
    public Responses.ImportPreviewResponse resume(@PathVariable String continuation) {
        if (!slot(CONTINUATION_WAIT_SECONDS)) {
            throw new ImportsBusyException();
        }
        try {
            AppUser user = currentUser.require();
            return said(() -> toResponse(imports.resume(user, continuation,
                    properties.providerLookupsPerImport(), properties.lookupTimePerRequest())));
        } finally {
            previews.release();
        }
    }

    /**
     * More rows of a preview that asked for pages, from the row at
     * {@code from} on. Takes no slot: they are matched already. 404 once the
     * file has expired, which is soon after its last page went out.
     */
    @GetMapping("/preview/{continuation}/rows")
    @Operation(operationId = "getImportPreviewRows")
    public Responses.ImportRowsResponse rows(@PathVariable String continuation,
                                             @RequestParam @Min(0) int from) {
        AppUser user = currentUser.require();
        return new Responses.ImportRowsResponse(
                imports.rows(user, continuation, from).stream().map(ImportController::toRow).toList());
    }

    /**
     * A slot, waited for that long. Asked with a time even at nought: only
     * then do those who already wait come first.
     */
    private boolean slot(long seconds) {
        try {
            return previews.tryAcquire(seconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static Responses.ImportPreviewResponse toResponse(ImportService.Preview preview) {
        return new Responses.ImportPreviewResponse(
                preview.source(),
                preview.rows().stream().map(ImportController::toRow).toList(),
                preview.problems(),
                preview.warnings(),
                preview.alreadyImported(),
                preview.pendingRows(),
                preview.totalRows(),
                preview.continuation());
    }

    /** Writes the rows the user accepted. */
    @PostMapping
    @Operation(operationId = "commitImport")
    public Responses.ImportResultResponse commit(@Valid @RequestBody Requests.CommitImport request) {
        List<MatchedRow> rows = request.rows().stream()
                .map(ImportController::toMatched)
                .toList();

        AppUser user = currentUser.require();
        ImportService.Result result = said(() -> imports.commit(user, rows));
        return new Responses.ImportResultResponse(
                result.imported(), result.skipped(), result.failed(), result.problems());
    }

    private static Responses.ImportRowResponse toRow(MatchedRow matched) {
        ImportRow row = matched.row();
        return new Responses.ImportRowResponse(
                row.sourceRef(),
                row.titleText(),
                row.year(),
                row.imdbId(),
                row.seasonNumber(),
                row.episodeNumber(),
                row.episodeName(),
                row.watchedAt(),
                row.rating(),
                matched.status(),
                matched.titleId(),
                matched.titleName(),
                matched.episodeId(),
                matched.episodeCode(),
                matched.candidates().stream()
                        .map(c -> new Responses.ImportCandidateResponse(c.titleId(), c.titleName(), c.year()))
                        .toList(),
                matched.note());
    }

    /**
     * Rebuilds a row from what the client sent back.
     *
     * <p>Only the fields a write needs. The season and episode among them: a
     * row whose series the user has just picked has no episode id yet, and
     * without them it would read as "watched the whole series" (#445).
     *
     * <p>The title id is taken as given, because for an ambiguous row it is
     * the user's own choice between the candidates they were shown, and a
     * catalogue title is public data -- there is nothing here that one user
     * could name and another may not.
     */
    private static MatchedRow toMatched(Requests.ImportSelection selection) {
        ImportRow row = new ImportRow(
                selection.sourceRef(),
                selection.titleText() == null ? "" : selection.titleText(),
                null, null, null,
                selection.seasonNumber(),
                selection.episodeNumber(),
                selection.episodeName(),
                selection.watchedAt(),
                selection.rating());

        return MatchedRow.matched(row, selection.titleId(), selection.titleText(),
                selection.episodeId(), null, null);
    }

    /** Every slot is taken; ApiExceptionHandler answers 429 with Retry-After. */
    public static class ImportsBusyException extends RuntimeException {
        ImportsBusyException() {
            super("Other imports are being read right now. Please try again in a moment.");
        }
    }
}

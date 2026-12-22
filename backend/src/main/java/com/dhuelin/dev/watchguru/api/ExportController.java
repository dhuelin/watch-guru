package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.export.DataExport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * "Export my data" (#329): the signed-in user's data as a ZIP of CSV files.
 *
 * <p>Once every {@link #INTERVAL} per account, kept in memory: the backend
 * runs as one machine, and a restart only allows one export sooner. Enough
 * to stop a client stuck in a loop from reading a whole history over and
 * over, while a share sheet that was dismissed can be tried again soon.
 */
@RestController
@RequestMapping("/api/v1/me")
public class ExportController {

    static final Duration INTERVAL = Duration.ofMinutes(5);
    static final MediaType ZIP = MediaType.parseMediaType("application/zip");

    private final CurrentUserService currentUser;
    private final DataExport export;
    private final Clock clock;
    private final Map<Long, Instant> lastExport = new ConcurrentHashMap<>();

    public ExportController(CurrentUserService currentUser, DataExport export, Clock clock) {
        this.currentUser = currentUser;
        this.export = export;
        this.clock = clock;
    }

    @GetMapping(value = "/export", produces = "application/zip")
    @Operation(operationId = "exportMyData", responses = {
            @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/zip",
                    schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "429", description = "An export was made less than five minutes ago",
                    content = @Content())
    })
    public ResponseEntity<byte[]> export() {
        AppUser user = currentUser.require();
        Instant now = Instant.now(clock);
        // The slot is taken before the export runs, atomically, so two
        // requests at once cannot both get through; a failed export frees it.
        var granted = new AtomicBoolean();
        Instant held = lastExport.compute(user.getId(), (id, previous) -> {
            if (previous != null && previous.plus(INTERVAL).isAfter(now)) {
                return previous;
            }
            granted.set(true);
            return now;
        });
        if (!granted.get()) {
            long wait = Duration.between(now, held.plus(INTERVAL)).toSeconds() + 1;
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(wait))
                    .build();
        }
        byte[] zip;
        try {
            zip = export.export(user);
        } catch (RuntimeException e) {
            lastExport.remove(user.getId(), now);
            throw e;
        }
        String name = "watch-guru-export-" + now.atOffset(ZoneOffset.UTC).toLocalDate() + ".zip";
        return ResponseEntity.ok()
                .contentType(ZIP)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                // Personal data: never kept by a cache on the way.
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(zip);
    }
}

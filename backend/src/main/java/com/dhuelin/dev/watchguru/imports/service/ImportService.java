package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.common.DatabaseTrouble;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.dhuelin.dev.watchguru.common.NotFoundException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reading somebody's viewing history in, in two steps.
 *
 * <p>Preview then commit, deliberately. An import that silently marks four
 * hundred titles watched -- some of them wrongly -- is worse than no import at
 * all, and the only person who can tell a right match from a plausible one is
 * the person who watched them.
 *
 * <p>No stored state between preview and commit: the preview goes back to the
 * client, the client sends back what the user accepted. The one exception is
 * a file too big to match in one request, which is held in memory for a few
 * minutes while the client asks for the next batch (see {@link ImportJobs});
 * nothing about it ever reaches the database.
 */
@Service
public class ImportService {

    private static final Logger log = LoggerFactory.getLogger(ImportService.class);

    /**
     * Series whose episode list one commit may ask for, and for how long. The
     * apps commit in slices, and only a series the user picked by hand, whose
     * episodes were never fetched, needs one.
     */
    private static final int COMMIT_LOOKUPS = 20;
    private static final Duration COMMIT_LOOKUP_TIME = Duration.ofSeconds(20);

    /** Rows in one page of a preview: well under a megabyte for ordinary rows. */
    public static final int PAGE_ROWS = 2_000;

    private final ImportMatcher matcher;
    private final ImportWriter writer;
    private final WatchEventRepository watchEvents;
    private final ImportJobs jobs;

    public ImportService(ImportMatcher matcher, ImportWriter writer, WatchEventRepository watchEvents,
                         ImportJobs jobs) {
        this.matcher = matcher;
        this.writer = writer;
        this.watchEvents = watchEvents;
        this.jobs = jobs;
    }

    /**
     * What a file would do, before it does anything.
     *
     * @param pendingRows  rows still waiting for a lookup; 0 when the preview
     *                     is complete
     * @param totalRows    every row in the file, for a progress line
     * @param continuation where to carry on matching, while rows are pending,
     *                     and after that where the rest of the rows is, for a
     *                     client that asked for pages
     */
    public record Preview(ImportSource source,
                          List<MatchedRow> rows,
                          List<String> problems,
                          List<String> warnings,
                          int alreadyImported,
                          int pendingRows,
                          int totalRows,
                          String continuation) {
        public Preview(ImportSource source, List<MatchedRow> rows, List<String> problems,
                       List<String> warnings, int alreadyImported) {
            this(source, rows, problems, warnings, alreadyImported, 0, rows.size(), null);
        }
    }

    /** What a commit actually did. */
    public record Result(int imported, int skipped, int failed, List<String> problems) {
    }

    /**
     * Reads a whole file and matches it in one go, as far as the lookup
     * budget reaches. Rows past it are reported as not looked up.
     */
    public Preview preview(AppUser user, String fileContents, int providerLookups) {
        return start(user, fileContents, providerLookups, null, false);
    }

    /**
     * Reads a file and matches the first batch of it.
     *
     * <p>A TV Time export is a few hundred titles, far more than one request
     * should look up. When rows are left over the file stays here, in memory
     * and for a short while, and {@link #resume} carries on from where this
     * stopped: the phone uploads the file once instead of once per batch.
     *
     * @param timeLimit how long lookups may run in this call, or null
     * @param stepwise  true to leave the rows out until the last batch: a
     *                  client that will ask again has no use for a preview
     *                  that is about to change, and it can be megabytes
     */
    public Preview start(AppUser user, String fileContents, int providerLookups,
                         Duration timeLimit, boolean stepwise) {
        return start(user, ImportParser.parse(fileContents), providerLookups, timeLimit, stepwise);
    }

    /** {@link #start(AppUser, String, int, Duration, boolean)} for a file already read. */
    public Preview start(AppUser user, ImportParser.Parsed parsed, int providerLookups,
                         Duration timeLimit, boolean stepwise) {
        return start(user, parsed, providerLookups, timeLimit, stepwise, false);
    }

    /**
     * {@link #start(AppUser, ImportParser.Parsed, int, Duration, boolean)}
     * for a client that may take the rows in pages.
     *
     * @param paged true from a client that fetches the rows after the first
     *              {@value #PAGE_ROWS} with {@link #rows}. Only with
     *              {@code stepwise}
     */
    public Preview start(AppUser user, ImportParser.Parsed parsed, int providerLookups,
                         Duration timeLimit, boolean stepwise, boolean paged) {
        ImportJobs.Job job = new ImportJobs.Job(user.getId(), parsed, existingRefs(user, parsed.rows()),
                stepwise && paged);
        round(job, providerLookups, timeLimit, stepwise);
        // Only a client that said it will come back gets its file kept.
        if (stepwise && (!job.pending().isEmpty() || inPages(job))) {
            jobs.keep(job);
        }
        return previewOf(job, stepwise);
    }

    /** Matches the next batch of a file {@link #start} kept. */
    public Preview resume(AppUser user, String continuation, int providerLookups, Duration timeLimit) {
        ImportJobs.Job job = jobs.find(user.getId(), continuation)
                .orElseThrow(() -> NotFoundException.of("Import", continuation));
        // An app that retries a request it gave up on can arrive while the
        // first is still running; one batch at a time per file.
        synchronized (job) {
            round(job, providerLookups, timeLimit, true);
            if (job.pending().isEmpty() && !inPages(job)) {
                jobs.forget(job);
            }
            return previewOf(job, true);
        }
    }

    /**
     * A page of the rows of a file whose matching is done, from the row at
     * {@code from} on. A page can be asked for again, the last one for a
     * couple of minutes.
     */
    public List<MatchedRow> rows(AppUser user, String continuation, int from) {
        ImportJobs.Job job = jobs.find(user.getId(), continuation)
                .orElseThrow(() -> NotFoundException.of("Import", continuation));
        synchronized (job) {
            if (!job.pending().isEmpty()) {
                // No client asks before its last batch.
                throw NotFoundException.of("Finished import", continuation);
            }
            int total = job.results().length;
            int start = Math.min(from, total);
            int end = Math.min(start + PAGE_ROWS, total);
            if (start < total && end == total) {
                jobs.fetched(job);
            }
            return List.of(java.util.Arrays.copyOfRange(job.results(), start, end));
        }
    }

    /** Whether the rows of this file go out in more than one answer. */
    private static boolean inPages(ImportJobs.Job job) {
        return job.paged() && job.results().length > PAGE_ROWS;
    }

    /**
     * Goes on with the pending rows. A round that could not look anything up
     * ends the job: asking again would only repeat it.
     *
     * @param stepwise whether another round may follow
     */
    private void round(ImportJobs.Job job, int providerLookups, Duration timeLimit, boolean stepwise) {
        List<Integer> indices = new ArrayList<>(job.pending());
        List<ImportRow> batch = indices.stream().map(i -> job.parsed().rows().get(i)).toList();
        ImportMatcher.Counted counted = matcher.matchBatch(batch, providerLookups, timeLimit, job.learnt(), stepwise);
        Set<Integer> stillPending = new java.util.TreeSet<>();
        // Rows after those answered are as they were, waiting. That a round
        // which settled nothing answers all of them is the matcher's part.
        stillPending.addAll(indices.subList(counted.rows().size(), indices.size()));
        for (int j = 0; j < counted.rows().size(); j++) {
            job.results()[indices.get(j)] = counted.rows().get(j);
            if (counted.refused().contains(j)) {
                stillPending.add(indices.get(j));
            }
        }
        // Progress is rows settled, not lookups spent: a call whose lookups
        // all failed upstream settled nothing, and asking again would repeat it.
        job.setPending(stillPending.size() < indices.size() ? stillPending : Set.of());
    }

    private Preview previewOf(ImportJobs.Job job, boolean stepwise) {
        List<MatchedRow> rows = java.util.Arrays.asList(job.results());
        int pending = job.pending().size();
        if (stepwise && pending > 0) {
            // What could not be read travels once, with the rows, like the warnings.
            return new Preview(job.parsed().source(), List.of(), List.of(), List.of(),
                    job.alreadyImported(), pending, rows.size(), job.continuation());
        }
        if (inPages(job)) {
            return new Preview(job.parsed().source(), rows.subList(0, PAGE_ROWS), job.parsed().problems(),
                    warningsFor(job.parsed(), rows), job.alreadyImported(), 0, rows.size(), job.continuation());
        }
        return new Preview(job.parsed().source(), rows, job.parsed().problems(),
                warningsFor(job.parsed(), rows), job.alreadyImported(),
                stepwise ? pending : 0, rows.size(), stepwise && pending > 0 ? job.continuation() : null);
    }

    /**
     * How many rows of this file are already in, from an earlier run. Asked
     * in slices: a TV Time file is ten thousand episodes, and one query with
     * ten thousand parameters is near what the driver allows.
     */
    private int existingRefs(AppUser user, List<ImportRow> rows) {
        int count = 0;
        for (int from = 0; from < rows.size(); from += 1_000) {
            List<String> refs = rows.subList(from, Math.min(rows.size(), from + 1_000)).stream()
                    .map(ImportRow::sourceRef).toList();
            count += watchEvents.findExistingOriginRefs(user.getId(), WatchOrigin.FILE_IMPORT, refs).size();
        }
        return count;
    }

    /**
     * Writes the rows the user accepted.
     *
     * <p>Each row is its own unit of work: one row that cannot be written must
     * not cost the other three hundred, and the summary says how many did not
     * land rather than reporting a success that was partial.
     */
    public Result commit(AppUser user, List<MatchedRow> rows) {
        int imported = 0;
        int skipped = 0;
        int failed = 0;
        Set<String> unwritten = new LinkedHashSet<>();
        // Why an episode was not found, once per title like the rest.
        Map<String, String> notPlaced = new LinkedHashMap<>();

        for (MatchedRow row : placed(rows)) {
            if (row.status() != MatchStatus.MATCHED || row.titleId() == null) {
                skipped++;
                if (row.note() != null) {
                    notPlaced.putIfAbsent(row.row().titleText(), row.note());
                }
                continue;
            }
            if (row.episodeId() == null && row.row().seasonNumber() != null) {
                // Its episode could not be looked for (see placed), or the
                // file names a season alone, which is no viewing of anything.
                failed++;
                unwritten.add(row.row().titleText());
                continue;
            }
            try {
                if (writer.write(user, row)) {
                    imported++;
                } else {
                    skipped++;
                }
            } catch (RuntimeException e) {
                if (DatabaseTrouble.isRecordedViewing(e)) {
                    // Already in, from an earlier run of the same file.
                    skipped++;
                    continue;
                }
                failed++;
                // Once per title: a series is a row for every episode.
                if (row.row().titleText() != null && !row.row().titleText().isBlank()) {
                    unwritten.add(row.row().titleText());
                }
                log.warn("Import row failed for user {}: {}", user.getId(), e.toString());
            }
        }
        List<String> problems = new ArrayList<>(notPlaced.values());
        unwritten.forEach(title -> problems.add(Words.say("import.row_failed", title)));
        if (failed > 0) {
            problems.add(Words.say("import.rows_failed"));
        }
        return new Result(imported, skipped, failed, problems);
    }

    /** The rows with their episodes, where the user picked the series. Nothing here may cost the other rows. */
    private List<MatchedRow> placed(List<MatchedRow> rows) {
        try {
            return matcher.placeEpisodes(rows, COMMIT_LOOKUPS, COMMIT_LOOKUP_TIME);
        } catch (RuntimeException e) {
            // Rows still without their episode are reported as not written.
            log.warn("Could not look for the episodes of picked series: {}", e.toString());
            return rows;
        }
    }

    /**
     * What the user should know about this source before agreeing to it.
     *
     * <p>Each of these is a place where the export does not mean quite what it
     * appears to. Saying so in the preview is the difference between an import
     * the user consented to and one they were surprised by.
     */
    private List<String> warningsFor(ImportParser.Parsed parsed, List<MatchedRow> rows) {
        List<String> warnings = new ArrayList<>(parsed.notes());
        switch (parsed.source()) {
            case IMDB -> {
                if (rows.stream().anyMatch(r -> !r.row().recordsNoViewing())) {
                    warnings.add(Words.say("import.note.imdb_dates"));
                }
            }
            case NETFLIX -> warnings.add(Words.say("import.note.netflix_names"));
            case LETTERBOXD -> warnings.add(Words.say("import.note.letterboxd_ratings"));
            case TV_TIME -> warnings.add(Words.say("import.note.tv_time_utc"));
            case TODO_MOVIES, WATCH_GURU, UNKNOWN -> {
                // Watch Guru's own documented format holds no surprises, and
                // TodoMovies' caveat is in the parser's notes, where its counts are.
            }
        }
        long undated = rows.stream()
                .filter(r -> r.status() == MatchStatus.MATCHED && r.row().watchedAt() == null
                        && !r.row().recordsNoViewing())
                .count();
        if (undated > 0) {
            warnings.add(Words.say("import.note.undated", undated));
        }
        return warnings;
    }
}

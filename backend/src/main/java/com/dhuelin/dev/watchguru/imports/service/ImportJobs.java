package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Files part-way through being matched, or whose rows are being fetched page
 * by page, held in memory between requests.
 *
 * <p>One per user: starting a second file drops the first. Gone after half an
 * hour without a request, soon after its last page, and on a restart -- the client then gets a 404, and
 * the person chooses the file again. Never written anywhere: it is the user's
 * own file, and only for as long as the preview takes.
 *
 * <p>What is held at one time is bounded by what the files weigh. A file that
 * comes in is always kept; where room is needed, the file nobody has asked
 * about for the longest goes, and its owner chooses it again.
 */
@Component
public class ImportJobs {

    static final Duration IDLE_LIFETIME = Duration.ofMinutes(30);
    /**
     * How long a file stays whose last page went out. The answer may get lost,
     * and the iPhone notices after a minute, twice before its last try.
     */
    static final Duration FETCHED_LIFETIME = Duration.ofMinutes(5);

    /**
     * What a kept row is taken to weigh beside its text, in bytes: the row,
     * what it matched, its note, its places in the lists. An estimate: a row
     * that shares its note with others weighs a little less, one with every
     * column filled and a note of its own up to half as much again.
     */
    static final long ROW_WEIGHT = 400;
    /** The least a file is taken to weigh: a kept file is more than its rows. */
    static final long SMALLEST_WEIGHT = 256 * 1024;
    /** What all the kept files may weigh together: as much as one file of the most an import comes to. */
    static final long MAX_WEIGHT = weight(ImportLimits.MAX_ROWS_KEPT, ImportLimits.MAX_TEXT);

    private final Clock clock;
    /** By user, in the order they were last asked about: the longest ago first. */
    private final LinkedHashMap<Long, Job> byUser = new LinkedHashMap<>();
    private long weight;

    public ImportJobs(Clock clock) {
        this.clock = clock;
    }

    /** What a file of so many rows, carrying so many characters, is taken to weigh in bytes. */
    static long weight(long rows, long text) {
        return Math.max(SMALLEST_WEIGHT, ROW_WEIGHT * rows + 2 * text);
    }

    synchronized void keep(Job job) {
        Instant now = clock.instant();
        dropIdle(now);
        drop(byUser.remove(job.userId()));
        job.asked = now;
        byUser.put(job.userId(), job);
        weight += job.weight();
        // The one that came in stays, whatever it weighs.
        Iterator<Job> longestAgo = byUser.values().iterator();
        while (weight > MAX_WEIGHT && byUser.size() > 1) {
            Job gone = longestAgo.next();
            longestAgo.remove();
            weight -= gone.weight();
        }
    }

    synchronized Optional<Job> find(Long userId, String continuation) {
        Instant now = clock.instant();
        dropIdle(now);
        Job job = byUser.get(userId);
        if (job == null || !job.continuation().equals(continuation)) {
            return Optional.empty();
        }
        // Asked about now: last in line to make room.
        byUser.remove(userId);
        job.asked = now;
        byUser.put(userId, job);
        return Optional.of(job);
    }

    /** Every row of it went out: it has a short while left, and is the first to make room. */
    synchronized void fetched(Job job) {
        if (byUser.get(job.userId()) == job) {
            job.asked = clock.instant().minus(IDLE_LIFETIME).plus(FETCHED_LIFETIME);
            byUser.putFirst(job.userId(), job);
        }
    }

    synchronized void forget(Job job) {
        if (byUser.remove(job.userId(), job)) {
            weight -= job.weight();
        }
    }

    /** Idle files go when their time is up, and not only when somebody next imports. */
    @Scheduled(fixedRateString = "PT5M", initialDelayString = "PT5M")
    public synchronized void dropIdle() {
        dropIdle(clock.instant());
    }

    /** How many files are kept, and what they are taken to weigh. */
    synchronized int size() {
        return byUser.size();
    }

    synchronized long weight() {
        return weight;
    }

    private void dropIdle(Instant now) {
        Iterator<Job> longestAgo = byUser.values().iterator();
        while (longestAgo.hasNext()) {
            Job job = longestAgo.next();
            if (job.asked.plus(IDLE_LIFETIME).isAfter(now)) {
                continue;
            }
            longestAgo.remove();
            weight -= job.weight();
        }
    }

    private void drop(Job job) {
        if (job != null) {
            weight -= job.weight();
        }
    }

    /** One file being matched: what it said, and what has been made of it so far. */
    static final class Job {
        private final Long userId;
        private final String continuation = UUID.randomUUID().toString();
        private final ImportParser.Parsed parsed;
        private final MatchedRow[] results;
        private final int alreadyImported;
        private final boolean paged;
        private final ImportMatcher.Learnt learnt = new ImportMatcher.Learnt();
        private final long weight;
        private Set<Integer> pending;
        /** When somebody last asked about it. Read and written by the store alone, under its lock. */
        private Instant asked;

        Job(Long userId, ImportParser.Parsed parsed, int alreadyImported) {
            this(userId, parsed, alreadyImported, false);
        }

        /** @param paged whether the client fetches the rows page by page when matching is done */
        Job(Long userId, ImportParser.Parsed parsed, int alreadyImported, boolean paged) {
            this.paged = paged;
            this.userId = userId;
            this.parsed = parsed;
            this.alreadyImported = alreadyImported;
            this.results = new MatchedRow[parsed.rows().size()];
            long text = 0;
            for (ImportRow row : parsed.rows()) {
                text += ImportLimits.carried(row);
            }
            this.weight = ImportJobs.weight(results.length, text);
            this.pending = IntStream.range(0, results.length).boxed()
                    .collect(Collectors.toCollection(java.util.TreeSet::new));
        }

        Long userId() {
            return userId;
        }

        long weight() {
            return weight;
        }

        String continuation() {
            return continuation;
        }

        ImportParser.Parsed parsed() {
            return parsed;
        }

        MatchedRow[] results() {
            return results;
        }

        int alreadyImported() {
            return alreadyImported;
        }

        boolean paged() {
            return paged;
        }

        ImportMatcher.Learnt learnt() {
            return learnt;
        }

        Set<Integer> pending() {
            return pending;
        }

        void setPending(Set<Integer> pending) {
            this.pending = pending;
        }
    }
}

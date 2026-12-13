package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Files part-way through being matched, held in memory between batches.
 *
 * <p>One per user: starting a second file drops the first. Gone after half an
 * hour without a request, and on a restart -- the client then gets a 404 and
 * simply uploads the file again. Never written anywhere: it is the user's own
 * file, and only for as long as the preview takes.
 */
@Component
public class ImportJobs {

    private static final Duration IDLE_LIFETIME = Duration.ofMinutes(30);

    private final Cache<Long, Job> byUser = Caffeine.newBuilder()
            .expireAfterAccess(IDLE_LIFETIME)
            // A parsed TV Time export is a few megabytes and the heap is
            // about 750. Twenty files being matched at the same moment is far
            // more than this app sees; past it the oldest is dropped and its
            // owner simply uploads again.
            .maximumSize(20)
            .build();

    void keep(Job job) {
        byUser.put(job.userId(), job);
    }

    Optional<Job> find(Long userId, String continuation) {
        Job job = byUser.getIfPresent(userId);
        return job != null && job.continuation().equals(continuation) ? Optional.of(job) : Optional.empty();
    }

    void forget(Job job) {
        byUser.asMap().remove(job.userId(), job);
    }

    /** One file being matched: what it said, and what has been made of it so far. */
    static final class Job {
        private final Long userId;
        private final String continuation = UUID.randomUUID().toString();
        private final ImportParser.Parsed parsed;
        private final MatchedRow[] results;
        private final int alreadyImported;
        private final Map<String, Long> external = new HashMap<>();
        private Set<Integer> pending;

        Job(Long userId, ImportParser.Parsed parsed, int alreadyImported) {
            this.userId = userId;
            this.parsed = parsed;
            this.alreadyImported = alreadyImported;
            this.results = new MatchedRow[parsed.rows().size()];
            this.pending = IntStream.range(0, results.length).boxed()
                    .collect(Collectors.toCollection(java.util.TreeSet::new));
        }

        Long userId() {
            return userId;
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

        Map<String, Long> external() {
            return external;
        }

        Set<Integer> pending() {
            return pending;
        }

        void setPending(Set<Integer> pending) {
            this.pending = pending;
        }
    }
}

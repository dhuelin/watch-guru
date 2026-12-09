package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.time.Clock;
import java.util.List;
import java.util.Locale;

/**
 * The quizzes the service ships with, one for each of a few dozen well-known
 * films and series (#90, step 4).
 *
 * <p>They live in {@value #FILE} and are brought in line with it at every
 * start: new ones are added, changed ones get their new questions, and ones
 * taken out of the file are taken down. Scores people already have stay.
 *
 * <p>Then, in the background, the titles they are about are fetched into the
 * catalogue if they are not there yet, so the quizzes show a poster and open
 * the title. A title whose name does not match the file is logged: the ids
 * were written by hand.
 */
@Component
public class OfficialQuizzes {

    private static final Logger log = LoggerFactory.getLogger(OfficialQuizzes.class);

    static final String FILE = "social/quizzes/official.json";

    /** One quiz as written in the file; {@code answer} indexes {@code options}. */
    record Entry(String key, TitleType type, long tmdbId, String title, QuizStore.Difficulty difficulty,
                 List<Item> questions) {
    }

    record Item(String q, List<String> options, int answer) {
    }

    private final QuizStore store;
    private final TitleRepository titles;
    private final CatalogService catalog;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public OfficialQuizzes(QuizStore store, TitleRepository titles, CatalogService catalog, Clock clock,
                           PlatformTransactionManager transactions) {
        this.store = store;
        this.titles = titles;
        this.catalog = catalog;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Whether the quizzes' titles are fetched in the background at start-up.
     * Off in the tests: the thread calls the metadata provider while a test is
     * stubbing its mock, and Mockito's stubbing is not thread-safe, so a stub
     * could attach to the background call instead (a flaky
     * AvailabilityFreshnessTest on 2026-12-09).
     */
    @org.springframework.beans.factory.annotation.Value("${watch-guru.social.official-quiz-titles-at-startup:true}")
    private boolean importTitlesAtStartup = true;

    /** The file's quizzes. */
    static List<Entry> load() {
        try (InputStream in = new ClassPathResource(FILE).getInputStream()) {
            return List.of(JsonMapper.builder().build().readValue(in, Entry[].class));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + FILE, e);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void atStartup() {
        List<Entry> entries = load();
        try {
            sync(entries);
        } catch (RuntimeException e) {
            // Not a reason to stay down: the quizzes from the last start are
            // still there, and the next start tries again.
            log.error("Official quizzes: could not bring them in line with {}", FILE, e);
            return;
        }
        if (importTitlesAtStartup) {
            Thread.ofVirtual().name("official-quiz-titles").start(() -> importTitles(entries));
        }
    }

    /**
     * Brings the database in line with the file, all or nothing, one
     * instance at a time: two starting together would otherwise both insert.
     */
    void sync(List<Entry> entries) {
        transaction.executeWithoutResult(status -> syncLocked(entries));
    }

    private void syncLocked(List<Entry> entries) {
        store.lockOfficial();
        for (Entry e : entries) {
            store.upsertOfficial(e.key(), e.type(), e.tmdbId(), e.title(), "en",
                    e.difficulty() == null ? QuizStore.Difficulty.MEDIUM : e.difficulty(), questions(e),
                    clock.instant());
        }
        int removed = store.removeOfficialExcept(entries.stream().map(Entry::key).toList(), clock.instant());
        log.info("Official quizzes: {} in step with {}, {} taken down", entries.size(), FILE, removed);
    }

    static List<QuizStore.Question> questions(Entry entry) {
        return entry.questions().stream()
                .map(i -> new QuizStore.Question(i.q(), List.copyOf(i.options()), i.answer()))
                .toList();
    }

    private void importTitles(List<Entry> entries) {
        int imported = 0;
        for (Entry e : entries) {
            if (titles.findByTmdbIdAndTitleType(e.tmdbId(), e.type()).isPresent()) {
                continue;
            }
            try {
                Title title = catalog.importTitle(e.type(), e.tmdbId());
                imported++;
                if (!simple(title.getPrimaryTitle()).equals(simple(e.title()))) {
                    log.warn("Official quiz {} is about \"{}\", but {} {} is \"{}\"; check its id in {}",
                            e.key(), e.title(), e.type(), e.tmdbId(), title.getPrimaryTitle(), FILE);
                }
            } catch (RuntimeException ex) {
                // Usually no TMDB token (tests, local runs). The quizzes work
                // without the title; they just show no poster until somebody
                // opens it.
                log.info("Official quizzes: could not fetch titles ({}); trying again at the next start",
                        ex.getMessage());
                return;
            }
        }
        if (imported > 0) {
            log.info("Official quizzes: fetched {} titles into the catalogue", imported);
        }
    }

    private static String simple(String name) {
        return Normalizer.normalize(name == null ? "" : name, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}

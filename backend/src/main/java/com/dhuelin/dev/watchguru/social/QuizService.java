package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Quizzes about a film or a series (#90, step 4).
 *
 * <p>Two kinds, one table. The service ships quizzes about well-known titles
 * ({@link OfficialQuizzes}); anybody signed in can take those. Users in
 * Friends write their own, which follow the rules of everything else people
 * put in front of each other there: only people who may reach others see
 * them, a hidden author's go, a block hides them both ways, and each can be
 * reported.
 *
 * <p>Multiple choice only, checked by the same filter as names and notes.
 * The right answers never leave the server before an attempt.
 */
@Service
public class QuizService {

    private static final Logger log = LoggerFactory.getLogger(QuizService.class);

    static final int QUESTIONS_MIN = 3;
    static final int QUESTIONS_MAX = 15;
    static final int OPTIONS_MIN = 2;
    static final int OPTIONS_MAX = 4;
    static final int QUESTION_MAX = 200;
    static final int OPTION_MAX = 80;
    static final int PAGE_SIZE = 30;

    /** New quizzes a day: more than anybody writes by hand. */
    static final int QUIZZES_PER_DAY = 10;

    private final SocialService social;
    private final SocialStore people;
    private final QuizStore store;
    private final TitleRepository titles;
    private final Clock clock;

    public QuizService(SocialService social, SocialStore people, QuizStore store, TitleRepository titles,
                       Clock clock) {
        this.social = social;
        this.people = people;
        this.store = store;
        this.titles = titles;
        this.clock = clock;
    }

    /**
     * A quiz as a list shows it.
     *
     * @param title the title in the local catalogue, when it is there
     * @param mine  the caller wrote it
     */
    public record Card(QuizStore.Summary summary, Title title, boolean mine) {
    }

    /** A quiz to take: its card and its questions. The apps are never sent the answers. */
    public record Quiz(Card card, List<QuizStore.Question> questions) {
    }

    /**
     * How an attempt went.
     *
     * @param correct    the right option for each question, in order
     * @param firstScore the score that counts: this one on a first go, the
     *                   first one's after that
     */
    public record Result(int score, int total, List<Integer> correct, boolean first, int firstScore) {
    }

    /** Quizzes the caller may take, about one title when {@code titleId} is given. */
    @Transactional(readOnly = true)
    public List<Card> list(AppUser user, Long titleId, int page) {
        social.enabled();
        int offset = Math.max(0, Math.min(page, 1_000)) * PAGE_SIZE;
        List<QuizStore.Summary> found;
        if (titleId == null) {
            found = store.visible(user.getId(), reachesOthers(user), null, null, PAGE_SIZE, offset);
        } else {
            Title title = titles.findById(titleId).orElseThrow(QuizService::titleNotFound);
            found = store.visible(user.getId(), reachesOthers(user), title.getTitleType(), title.getTmdbId(),
                    PAGE_SIZE, offset);
        }
        Map<Long, Title> byId = new HashMap<>();
        titles.findAllById(found.stream().map(QuizStore.Summary::titleId).filter(Objects::nonNull).toList())
                .forEach(t -> byId.put(t.getId(), t));
        return found.stream().map(s -> card(user, s, s.titleId() == null ? null : byId.get(s.titleId()))).toList();
    }

    @Transactional(readOnly = true)
    public Quiz get(AppUser user, long id) {
        QuizStore.Summary summary = visible(user, id);
        Title title = summary.titleId() == null ? null : titles.findById(summary.titleId()).orElse(null);
        return new Quiz(card(user, summary, title), store.questions(id));
    }

    /** Scores an attempt. The first one is kept; any later one is scored and shown, not kept. */
    @Transactional
    public Result answer(AppUser user, long id, List<Integer> answers) {
        QuizStore.Summary summary = visible(user, id);
        List<QuizStore.Question> questions = store.questions(id);
        if (answers == null || answers.size() != questions.size()) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.QUIZ_INVALID,
                    "Answer each of the " + questions.size() + " questions.");
        }
        int score = 0;
        List<Integer> correct = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            int right = questions.get(i).correct();
            correct.add(right);
            if (answers.get(i) != null && answers.get(i) == right) {
                score++;
            }
        }
        boolean first = store.attempt(user.getId(), id, score, questions.size(), clock.instant());
        // Read back rather than taken from the summary: a first go sent at
        // the same moment may have been the one kept.
        int counted = first ? score : store.firstScore(user.getId(), id).orElse(score);
        return new Result(score, questions.size(), correct, first, counted);
    }

    /** Writes a quiz about a title. Only someone who may reach other people can. */
    @Transactional
    public Quiz create(AppUser user, long titleId, List<QuizStore.Question> raw) {
        SocialStore.Profile profile = social.active(user);
        if (profile.visibility() == Visibility.ONLY_ME) {
            // Nobody else could see it, or who wrote it.
            throw new SocialException(HttpStatus.CONFLICT, SocialException.PROFILE_PRIVATE,
                    "Quizzes need a profile other people can see.");
        }
        long author = profile.userId();
        Title title = titles.findById(titleId).filter(t -> !t.isAdult()).orElseThrow(QuizService::titleNotFound);
        List<QuizStore.Question> questions = clean(raw);
        Instant now = clock.instant();
        people.lockSender(author);
        if (store.createdSince(author, now.minus(Duration.ofDays(1))) >= QUIZZES_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_QUIZZES,
                    "Too many quizzes today. Please try again tomorrow.");
        }
        String language = Optional.ofNullable(user.getLanguage()).map(l -> l.split("-")[0]).orElse("en");
        long id = store.create(author, title.getTitleType(), title.getTmdbId(), title.getPrimaryTitle(),
                language.toLowerCase(Locale.ROOT), questions, now);
        return get(user, id);
    }

    /** Deletes one of the caller's own quizzes; idempotent. */
    @Transactional
    public void delete(AppUser user, long id) {
        store.delete(social.participant(user).userId(), id);
    }

    /** Reports a quiz someone wrote to the moderators, keeping what it said. */
    @Transactional
    public void report(AppUser user, long id, ReportReason reason, String note) {
        long viewer = social.active(user).userId();
        QuizStore.Summary summary = visible(user, id);
        if (summary.official() || summary.authorId() == viewer) {
            throw quizNotFound();
        }
        Instant now = clock.instant();
        if (people.reportsSince(viewer, now.minus(Duration.ofDays(1))) >= SocialService.REPORTS_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_REPORTS,
                    "Too many reports today. Please try again tomorrow.");
        }
        SocialStore.Profile author = people.profile(summary.authorId()).orElseThrow(QuizService::quizNotFound);
        StringBuilder content = new StringBuilder("quiz " + id + " on " + summary.titleName() + ":");
        for (QuizStore.Question q : store.questions(id)) {
            content.append("\n").append(q.text()).append(" [").append(String.join(" | ", q.options())).append("]");
        }
        String text = content.toString();
        if (text.codePointCount(0, text.length()) > 4000) {
            text = text.substring(0, text.offsetByCodePoints(0, 4000));
        }
        String cleanNote = note == null || note.isBlank() ? null : note.strip();
        // A second report on the same quiz by the same person, while the first
        // is open, does nothing (ux_user_report_open_quiz).
        if (people.report(viewer, author, reason, cleanNote, "QUIZ", text, now)) {
            log.warn("social report filed: quiz {} by @{} reported for {}", id, author.handle(), reason);
        }
    }

    // ---- rules ------------------------------------------------------------

    private static Card card(AppUser user, QuizStore.Summary summary, Title title) {
        return new Card(summary, title, user.getId().equals(summary.authorId()));
    }

    /** Whether the caller may see what other people wrote: in Friends, up to date, not hidden. */
    private boolean reachesOthers(AppUser user) {
        try {
            social.active(user);
            return true;
        } catch (SocialException e) {
            return false;
        }
    }

    private QuizStore.Summary visible(AppUser user, long id) {
        social.enabled();
        return store.visible(user.getId(), reachesOthers(user), id).orElseThrow(QuizService::quizNotFound);
    }

    /** The questions as they will be shown, or a refusal saying what is wrong. */
    private List<QuizStore.Question> clean(List<QuizStore.Question> raw) {
        if (raw == null || raw.size() < QUESTIONS_MIN || raw.size() > QUESTIONS_MAX) {
            throw invalid("A quiz has " + QUESTIONS_MIN + " to " + QUESTIONS_MAX + " questions.");
        }
        List<QuizStore.Question> out = new ArrayList<>();
        for (QuizStore.Question q : raw) {
            String text = SocialService.oneLine(q.text());
            if (text.isEmpty() || length(text) > QUESTION_MAX) {
                throw invalid("A question is 1 to " + QUESTION_MAX + " characters.");
            }
            List<String> options = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String option : q.options() == null ? List.<String>of() : q.options()) {
                String value = SocialService.oneLine(option);
                if (value.isEmpty() || length(value) > OPTION_MAX) {
                    throw invalid("An answer is 1 to " + OPTION_MAX + " characters.");
                }
                if (!seen.add(value.toLowerCase(Locale.ROOT))) {
                    throw invalid("The answers to a question must differ.");
                }
                options.add(value);
            }
            if (options.size() < OPTIONS_MIN || options.size() > OPTIONS_MAX) {
                throw invalid("A question has " + OPTIONS_MIN + " to " + OPTIONS_MAX + " answers.");
            }
            if (q.correct() < 0 || q.correct() >= options.size()) {
                throw invalid("Mark which answer is right.");
            }
            if (!social.acceptable(text) || !options.stream().allMatch(social::acceptable)) {
                throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.NOT_ALLOWED,
                        "That quiz is not allowed.");
            }
            out.add(new QuizStore.Question(text, List.copyOf(options), q.correct()));
        }
        return out;
    }

    private static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    private static SocialException invalid(String message) {
        return new SocialException(HttpStatus.BAD_REQUEST, SocialException.QUIZ_INVALID, message);
    }

    private static SocialException titleNotFound() {
        return new SocialException(HttpStatus.NOT_FOUND, SocialException.TITLE_NOT_FOUND, "No such title.");
    }

    private static SocialException quizNotFound() {
        return new SocialException(HttpStatus.NOT_FOUND, SocialException.QUIZ_NOT_FOUND, "No such quiz.");
    }
}

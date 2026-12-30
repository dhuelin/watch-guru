package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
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

    /** Different players' open flags that hide a question until it is fixed (#151). */
    static final int QUESTION_HIDE_FLAGS = 3;
    /** Different players' open flags that hide a whole quiz until it is reviewed (#151). */
    static final int QUIZ_HIDE_FLAGS = 5;
    /** Flags a player may file a day. */
    static final int FLAGS_PER_DAY = 30;
    static final int FLAG_NOTE_MAX = 200;
    static final int SEASON_MAX = 100;

    /** Reasons that fit a flag on one question. */
    static final Set<QuizStore.FlagReason> QUESTION_REASONS = java.util.EnumSet.of(
            QuizStore.FlagReason.WRONG_ANSWER, QuizStore.FlagReason.UNCLEAR, QuizStore.FlagReason.SPOILER,
            QuizStore.FlagReason.OFFENSIVE, QuizStore.FlagReason.OTHER);
    /** Reasons that fit a flag on a whole quiz. */
    static final Set<QuizStore.FlagReason> QUIZ_REASONS = java.util.EnumSet.of(
            QuizStore.FlagReason.OFFENSIVE, QuizStore.FlagReason.SPAM, QuizStore.FlagReason.SPOILER,
            QuizStore.FlagReason.WRONG_TITLE, QuizStore.FlagReason.DUPLICATE, QuizStore.FlagReason.OTHER);
    /** Reasons a moderator must see, not only the author: also filed as a report. */
    static final Set<QuizStore.FlagReason> REPORTED = java.util.EnumSet.of(
            QuizStore.FlagReason.OFFENSIVE, QuizStore.FlagReason.SPAM);

    private final SocialService social;
    private final SocialStore people;
    private final QuizStore store;
    private final TitleRepository titles;
    private final ContentLanguage language;
    private final Clock clock;

    public QuizService(SocialService social, SocialStore people, QuizStore store, TitleRepository titles,
                       ContentLanguage language, Clock clock) {
        this.social = social;
        this.people = people;
        this.store = store;
        this.titles = titles;
        this.language = language;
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

    /**
     * A quiz to take: its card and its questions. Players are never sent the
     * answers, nor the questions players' flags have hidden; its author gets
     * both, and what was flagged, to fix it.
     *
     * @param quizFlags          for the author: open flags on the quiz as a whole, by reason
     * @param questionFlagReason for the author: the reason most given on each flagged question, by its id
     */
    public record Quiz(Card card, List<QuizStore.Stored> questions, Map<QuizStore.FlagReason, Integer> quizFlags,
                       Map<Long, QuizStore.FlagReason> questionFlagReason) {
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

    /** Quizzes the caller may take, those in their language first; about one title when {@code titleId} is given. */
    @Transactional(readOnly = true)
    public List<Card> list(AppUser user, Long titleId, QuizStore.Difficulty difficulty, QuizStore.Sort sort,
                           int page) {
        social.enabled();
        int offset = Math.max(0, Math.min(page, 1_000)) * PAGE_SIZE;
        List<QuizStore.Summary> found;
        if (titleId == null) {
            found = store.visible(user.getId(), reachesOthers(user), null, null, difficulty, sort,
                    languageShown(), PAGE_SIZE, offset);
        } else {
            Title title = titles.findById(titleId).orElseThrow(QuizService::titleNotFound);
            found = store.visible(user.getId(), reachesOthers(user), title.getTitleType(), title.getTmdbId(),
                    difficulty, sort == null ? QuizStore.Sort.TOP : sort, languageShown(), PAGE_SIZE, offset);
        }
        Map<Long, Title> byId = new HashMap<>();
        titles.findAllById(found.stream().map(QuizStore.Summary::titleId).filter(Objects::nonNull).toList())
                .forEach(t -> byId.put(t.getId(), t));
        return found.stream().map(s -> card(user, s, s.titleId() == null ? null : byId.get(s.titleId()))).toList();
    }

    /** The language of the app that asks: what its user reads, and most likely writes, quizzes in. */
    private String languageShown() {
        return language.ofCurrentRequest().orElse(language.canonical());
    }

    @Transactional(readOnly = true)
    public Quiz get(AppUser user, long id) {
        QuizStore.Summary summary = visible(user, id);
        Title title = summary.titleId() == null ? null : titles.findById(summary.titleId()).orElse(null);
        Card card = card(user, summary, title);
        if (card.mine()) {
            return new Quiz(card, store.stored(id), store.openQuizFlags(id), store.topQuestionReasons(id));
        }
        return new Quiz(card, shown(id), Map.of(), Map.of());
    }

    /** The questions players are shown, in order. */
    private List<QuizStore.Stored> shown(long quizId) {
        return store.stored(quizId).stream().filter(q -> !q.hidden()).toList();
    }

    /** Scores an attempt. The first one is kept; any later one is scored and shown, not kept. */
    @Transactional
    public Result answer(AppUser user, long id, List<Integer> answers) {
        visible(user, id);
        // What the caller was shown: the author answers their own as players see it.
        List<QuizStore.Stored> questions = shown(id);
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
    public Quiz create(AppUser user, long titleId, QuizStore.Difficulty difficulty, Integer upToSeason,
                       List<QuizStore.Question> raw) {
        long author = author(user);
        Title title = titles.findById(titleId).filter(t -> !t.isAdult()).orElseThrow(QuizService::titleNotFound);
        Integer season = season(title.getTitleType(), upToSeason);
        List<QuizStore.Question> questions = clean(raw);
        Instant now = clock.instant();
        people.lockSender(author);
        if (store.createdSince(author, now.minus(Duration.ofDays(1))) >= QUIZZES_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_QUIZZES,
                    "Too many quizzes today. Please try again tomorrow.");
        }
        long id = store.create(author, title.getTitleType(), title.getTmdbId(), title.getPrimaryTitle(),
                languageShown(), difficulty == null ? QuizStore.Difficulty.MEDIUM : difficulty,
                season, questions, now);
        return get(user, id);
    }

    /**
     * Changes one of the caller's own quizzes. A question changed is a new
     * one: its flags are settled and it shows again. The flags on the quiz as
     * a whole that an edit can fix are settled too; offensive and spam stay
     * for a moderator. First scores stay as they were.
     */
    @Transactional
    public Quiz update(AppUser user, long id, QuizStore.Difficulty difficulty, Integer upToSeason,
                       List<QuizStore.Question> raw) {
        long author = author(user);
        QuizStore.Summary summary = store.visible(user.getId(), true, id)
                .filter(s -> Objects.equals(s.authorId(), author))
                .orElseThrow(QuizService::quizNotFound);
        Integer season = season(summary.titleType(), upToSeason);
        List<QuizStore.Question> questions = clean(raw);
        Instant now = clock.instant();
        QuizStore.Edit edit = store.update(author, id, difficulty == null ? summary.difficulty() : difficulty,
                season, questions, now);
        if (edit == QuizStore.Edit.NOT_FOUND) {
            throw quizNotFound();
        }
        if (edit == QuizStore.Edit.CHANGED) {
            store.resolveFixableQuizFlags(id, now);
            store.settleQuiz(id, QUIZ_HIDE_FLAGS, now);
        }
        return get(user, id);
    }

    /**
     * Rates a quiz the caller took: stars, how hard it felt, or both. Each
     * may be changed any time; a null leaves it as it was.
     */
    @Transactional
    public Card rate(AppUser user, long id, Integer stars, QuizStore.Difficulty difficulty) {
        QuizStore.Summary summary = visible(user, id);
        if (user.getId().equals(summary.authorId())) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.QUIZ_OWN,
                    "You can't rate your own quiz.");
        }
        if (summary.yourScore() == null) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.QUIZ_NOT_TAKEN,
                    "Take the quiz before rating it.");
        }
        if (stars == null && difficulty == null) {
            throw invalid("Give stars, a difficulty, or both.");
        }
        if (stars != null && (stars < 1 || stars > 5)) {
            throw invalid("Stars are 1 to 5.");
        }
        store.rate(user.getId(), id, stars, difficulty, clock.instant());
        QuizStore.Summary after = visible(user, id);
        Title title = after.titleId() == null ? null : titles.findById(after.titleId()).orElse(null);
        return card(user, after, title);
    }

    /**
     * Flags a quiz, or one question of it when {@code questionId} is given.
     * Enough players' flags hide it (QUESTION_HIDE_FLAGS, QUIZ_HIDE_FLAGS);
     * offensive and spam are also reported to the moderators. Only a player
     * who took the quiz may flag, except a whole quiz as offensive or spam,
     * which shows before anybody answers.
     */
    @Transactional
    public void flag(AppUser user, long id, Long questionId, QuizStore.FlagReason reason, String note) {
        // Locks first, so an edit committed meanwhile can't change the question under the flag,
        // and flags on one quiz are counted one after another.
        people.lockSender(user.getId());
        store.lockQuiz(id);
        QuizStore.Summary summary = visible(user, id);
        if (reason == null) {
            throw invalid("Say what is wrong.");
        }
        if (user.getId().equals(summary.authorId())) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.QUIZ_OWN,
                    "You can't flag your own quiz.");
        }
        boolean question = questionId != null;
        if (!(question ? QUESTION_REASONS : QUIZ_REASONS).contains(reason)) {
            throw invalid("That reason doesn't fit a " + (question ? "question." : "quiz."));
        }
        if (summary.yourScore() == null && (question || !REPORTED.contains(reason))) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.QUIZ_NOT_TAKEN,
                    "Take the quiz before flagging it.");
        }
        QuizStore.Stored flagged = null;
        if (question) {
            flagged = store.question(id, questionId).filter(q -> !q.hidden()).orElseThrow(QuizService::quizNotFound);
        }
        String cleanNote = note == null ? null : SocialService.oneLine(note);
        if (cleanNote != null && cleanNote.isEmpty()) {
            cleanNote = null;
        }
        if (cleanNote != null && (length(cleanNote) > FLAG_NOTE_MAX || !social.acceptable(cleanNote))) {
            throw invalid("The note is 1 to " + FLAG_NOTE_MAX + " characters, without links.");
        }
        Instant now = clock.instant();
        if (store.flagsSince(user.getId(), now.minus(Duration.ofDays(1))) >= FLAGS_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_REPORTS,
                    "Too many flags today. Please try again tomorrow.");
        }
        if (!store.flag(user.getId(), id, questionId, reason, cleanNote, now)) {
            return; // already flagged and still open: nothing new
        }
        if (question) {
            store.settleQuestion(questionId, QUESTION_HIDE_FLAGS, now);
        } else {
            store.settleQuiz(id, QUIZ_HIDE_FLAGS, now);
        }
        log.info("quiz flag: quiz {} question {} flagged {}", id, questionId, reason);
        if (REPORTED.contains(reason) && !summary.official()) {
            reportToModerators(user, summary, flagged, reason, cleanNote, now);
        }
    }

    /** Files a moderator report alongside an offensive or spam flag, when the flagger is in Friends. */
    private void reportToModerators(AppUser user, QuizStore.Summary summary, QuizStore.Stored question,
                                    QuizStore.FlagReason reason, String note, Instant now) {
        long viewer;
        try {
            viewer = social.active(user).userId();
        } catch (SocialException e) {
            return; // the flag still counts towards hiding it
        }
        SocialStore.Profile author = people.profile(summary.authorId()).orElse(null);
        if (author == null
                || people.reportsSince(viewer, now.minus(Duration.ofDays(1))) >= SocialService.REPORTS_PER_DAY) {
            return; // the flag still counts; the report queue keeps its own daily cap
        }
        String text = "quiz " + summary.id() + " on " + summary.titleName() + ":"
                + (question == null ? quizText(summary.id())
                : "\n" + question.text() + " [" + String.join(" | ", question.options()) + "]");
        if (people.report(viewer, author, reason == QuizStore.FlagReason.SPAM ? ReportReason.SPAM
                : ReportReason.INAPPROPRIATE, note, "QUIZ", cap(text), now)) {
            log.warn("social report filed: quiz {} by @{} flagged {}", summary.id(), author.handle(), reason);
        }
    }

    private String quizText(long id) {
        StringBuilder content = new StringBuilder();
        for (QuizStore.Question q : store.questions(id)) {
            content.append("\n").append(q.text()).append(" [").append(String.join(" | ", q.options())).append("]");
        }
        return content.toString();
    }

    private static String cap(String text) {
        return text.codePointCount(0, text.length()) > 4000 ? text.substring(0, text.offsetByCodePoints(0, 4000))
                : text;
    }

    /** The caller as an author: in Friends, with a profile others may see. */
    private long author(AppUser user) {
        SocialStore.Profile profile = social.active(user);
        if (profile.visibility() == Visibility.ONLY_ME) {
            // Nobody else could see it, or who wrote it.
            throw new SocialException(HttpStatus.CONFLICT, SocialException.PROFILE_PRIVATE,
                    "Quizzes need a profile other people can see.");
        }
        return profile.userId();
    }

    /** How far into a series a quiz goes: for series only, null for all of it. */
    private static Integer season(com.dhuelin.dev.watchguru.catalog.domain.TitleType type, Integer upToSeason) {
        if (upToSeason == null) {
            return null;
        }
        if (type != com.dhuelin.dev.watchguru.catalog.domain.TitleType.TV_SERIES) {
            throw invalid("Only a series quiz covers seasons.");
        }
        if (upToSeason < 1 || upToSeason > SEASON_MAX) {
            throw invalid("Seasons are 1 to " + SEASON_MAX + ".");
        }
        return upToSeason;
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
        String text = cap("quiz " + id + " on " + summary.titleName() + ":" + quizText(id));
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

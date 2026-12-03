package com.dhuelin.dev.watchguru.social;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The shipped quizzes keep to the rules a quiz somebody writes must keep. */
class OfficialQuizzesTest {

    private final List<OfficialQuizzes.Entry> entries = OfficialQuizzes.load();

    @Test
    @DisplayName("one quiz per title, each under its own key")
    void onePerTitle() {
        assertThat(entries).hasSizeGreaterThanOrEqualTo(40);
        assertThat(entries.stream().map(OfficialQuizzes.Entry::key).distinct()).hasSize(entries.size());
        assertThat(entries.stream().map(e -> e.type() + ":" + e.tmdbId()).distinct()).hasSize(entries.size());
        for (OfficialQuizzes.Entry e : entries) {
            assertThat(e.key()).matches("[a-z0-9-]{1,64}");
            assertThat(e.title()).isNotBlank().hasSizeLessThanOrEqualTo(300);
        }
    }

    @Test
    @DisplayName("every question fits the limits, has distinct answers and one of them marked right")
    void questionsKeepTheRules() {
        for (OfficialQuizzes.Entry e : entries) {
            List<QuizStore.Question> questions = OfficialQuizzes.questions(e);
            assertThat(questions).as(e.key())
                    .hasSizeBetween(QuizService.QUESTIONS_MIN, QuizService.QUESTIONS_MAX);
            for (QuizStore.Question q : questions) {
                assertThat(q.text()).as(e.key()).isEqualTo(SocialService.oneLine(q.text()))
                        .isNotEmpty().hasSizeLessThanOrEqualTo(QuizService.QUESTION_MAX);
                assertThat(q.options()).as(q.text())
                        .hasSizeBetween(QuizService.OPTIONS_MIN, QuizService.OPTIONS_MAX);
                Set<String> seen = new HashSet<>();
                for (String option : q.options()) {
                    assertThat(option).as(q.text()).isEqualTo(SocialService.oneLine(option))
                            .isNotEmpty().hasSizeLessThanOrEqualTo(QuizService.OPTION_MAX);
                    assertThat(seen.add(option.toLowerCase(Locale.ROOT))).as(q.text() + " / " + option).isTrue();
                }
                assertThat(q.correct()).as(q.text()).isBetween(0, q.options().size() - 1);
            }
        }
    }
}

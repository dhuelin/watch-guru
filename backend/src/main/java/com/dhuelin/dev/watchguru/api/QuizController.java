package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.social.QuizService;
import com.dhuelin.dev.watchguru.social.QuizStore;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;

/**
 * Quizzes about a film or a series (#90, step 4). Who may see, take, write
 * and report which quiz is {@link QuizService}'s.
 */
@RestController
@RequestMapping("/api/v1/social/quizzes")
public class QuizController {

    private final CurrentUserService currentUser;
    private final QuizService quizzes;
    private final ApiMapper mapper;

    public QuizController(CurrentUserService currentUser, QuizService quizzes, ApiMapper mapper) {
        this.currentUser = currentUser;
        this.quizzes = quizzes;
        this.mapper = mapper;
    }

    /**
     * Quizzes the caller may take, 30 a page: the service's own first, then
     * the most taken. About one title when {@code titleId} is given.
     */
    @GetMapping
    @Operation(operationId = "listQuizzes")
    public List<Responses.QuizSummaryResponse> list(@RequestParam(name = "titleId", required = false) Long titleId,
                                                    @RequestParam(name = "page", defaultValue = "0") int page) {
        List<QuizService.Card> cards = quizzes.list(currentUser.require(), titleId, page);
        mapper.prefetchTitles(cards.stream().map(QuizService.Card::title).filter(Objects::nonNull)
                .toList());
        return cards.stream().map(mapper::toQuizSummary).toList();
    }

    /** One quiz with its questions, without the answers. */
    @GetMapping("/{id}")
    @Operation(operationId = "getQuiz")
    public Responses.QuizResponse get(@PathVariable long id) {
        return mapper.toQuiz(quizzes.get(currentUser.require(), id));
    }

    /**
     * Scores an attempt and tells the right answers. Only the first attempt
     * is kept; trying again is scored and shown, and changes nothing.
     */
    @PostMapping("/{id}/attempts")
    @Operation(operationId = "answerQuiz")
    public Responses.QuizResultResponse answer(@PathVariable long id,
                                               @Valid @RequestBody Requests.AnswerQuiz request) {
        QuizService.Result result = quizzes.answer(currentUser.require(), id, request.answers());
        return new Responses.QuizResultResponse(result.score(), result.total(), result.correct(), result.first(),
                result.firstScore());
    }

    /** Writes a quiz about a title. Needs a Friends profile, like everything people show each other. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createQuiz")
    public Responses.QuizResponse create(@Valid @RequestBody Requests.CreateQuiz request) {
        List<QuizStore.Question> questions = request.questions().stream()
                .map(q -> new QuizStore.Question(q.text(), q.options(), q.correct()))
                .toList();
        return mapper.toQuiz(quizzes.create(currentUser.require(), request.titleId(), questions));
    }

    /** Deletes one of the caller's own quizzes, with everybody's scores on it; idempotent. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteQuiz")
    public void delete(@PathVariable long id) {
        quizzes.delete(currentUser.require(), id);
    }

    /** Reports a quiz somebody wrote to the moderators (docs/MODERATION.md). */
    @PostMapping("/{id}/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "reportQuiz")
    public void report(@PathVariable long id, @Valid @RequestBody Requests.ReportUser request) {
        quizzes.report(currentUser.require(), id, request.reason(), request.note());
    }
}

package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.FlagQuiz
import dev.huelin.watchguru.api.models.QuizQuestionResponse
import dev.huelin.watchguru.api.models.QuizResponse
import dev.huelin.watchguru.api.models.QuizResultResponse
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.QuizLevel
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Taking one quiz: a question at a time, then the score with the right
 * answers, which the server only tells after an attempt.
 */
@HiltViewModel
class QuizViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
) : ViewModel() {

    private val quizId: Long = checkNotNull(savedStateHandle[Routes.ARG_QUIZ_ID])

    private val _quiz = MutableStateFlow<UiState<QuizResponse>>(UiState.Loading)
    val quiz: StateFlow<UiState<QuizResponse>> = _quiz.asStateFlow()

    /** The option chosen for each question so far. */
    private val _answers = MutableStateFlow<List<Int?>>(emptyList())
    val answers: StateFlow<List<Int?>> = _answers.asStateFlow()

    /** The question shown. */
    private val _current = MutableStateFlow(0)
    val current: StateFlow<Int> = _current.asStateFlow()

    private val _result = MutableStateFlow<QuizResultResponse?>(null)
    val result: StateFlow<QuizResultResponse?> = _result.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** A failed send, report or delete, told once. */
    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /** A flag was sent; the screen thanks once. */
    private val _flagged = MutableStateFlow(false)
    val flagged: StateFlow<Boolean> = _flagged.asStateFlow()

    /** The player chose to go on although the quiz goes further than they watched. */
    private val _spoilersAccepted = MutableStateFlow(false)
    val spoilersAccepted: StateFlow<Boolean> = _spoilersAccepted.asStateFlow()

    /** The author went to edit it: load it again on coming back. */
    private var editing = false

    /** Deleted, or its author blocked: the screen goes back. */
    private val _gone = MutableStateFlow(false)
    val gone: StateFlow<Boolean> = _gone.asStateFlow()

    init {
        load()
    }

    fun load() {
        _quiz.value = UiState.Loading
        viewModelScope.launch {
            _quiz.value = when (val loaded = social.quiz(quizId)) {
                is ApiResult.Success -> {
                    _answers.value = List(playable(loaded.value).size) { null }
                    _current.value = 0
                    _result.value = null
                    UiState.Content(loaded.value)
                }
                is ApiResult.Failure -> UiState.Error(loaded)
            }
        }
    }

    /** Chooses an answer; a change of mind is allowed until the quiz is sent. */
    fun choose(option: Int) {
        if (_result.value != null) return
        val at = _current.value
        _answers.value = _answers.value.toMutableList().also { if (at in it.indices) it[at] = option }
    }

    fun next() {
        val count = _answers.value.size
        if (_current.value < count - 1) _current.value++
    }

    fun previous() {
        if (_current.value > 0) _current.value--
    }

    fun submit() {
        val chosen = _answers.value
        if (_busy.value || chosen.isEmpty() || chosen.any { it == null }) return
        _busy.value = true
        viewModelScope.launch {
            when (val sent = social.answerQuiz(quizId, chosen.map { it!! })) {
                is ApiResult.Success -> _result.value = sent.value
                is ApiResult.Failure -> _failure.value = sent
            }
            _busy.value = false
        }
    }

    /** Back to the first question with nothing chosen. Only the first go counts; the screen says so. */
    fun retake() {
        _result.value = null
        _answers.value = List(_answers.value.size) { null }
        _current.value = 0
    }

    fun acceptSpoilers() {
        _spoilersAccepted.value = true
    }

    /** Called as the author leaves for the editor. */
    fun startEditing() {
        editing = true
    }

    /** Back on screen: after an edit, the quiz as it is now. */
    fun resumed() {
        if (editing) {
            editing = false
            load()
        }
    }

    /** Saves the player's stars or felt difficulty, and shows the card as the server now has it. */
    fun rate(stars: Int? = null, level: QuizLevel? = null) {
        val shown = (_quiz.value as? UiState.Content)?.value ?: return
        // Shown at once; put back if the server refuses.
        _quiz.value = UiState.Content(
            shown.copy(
                quiz = shown.quiz.copy(
                    yourStars = stars ?: shown.quiz.yourStars,
                    yourDifficulty = level?.let { l ->
                        QuizSummaryResponse.YourDifficulty.entries.first { it.value == l.value }
                    } ?: shown.quiz.yourDifficulty,
                ),
            ),
        )
        viewModelScope.launch {
            when (val rated = social.rateQuiz(quizId, stars, level)) {
                is ApiResult.Success -> (_quiz.value as? UiState.Content)?.value?.let {
                    _quiz.value = UiState.Content(it.copy(quiz = rated.value))
                }
                is ApiResult.Failure -> {
                    _quiz.value = UiState.Content(shown)
                    _failure.value = rated
                }
            }
        }
    }

    /** Flags the quiz, or one question of it when [questionId] is given. */
    fun flag(questionId: Long?, reason: FlagQuiz.Reason, note: String?) {
        act({ social.flagQuiz(quizId, questionId, reason, note) }) { _flagged.value = true }
    }

    /** Blocks the author: their quizzes and everything else of theirs go, so the screen does too. */
    fun blockAuthor(handle: String) {
        act({ social.block(handle) }) { _gone.value = true }
    }

    fun delete() {
        act({ social.deleteQuiz(quizId) }) { _gone.value = true }
    }

    private fun act(action: suspend () -> ApiResult<Unit>, onDone: () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            when (val done = action()) {
                is ApiResult.Success -> onDone()
                is ApiResult.Failure -> _failure.value = done
            }
            _busy.value = false
        }
    }

    fun dismissFlagged() {
        _flagged.value = false
    }

    fun dismissFailure() {
        _failure.value = null
    }
}

/**
 * The questions to answer: those players' flags have hidden are left out,
 * also for the author, who answers what players see.
 */
internal fun playable(quiz: QuizResponse): List<QuizQuestionResponse> = quiz.questions.filter { it.hidden != true }

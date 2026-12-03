package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.QuizResponse
import dev.huelin.watchguru.api.models.QuizResultResponse
import dev.huelin.watchguru.api.models.ReportReason
import dev.huelin.watchguru.data.ApiResult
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

    private val _reported = MutableStateFlow(false)
    val reported: StateFlow<Boolean> = _reported.asStateFlow()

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
                    _answers.value = List(loaded.value.questions.size) { null }
                    _current.value = 0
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

    fun report(reason: ReportReason, note: String?) {
        act({ social.reportQuiz(quizId, reason, note) }) { _reported.value = true }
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

    fun dismissReported() {
        _reported.value = false
    }

    fun dismissFailure() {
        _failure.value = null
    }
}

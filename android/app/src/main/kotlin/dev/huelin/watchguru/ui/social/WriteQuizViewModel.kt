package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.QuizQuestion
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One question being written; [correct] indexes [options]. */
data class DraftQuestion(
    val id: Long = nextDraftId++,
    val text: String = "",
    val options: List<String> = listOf("", ""),
    val correct: Int = 0,
) {
    /** Nothing typed yet. */
    val blank: Boolean get() = text.isBlank() && options.all { it.isBlank() }
}

private var nextDraftId = 0L

/** As the server compares answers: spaces collapsed, ends trimmed, case ignored. */
internal fun normalised(text: String): String = text.trim().replace(Regex("\\s+"), " ").lowercase()

/**
 * Writing a quiz about a title. The limits are the server's, checked here as
 * well so that Save is only offered for something it will take; the word
 * filter is only the server's.
 */
@HiltViewModel
class WriteQuizViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
    private val catalog: WatchGuruRepository,
) : ViewModel() {

    companion object {
        const val QUESTIONS_MIN = 3
        const val QUESTIONS_MAX = 15
        const val OPTIONS_MIN = 2
        const val OPTIONS_MAX = 4
        const val QUESTION_MAX = 200
        const val OPTION_MAX = 80
    }

    private val titleId: Long = checkNotNull(savedStateHandle[Routes.ARG_TITLE_ID])

    private val _titleName = MutableStateFlow<String?>(null)
    val titleName: StateFlow<String?> = _titleName.asStateFlow()

    private val _questions = MutableStateFlow(List(QUESTIONS_MIN) { DraftQuestion() })
    val questions: StateFlow<List<DraftQuestion>> = _questions.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /** The new quiz's id once saved; the screen opens it. */
    private val _saved = MutableStateFlow<Long?>(null)
    val saved: StateFlow<Long?> = _saved.asStateFlow()

    init {
        viewModelScope.launch {
            (catalog.title(titleId) as? ApiResult.Success)?.value?.let { _titleName.value = it.primaryTitle }
        }
    }

    fun setText(index: Int, text: String) = edit(index) { it.copy(text = cut(text, QUESTION_MAX)) }

    fun setOption(index: Int, option: Int, text: String) = edit(index) {
        it.copy(options = it.options.toMutableList().also { o -> o[option] = cut(text, OPTION_MAX) })
    }

    fun setCorrect(index: Int, option: Int) = edit(index) { it.copy(correct = option) }

    fun addOption(index: Int) = edit(index) {
        if (it.options.size < OPTIONS_MAX) it.copy(options = it.options + "") else it
    }

    fun removeOption(index: Int, option: Int) = edit(index) {
        if (it.options.size <= OPTIONS_MIN) return@edit it
        val correct = when {
            it.correct == option -> 0
            it.correct > option -> it.correct - 1
            else -> it.correct
        }
        it.copy(options = it.options.filterIndexed { i, _ -> i != option }, correct = correct)
    }

    fun addQuestion() {
        if (_questions.value.size < QUESTIONS_MAX) _questions.value = _questions.value + DraftQuestion()
    }

    fun removeQuestion(index: Int) {
        if (_questions.value.size > QUESTIONS_MIN) {
            _questions.value = _questions.value.filterIndexed { i, _ -> i != index }
        }
    }

    /** Why a question cannot be saved yet, or null when it can. */
    fun problem(question: DraftQuestion): Problem? = when {
        question.text.isBlank() -> Problem.NO_QUESTION
        question.options.any { it.isBlank() } -> Problem.EMPTY_ANSWER
        question.options.map(::normalised).toSet().size < question.options.size -> Problem.SAME_ANSWERS
        else -> null
    }

    fun save() {
        val drafts = _questions.value
        if (_saving.value || drafts.any { problem(it) != null }) return
        _saving.value = true
        viewModelScope.launch {
            val sent = social.createQuiz(
                titleId,
                drafts.map { QuizQuestion(correct = it.correct, options = it.options.map(String::trim), text = it.text.trim()) },
            )
            when (sent) {
                is ApiResult.Success -> _saved.value = sent.value.quiz.id
                is ApiResult.Failure -> _failure.value = sent
            }
            _saving.value = false
        }
    }

    /** Whether leaving would throw something away. */
    fun hasEdits(): Boolean = _questions.value.any { !it.blank }

    fun dismissFailure() {
        _failure.value = null
    }

    private fun edit(index: Int, change: (DraftQuestion) -> DraftQuestion) {
        if (_saving.value) return
        _questions.value = _questions.value.mapIndexed { i, q -> if (i == index) change(q) else q }
    }

    /** At most [max] Unicode code points, as the server counts, cut between characters. */
    private fun cut(text: String, max: Int): String {
        val flat = text.replace('\n', ' ')
        if (flat.codePointCount(0, flat.length) <= max) return flat
        return flat.substring(0, flat.offsetByCodePoints(0, max))
    }

    enum class Problem { NO_QUESTION, EMPTY_ANSWER, SAME_ANSWERS }
}

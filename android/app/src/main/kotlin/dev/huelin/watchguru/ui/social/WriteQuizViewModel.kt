package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.QuizQuestion
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.QuizLevel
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

    /** The quiz being changed (#151); null when writing a new one. */
    val quizId: Long? = savedStateHandle.get<Long>(Routes.ARG_QUIZ_ID)?.takeIf { it > 0 }

    /** The title a new quiz is about; from the quiz itself when editing. */
    private var titleId: Long? = savedStateHandle.get<Long>(Routes.ARG_TITLE_ID)?.takeIf { it > 0 }

    private val _difficulty = MutableStateFlow(QuizLevel.MEDIUM)
    val difficulty: StateFlow<QuizLevel> = _difficulty.asStateFlow()

    /** Seasons 1 to this; null for the whole series. */
    private val _upToSeason = MutableStateFlow<Int?>(null)
    val upToSeason: StateFlow<Int?> = _upToSeason.asStateFlow()

    /** The series' seasons to choose from; null for a film. */
    private val _seasons = MutableStateFlow<Int?>(null)
    val seasons: StateFlow<Int?> = _seasons.asStateFlow()

    /** Editing: the quiz is in the form. Nothing can be saved before. */
    private val _loaded = MutableStateFlow(quizId == null)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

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

    /** Editing: the form as loaded, to tell whether anything changed. */
    private var original: List<Any?> = emptyList()

    init {
        viewModelScope.launch {
            if (quizId != null) {
                when (val quiz = social.quiz(quizId)) {
                    is ApiResult.Success -> {
                        val q = quiz.value
                        _questions.value = q.questions.map {
                            DraftQuestion(text = it.text, options = it.options, correct = it.correct ?: 0)
                        }
                        _difficulty.value = q.quiz.level
                        _upToSeason.value = q.quiz.upToSeason
                        _titleName.value = q.quiz.title
                        titleId = q.quiz.titleId
                        original = snapshot()
                        _loaded.value = true
                    }
                    is ApiResult.Failure -> {
                        _failure.value = quiz
                        return@launch
                    }
                }
            }
            val id = titleId ?: return@launch
            (catalog.title(id) as? ApiResult.Success)?.value?.let {
                _titleName.value = it.primaryTitle
                if (it.titleType == TitleResponse.TitleType.TV_SERIES) _seasons.value = maxOf(it.numberOfSeasons ?: 1, 1)
            }
        }
    }

    fun setDifficulty(level: QuizLevel) {
        _difficulty.value = level
    }

    fun setUpToSeason(season: Int?) {
        _upToSeason.value = season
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
        if (_saving.value || !_loaded.value || drafts.any { problem(it) != null }) return
        val questions = drafts.map {
            QuizQuestion(correct = it.correct, options = it.options.map(String::trim), text = it.text.trim())
        }
        val editing = quizId
        val about = titleId
        if (editing == null && about == null) return
        _saving.value = true
        viewModelScope.launch {
            val sent = if (editing != null) {
                social.updateQuiz(editing, questions, _difficulty.value, _upToSeason.value)
            } else {
                social.createQuiz(checkNotNull(about), questions, _difficulty.value, _upToSeason.value)
            }
            when (sent) {
                is ApiResult.Success -> _saved.value = sent.value.quiz.id
                is ApiResult.Failure -> _failure.value = sent
            }
            _saving.value = false
        }
    }

    /** Whether leaving would throw something away. */
    fun hasEdits(): Boolean =
        if (quizId != null) _loaded.value && snapshot() != original else _questions.value.any { !it.blank }

    /** Everything the form holds, without the drafts' own ids. */
    private fun snapshot(): List<Any?> =
        listOf(_difficulty.value, _upToSeason.value) + _questions.value.map { Triple(it.text, it.options, it.correct) }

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

package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FlagQuiz
import dev.huelin.watchguru.api.models.QuizQuestionResponse
import dev.huelin.watchguru.api.models.QuizResponse
import dev.huelin.watchguru.api.models.QuizResultResponse
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.data.QuizLevel
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuizScreen(
    onBack: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    onEdit: (Long) -> Unit,
    viewModel: QuizViewModel = hiltViewModel(),
) {
    val quiz by viewModel.quiz.collectAsStateWithLifecycle()
    val answers by viewModel.answers.collectAsStateWithLifecycle()
    val current by viewModel.current.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val flagged by viewModel.flagged.collectAsStateWithLifecycle()
    val spoilersAccepted by viewModel.spoilersAccepted.collectAsStateWithLifecycle()
    val gone by viewModel.gone.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    /** What is being flagged: a question's id, [FLAG_WHOLE_QUIZ], or nothing. */
    var flagTarget by rememberSaveable { mutableStateOf<Long?>(null) }
    ReloadOnReturn(viewModel::resumed)
    var deleting by rememberSaveable { mutableStateOf(false) }
    var blocking by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(gone) { if (gone) onBack() }
    val failureText = failure?.let { socialFailureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            viewModel.dismissFailure()
        }
    }
    val flaggedText = stringResource(R.string.social_quiz_flag_thanks)
    LaunchedEffect(flagged) {
        if (flagged) {
            snackbar.showSnackbar(flaggedText)
            viewModel.dismissFlagged()
        }
    }

    val loaded = (quiz as? UiState.Content)?.value?.quiz
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.social_quiz)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (loaded != null) {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.social_more))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (loaded.mine) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.social_quiz_edit)) },
                                        enabled = !busy,
                                        onClick = { menu = false; viewModel.startEditing(); onEdit(loaded.id) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.social_quiz_delete), color = MaterialTheme.colorScheme.error) },
                                        enabled = !busy,
                                        onClick = { menu = false; deleting = true },
                                    )
                                } else {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.social_quiz_flag_quiz)) },
                                        enabled = !busy,
                                        onClick = { menu = false; flagTarget = FLAG_WHOLE_QUIZ },
                                    )
                                    loaded.authorHandle?.let { handle ->
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.social_quiz_block_author, handle)) },
                                            enabled = !busy,
                                            onClick = { menu = false; blocking = true },
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (val state = quiz) {
            is UiState.Content -> {
                val done = result
                val summary = state.value.quiz
                if (done == null && summary.spoilerRisk && !summary.mine && !spoilersAccepted && summary.yourScore == null) {
                    SpoilerGate(summary, onOpenTitle, onPlay = viewModel::acceptSpoilers, onLeave = onBack, modifier = modifier)
                } else if (done == null && playable(state.value).isEmpty()) {
                    FullScreenMessage(
                        icon = Icons.Outlined.Quiz,
                        message = stringResource(R.string.social_error_quiz_not_found),
                        modifier = modifier,
                    )
                } else if (done == null) {
                    Asking(
                        quiz = state.value,
                        answers = answers,
                        current = current,
                        busy = busy,
                        onOpenTitle = onOpenTitle,
                        onChoose = viewModel::choose,
                        onNext = viewModel::next,
                        onPrevious = viewModel::previous,
                        onSubmit = viewModel::submit,
                        onEdit = { viewModel.startEditing(); onEdit(summary.id) },
                        modifier = modifier,
                    )
                } else {
                    Scored(
                        quiz = state.value,
                        answers = answers,
                        result = done,
                        onStars = { viewModel.rate(stars = it) },
                        onLevel = { viewModel.rate(level = it) },
                        onFlag = { flagTarget = it },
                        onRetake = viewModel::retake,
                        onDone = onBack,
                        modifier = modifier,
                    )
                }
            }
            is UiState.Error -> SocialErrorView(state.failure, onRetry = viewModel::load, modifier = modifier)
            else -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
    }

    val target = flagTarget
    val content = (quiz as? UiState.Content)?.value
    if (target != null && content != null) {
        val question = content.questions.firstOrNull { it.id == target }
        FlagQuizDialog(
            question = question?.text,
            taken = content.quiz.yourScore != null || result != null,
            onSend = { reason, note -> viewModel.flag(question?.id, reason, note) },
            onDismiss = { flagTarget = null },
        )
    }
    val author = loaded?.authorHandle
    if (blocking && author != null) {
        AlertDialog(
            onDismissRequest = { blocking = false },
            title = { Text(stringResource(R.string.social_quiz_block_author, author)) },
            text = { Text(stringResource(R.string.social_block_message)) },
            confirmButton = {
                TextButton(onClick = { blocking = false; viewModel.blockAuthor(author) }) {
                    Text(stringResource(R.string.social_block), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { blocking = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.social_quiz_delete_title)) },
            text = { Text(stringResource(R.string.social_quiz_delete_message)) },
            confirmButton = {
                TextButton(onClick = { deleting = false; viewModel.delete() }) {
                    Text(stringResource(R.string.social_quiz_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** What the quiz is about and who wrote it; opens the title when the catalogue has it. */
@Composable
private fun QuizHeader(summary: QuizSummaryResponse, onOpenTitle: (Long) -> Unit) {
    val titleId = summary.titleId
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (titleId != null) {
                    Modifier.clickable(
                        onClickLabel = stringResource(R.string.social_feed_open_title),
                        role = Role.Button,
                    ) { onOpenTitle(titleId) }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Poster(url = summary.posterUrl, title = summary.title, modifier = Modifier.width(48.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                text = summary.year?.let { "${summary.title} ($it)" } ?: summary.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (summary.official) {
                    stringResource(R.string.social_quiz_by_service)
                } else {
                    quizAuthor(summary)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            QuizBadges(summary)
        }
    }
}

/** Before a quiz that goes further than the player has watched: say so, and let them choose. */
@Composable
private fun SpoilerGate(
    summary: QuizSummaryResponse,
    onOpenTitle: (Long) -> Unit,
    onPlay: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        QuizHeader(summary, onOpenTitle)
        Icon(
            Icons.Outlined.VisibilityOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.padding(top = 24.dp).size(48.dp),
        )
        Text(
            stringResource(R.string.social_quiz_spoiler_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(top = 12.dp).semantics { heading() },
        )
        val season = summary.upToSeason
        Text(
            text = if (season != null) {
                stringResource(R.string.social_quiz_spoiler_seasons, season)
            } else {
                stringResource(R.string.social_quiz_spoiler_whole)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        Button(onClick = onPlay, modifier = Modifier.padding(top = 8.dp)) {
            Text(stringResource(R.string.social_quiz_spoiler_play))
        }
        TextButton(onClick = onLeave) { Text(stringResource(R.string.social_quiz_spoiler_leave)) }
    }
}

/** For the author: what players flagged, so it can be fixed. */
@Composable
private fun AuthorNotice(quiz: QuizResponse, onEdit: () -> Unit) {
    val flaggedQuestions = quiz.questions.withIndex().filter { (it.value.flagCount ?: 0) > 0 }
    val quizFlags = quiz.quizFlags.orEmpty()
    if (!quiz.quiz.mine || (!quiz.quiz.hidden && flaggedQuestions.isEmpty() && quizFlags.isEmpty())) return
    OutlinedCard(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(
                stringResource(
                    if (quiz.quiz.hidden) R.string.social_quiz_author_hidden else R.string.social_quiz_author_flagged,
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            flaggedQuestions.forEach { (index, question) ->
                val reason = question.flagReason?.let { r -> FlagQuiz.Reason.entries.firstOrNull { it.value == r.value } }
                Text(
                    stringResource(
                        R.string.social_quiz_author_question,
                        index + 1,
                        reason?.let { stringResource(flagLabel(it)) }.orEmpty(),
                        question.flagCount ?: 0,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            quizFlags.forEach { flag ->
                val reason = FlagQuiz.Reason.entries.firstOrNull { it.value == flag.reason.value }
                Text(
                    stringResource(
                        R.string.social_quiz_author_whole,
                        reason?.let { stringResource(flagLabel(it)) }.orEmpty(),
                        flag.count,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (quiz.questions.any { it.hidden == true }) {
                Text(
                    stringResource(R.string.social_quiz_author_hidden_questions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onEdit, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(R.string.social_quiz_edit))
            }
        }
    }
}

@Composable
private fun Asking(
    quiz: QuizResponse,
    answers: List<Int?>,
    current: Int,
    busy: Boolean,
    onOpenTitle: (Long) -> Unit,
    onChoose: (Int) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSubmit: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier,
) {
    val questions = playable(quiz)
    val count = questions.size
    val question: QuizQuestionResponse = questions.getOrNull(current) ?: return
    val chosen = answers.getOrNull(current)
    val last = current == count - 1
    Column(modifier.verticalScroll(rememberScrollState())) {
        QuizHeader(quiz.quiz, onOpenTitle)
        Column(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .widthIn(max = 600.dp),
        ) {
            AuthorNotice(quiz, onEdit)
            LinearProgressIndicator(
                progress = { (current + 1f) / count },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Text(
                text = stringResource(R.string.social_quiz_progress, current + 1, count),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                text = question.text,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(top = 12.dp, bottom = 16.dp).semantics { heading() },
            )
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                question.options.forEachIndexed { index, option ->
                    val selected = chosen == index
                    OutlinedCard(
                        border = BorderStroke(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected, enabled = !busy, role = Role.RadioButton) { onChoose(index) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 8.dp),
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(option, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 12.dp))
                        }
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
            ) {
                if (current > 0) {
                    OutlinedButton(onClick = onPrevious, enabled = !busy) {
                        Text(stringResource(R.string.social_quiz_previous))
                    }
                }
                Spacer(Modifier.weight(1f))
                if (last) {
                    Button(onClick = onSubmit, enabled = !busy && answers.all { it != null }) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.social_quiz_finish))
                        }
                    }
                } else {
                    Button(onClick = onNext, enabled = chosen != null) {
                        Text(stringResource(R.string.social_quiz_next))
                    }
                }
            }
        }
    }
}

@Composable
private fun Scored(
    quiz: QuizResponse,
    answers: List<Int?>,
    result: QuizResultResponse,
    onStars: (Int) -> Unit,
    onLevel: (QuizLevel) -> Unit,
    onFlag: (Long) -> Unit,
    onRetake: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier,
) {
    val scoreLabel = stringResource(R.string.social_quiz_score_spoken, result.score, result.total)
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.social_quiz_score, result.score, result.total),
            style = MaterialTheme.typography.displayMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 16.dp).semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = scoreLabel
            },
        )
        Text(
            text = stringResource(
                when {
                    result.score == result.total -> R.string.social_quiz_perfect
                    result.score * 2 >= result.total -> R.string.social_quiz_good
                    else -> R.string.social_quiz_keep_watching
                },
            ),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (!result.first) {
            Text(
                text = stringResource(R.string.social_quiz_first_counts, result.firstScore, result.total),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (!quiz.quiz.mine) {
            RateQuizCard(
                stars = quiz.quiz.yourStars,
                level = quiz.quiz.yourLevel,
                onStars = onStars,
                onLevel = onLevel,
                modifier = Modifier.widthIn(max = 600.dp).padding(top = 24.dp),
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(top = 24.dp),
        ) {
            playable(quiz).forEachIndexed { i, q ->
                val right = result.correct.getOrNull(i)
                val mine = answers.getOrNull(i)
                val ok = mine != null && mine == right
                Column {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            imageVector = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel,
                            contentDescription = stringResource(if (ok) R.string.social_quiz_right else R.string.social_quiz_wrong),
                            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(q.text, style = MaterialTheme.typography.titleSmall)
                            if (!ok && mine != null) {
                                Text(
                                    text = stringResource(R.string.social_quiz_your_answer, q.options.getOrElse(mine) { "" }),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (right != null) {
                                Text(
                                    text = stringResource(R.string.social_quiz_right_answer, q.options.getOrElse(right) { "" }),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        if (!quiz.quiz.mine) {
                            IconButton(onClick = { onFlag(q.id) }) {
                                Icon(
                                    Icons.Outlined.Flag,
                                    contentDescription = stringResource(R.string.social_quiz_flag_question_number, i + 1),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(vertical = 24.dp),
        ) {
            OutlinedButton(onClick = onRetake) { Text(stringResource(R.string.social_quiz_retake)) }
            Button(onClick = onDone) { Text(stringResource(R.string.social_quiz_done)) }
        }
        if (!quiz.quiz.mine) {
            Text(
                stringResource(R.string.social_quiz_flag_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The flag dialog's target for the quiz as a whole; question ids are positive. */
private const val FLAG_WHOLE_QUIZ = -1L

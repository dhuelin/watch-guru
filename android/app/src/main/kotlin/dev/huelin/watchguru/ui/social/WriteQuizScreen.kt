package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.QuizLevel
import dev.huelin.watchguru.data.socialCode

/**
 * Writing a quiz: 3 to 15 multiple-choice questions, each with 2 to 4
 * answers and the right one marked. Once saved, the quiz opens, so its author
 * sees it as others will.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WriteQuizScreen(
    onBack: () -> Unit,
    onSaved: (Long) -> Unit,
    viewModel: WriteQuizViewModel = hiltViewModel(),
) {
    val titleName by viewModel.titleName.collectAsStateWithLifecycle()
    val questions by viewModel.questions.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    val difficulty by viewModel.difficulty.collectAsStateWithLifecycle()
    val upToSeason by viewModel.upToSeason.collectAsStateWithLifecycle()
    val seasons by viewModel.seasons.collectAsStateWithLifecycle()
    val loaded by viewModel.loaded.collectAsStateWithLifecycle()
    val editing = viewModel.quizId != null
    val snackbar = remember { SnackbarHostState() }
    var showProblems by rememberSaveable { mutableStateOf(false) }
    var confirmingDiscard by rememberSaveable { mutableStateOf(false) }
    val leave: () -> Unit = {
        if (viewModel.hasEdits() && saved == null) {
            confirmingDiscard = true
        } else {
            onBack()
        }
    }
    BackHandler(onBack = leave)

    LaunchedEffect(saved) { saved?.let(onSaved) }
    val failureText = failure?.let {
        if (it.socialCode == dev.huelin.watchguru.data.SocialCodes.QUIZ_INVALID) {
            stringResource(R.string.social_quiz_invalid)
        } else {
            socialFailureMessage(it)
        }
    }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            viewModel.dismissFailure()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(titleName?.let { stringResource(R.string.social_quiz_write_about, it) }
                        ?: stringResource(if (editing) R.string.social_quiz_edit else R.string.social_quiz_write))
                },
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (saving) {
                        CircularProgressIndicator(modifier = Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 2.dp)
                    } else {
                        TextButton(enabled = loaded, onClick = {
                            showProblems = true
                            viewModel.save()
                        }) { Text(stringResource(if (editing) R.string.social_quiz_save else R.string.social_quiz_publish)) }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "hint") {
                Text(
                    text = stringResource(R.string.social_quiz_write_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item(key = "about") {
                AboutQuiz(
                    difficulty = difficulty,
                    upToSeason = upToSeason,
                    seasons = seasons,
                    enabled = !saving,
                    onDifficulty = viewModel::setDifficulty,
                    onUpToSeason = viewModel::setUpToSeason,
                )
            }
            itemsIndexed(questions, key = { _, question -> question.id }) { index, question ->
                QuestionEditor(
                    index = index,
                    question = question,
                    canRemove = questions.size > WriteQuizViewModel.QUESTIONS_MIN,
                    problem = if (showProblems) viewModel.problem(question) else null,
                    enabled = !saving,
                    viewModel = viewModel,
                )
            }
            item(key = "add") {
                if (questions.size < WriteQuizViewModel.QUESTIONS_MAX) {
                    OutlinedButton(onClick = viewModel::addQuestion, enabled = !saving, modifier = Modifier.padding(bottom = 24.dp)) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.social_quiz_add_question))
                    }
                }
            }
        }
    }
    if (confirmingDiscard) {
        DiscardDialog(editing, onDiscard = { confirmingDiscard = false; onBack() }, onKeep = { confirmingDiscard = false })
    }
}

/** How hard the quiz is and, for a series, how far into it it goes (#151). */
@Composable
private fun AboutQuiz(
    difficulty: QuizLevel,
    upToSeason: Int?,
    seasons: Int?,
    enabled: Boolean,
    onDifficulty: (QuizLevel) -> Unit,
    onUpToSeason: (Int?) -> Unit,
) {
    ElevatedCard(modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.social_quiz_about),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.social_quiz_difficulty),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
            LevelPicker(difficulty, { if (enabled) onDifficulty(it) })
            if (seasons != null) {
                var open by remember { mutableStateOf(false) }
                Text(
                    stringResource(R.string.social_quiz_covers),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                Box {
                    OutlinedButton(onClick = { open = true }, enabled = enabled) {
                        Text(seasonScope(upToSeason) ?: stringResource(R.string.social_quiz_whole_series))
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.social_quiz_whole_series)) },
                            onClick = { open = false; onUpToSeason(null) },
                        )
                        for (season in 1..maxOf(seasons, upToSeason ?: 1)) {
                            DropdownMenuItem(
                                text = { Text(seasonScope(season).orEmpty()) },
                                onClick = { open = false; onUpToSeason(season) },
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.social_quiz_covers_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun DiscardDialog(editing: Boolean, onDiscard: () -> Unit, onKeep: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = {
            Text(stringResource(if (editing) R.string.social_quiz_discard_changes else R.string.social_quiz_discard_title))
        },
        confirmButton = {
            TextButton(onClick = onDiscard) {
                Text(stringResource(R.string.social_quiz_discard), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onKeep) { Text(stringResource(R.string.social_quiz_keep_editing)) } },
    )
}

@Composable
private fun QuestionEditor(
    index: Int,
    question: DraftQuestion,
    canRemove: Boolean,
    problem: WriteQuizViewModel.Problem?,
    enabled: Boolean,
    viewModel: WriteQuizViewModel,
) {
    ElevatedCard(modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.social_quiz_question_number, index + 1),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                if (canRemove) {
                    IconButton(onClick = { viewModel.removeQuestion(index) }, enabled = enabled) {
                        Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.social_quiz_remove_question, index + 1))
                    }
                }
            }
            OutlinedTextField(
                value = question.text,
                onValueChange = { viewModel.setText(index, it) },
                label = { Text(stringResource(R.string.social_quiz_question)) },
                isError = problem == WriteQuizViewModel.Problem.NO_QUESTION,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                supportingText = {
                    Text("${question.text.codePointCount(0, question.text.length)} / ${WriteQuizViewModel.QUESTION_MAX}")
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.social_quiz_mark_right),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
            Column(Modifier.selectableGroup()) {
                question.options.forEachIndexed { option, text ->
                    val answerLabel = stringResource(R.string.social_quiz_answer_number, option + 1)
                    val rightLabel = stringResource(R.string.social_quiz_mark_right_answer, option + 1)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = question.correct == option,
                            onClick = { viewModel.setCorrect(index, option) },
                            enabled = enabled,
                            modifier = Modifier.semantics { contentDescription = rightLabel },
                        )
                        OutlinedTextField(
                            value = text,
                            onValueChange = { viewModel.setOption(index, option, it) },
                            label = { Text(answerLabel) },
                            singleLine = true,
                            isError = problem != null && problem != WriteQuizViewModel.Problem.NO_QUESTION && text.isBlank(),
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier.weight(1f),
                        )
                        if (question.options.size > WriteQuizViewModel.OPTIONS_MIN) {
                            IconButton(onClick = { viewModel.removeOption(index, option) }, enabled = enabled) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.social_quiz_remove_answer, option + 1))
                            }
                        }
                    }
                }
            }
            if (question.options.size < WriteQuizViewModel.OPTIONS_MAX) {
                TextButton(onClick = { viewModel.addOption(index) }, enabled = enabled) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.social_quiz_add_answer))
                }
            }
            problem?.let {
                Text(
                    text = stringResource(
                        when (it) {
                            WriteQuizViewModel.Problem.NO_QUESTION -> R.string.social_quiz_problem_question
                            WriteQuizViewModel.Problem.EMPTY_ANSWER -> R.string.social_quiz_problem_empty
                            WriteQuizViewModel.Problem.SAME_ANSWERS -> R.string.social_quiz_problem_same
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

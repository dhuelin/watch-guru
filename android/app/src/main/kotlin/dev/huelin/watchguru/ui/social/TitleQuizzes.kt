package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.UiState

private const val SHOWN = 3

/**
 * The title detail's quizzes: the first few about this title, and a way to
 * write one. Nothing at all when there are none and the caller cannot write
 * one, or when they cannot be loaded: the rest of the screen matters more.
 */
@Composable
fun TitleQuizzes(
    onOpenQuiz: (Long) -> Unit,
    onOpenAll: (Long) -> Unit,
    onWrite: (Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: QuizListViewModel = hiltViewModel(key = "title-quizzes"),
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val canWrite by viewModel.canWrite.collectAsStateWithLifecycle()
    ReloadOnReturn(viewModel::load)
    val titleId = viewModel.titleId ?: return
    val quizzes = (items as? UiState.Content)?.value.orEmpty()
    if (quizzes.isEmpty() && !(canWrite && items is UiState.Empty)) return

    Column(modifier) {
        Text(
            text = stringResource(R.string.social_quizzes),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        if (quizzes.isEmpty()) {
            Text(
                text = stringResource(R.string.social_quizzes_none_yet),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
        }
        quizzes.take(SHOWN).forEach { quiz ->
            QuizRow(quiz, showTitle = false, onClick = { onOpenQuiz(quiz.id) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (canWrite) {
                OutlinedButton(onClick = { onWrite(titleId) }) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.social_quiz_write))
                }
            }
            if (quizzes.size > SHOWN) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onOpenAll(titleId) }) { Text(stringResource(R.string.social_quizzes_all)) }
            }
        }
    }
}

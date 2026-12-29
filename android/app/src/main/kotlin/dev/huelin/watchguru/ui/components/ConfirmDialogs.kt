package dev.huelin.watchguru.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.huelin.watchguru.R

/** A question with its answer in words, and Cancel. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String?,
    action: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }) {
                Text(action, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Asks before "Watched" ticks the episodes of a series (#415). */
@Composable
fun WatchedDialog(question: WatchedQuestion, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val name = question.name
    val episodes = question.episodes
    ConfirmDialog(
        title = when {
            name == null -> pluralStringResource(R.plurals.watched_question_titles, question.titles, question.titles)
            episodes == null -> stringResource(R.string.watched_question_series, name)
            else -> pluralStringResource(R.plurals.watched_question_episodes, episodes, episodes, name)
        },
        text = when {
            name != null -> null
            episodes == null -> stringResource(R.string.watched_question_titles_series)
            else -> pluralStringResource(R.plurals.watched_question_titles_episodes, episodes, episodes)
        },
        action = stringResource(R.string.action_mark_watched),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

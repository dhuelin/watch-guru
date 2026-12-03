package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.components.UiState

/**
 * The title detail's Recommend action: an app bar button, and the sheet it
 * opens. Shows nothing for someone who is not in Friends, since they have no
 * followers to send it to. Outcomes go to the screen's [snackbar].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecommendAction(
    titleName: String,
    snackbar: SnackbarHostState,
    viewModel: RecommendViewModel = hiltViewModel(),
) {
    val ownHandle by viewModel.ownHandle.collectAsStateWithLifecycle()
    val sent by viewModel.sent.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }

    val sentText = sent?.let { pluralStringResource(R.plurals.social_recommend_sent, it, it) }
    LaunchedEffect(sentText) {
        if (sentText != null) {
            snackbar.showSnackbar(sentText)
            viewModel.dismissSent()
        }
    }
    val failureText = failure?.let { socialFailureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            viewModel.dismissFailure()
        }
    }

    if (ownHandle == null) return
    IconButton(onClick = {
        viewModel.start()
        open = true
    }) {
        Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = stringResource(R.string.social_recommend))
    }
    if (open) {
        RecommendSheet(titleName, viewModel, onClose = { open = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecommendSheet(titleName: String, viewModel: RecommendViewModel, onClose: () -> Unit) {
    val followers by viewModel.followers.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val note by viewModel.note.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    text = stringResource(R.string.social_recommend_title, titleName),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.social_recommend_who),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = viewModel::setNote,
                    label = { Text(stringResource(R.string.social_recommend_note)) },
                    supportingText = { Text("${note.length} / $RECOMMEND_NOTE_MAX") },
                    singleLine = true,
                    enabled = !sending,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 360.dp)) {
                when (val state = followers) {
                    is UiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    is UiState.Error -> SocialErrorView(
                        state.failure,
                        onRetry = viewModel::loadFollowers,
                        verticalArrangement = Arrangement.Top,
                    )
                    is UiState.Content -> LazyColumn {
                        itemsIndexed(state.value, key = { _, user -> user.handle }) { index, user ->
                            if (index >= state.value.size - 5) {
                                LaunchedEffect(state.value.size) { viewModel.loadMoreFollowers() }
                            }
                            val chosen = user.handle in selected
                            PersonRow(
                                user = user,
                                onClick = { viewModel.toggle(user.handle) }.takeIf { !sending },
                                // The row is the control; the box only shows its state.
                                trailing = { Checkbox(checked = chosen, onCheckedChange = null) },
                            )
                        }
                    }
                    else -> Text(
                        text = stringResource(R.string.social_recommend_no_followers),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Button(
                    onClick = { viewModel.send(onDone = onClose) },
                    enabled = selected.isNotEmpty() && !sending,
                ) {
                    Text(
                        if (selected.isEmpty()) {
                            stringResource(R.string.social_recommend_send)
                        } else {
                            pluralStringResource(R.plurals.social_recommend_send_to, selected.size, selected.size)
                        },
                    )
                }
            }
        }
    }
}

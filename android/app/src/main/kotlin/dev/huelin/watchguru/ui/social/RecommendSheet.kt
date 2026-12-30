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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.components.AskForMore
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.listEnd

/**
 * The title detail's Recommend action: an app bar button, and the sheet it
 * opens. Shows nothing for someone who is not in Friends, since they have no
 * followers to send it to. Success goes to the screen's [snackbar]; a failure
 * is shown in the sheet, which a snackbar below it would be hidden behind.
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
    var open by rememberSaveable { mutableStateOf(false) }

    val sentText = sent?.let { pluralStringResource(R.plurals.social_recommend_sent, it, it) }
    LaunchedEffect(sentText) {
        if (sentText != null) {
            snackbar.showSnackbar(sentText)
            viewModel.dismissSent()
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
    val end by viewModel.end.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val note by viewModel.note.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val full = selected.size >= RECOMMEND_RECIPIENTS_MAX

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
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
                    supportingText = { Text("${note.codePointCount(0, note.length)} / $RECOMMEND_NOTE_MAX") },
                    singleLine = true,
                    enabled = !sending,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = viewModel::setQuery,
                    placeholder = { Text(stringResource(R.string.social_recommend_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setQuery("") }) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_clear_search))
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    singleLine = true,
                    enabled = !sending,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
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
                            AskForMore(index, state.value.size, canAsk = end == ListEnd.MORE, onMore = viewModel::loadMoreFollowers)
                            val chosen = user.handle in selected
                            val enabled = !sending && (chosen || !full)
                            PersonRow(
                                user = user,
                                onClick = null,
                                // The row is the control; the box only shows its state.
                                trailing = { Checkbox(checked = chosen, onCheckedChange = null, enabled = enabled) },
                                modifier = Modifier.toggleable(
                                    value = chosen,
                                    enabled = enabled,
                                    role = Role.Checkbox,
                                    onValueChange = { viewModel.toggle(user.handle) },
                                ),
                            )
                        }
                        listEnd(end, onRetry = viewModel::retryMore)
                    }
                    else -> Text(
                        text = if (query.isBlank()) {
                            stringResource(R.string.social_recommend_no_followers)
                        } else {
                            stringResource(R.string.social_recommend_no_match, query.trim())
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            if (full) {
                Text(
                    text = stringResource(R.string.social_recommend_max, RECOMMEND_RECIPIENTS_MAX),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            failure?.let {
                Text(
                    text = socialFailureMessage(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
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

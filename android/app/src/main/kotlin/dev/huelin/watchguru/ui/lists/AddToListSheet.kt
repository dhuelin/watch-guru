package dev.huelin.watchguru.ui.lists

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ListSummaryResponse
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.failureMessage

/**
 * "Add to list" on a title's screen (#256): a top bar button that opens a
 * sheet of every list, ticked where the title is on it already.
 */
@Composable
fun AddToListAction(viewModel: AddToListViewModel = hiltViewModel()) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, contentDescription = stringResource(R.string.lists_add_to_list))
    }
    if (open) {
        AddToListSheet(viewModel, onClose = { open = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddToListSheet(viewModel: AddToListViewModel, onClose: () -> Unit) {
    val lists by viewModel.lists.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    var creating by rememberSaveable { mutableStateOf(false) }
    // Here rather than on the tap, so a sheet restored after process death loads too.
    LaunchedEffect(Unit) { viewModel.load() }

    // A toast rather than the screen's snackbar: the sheet covers it.
    val context = LocalContext.current
    val failureText = failure?.let { failureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            Toast.makeText(context, failureText, Toast.LENGTH_SHORT).show()
            viewModel.failureShown()
        }
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Text(
                text = stringResource(R.string.lists_add_to_list),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ListItem(
                onClick = { creating = true },
                leadingContent = { Icon(Icons.Outlined.Add, contentDescription = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.semantics { role = Role.Button },
                content = { Text(stringResource(R.string.lists_new)) },
            )
            HorizontalDivider()
            when (val state = lists) {
                is UiState.Loading -> CircularProgressIndicator(Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
                is UiState.Error -> ErrorView(state.failure, onRetry = viewModel::load)
                is UiState.Empty -> Unit
                is UiState.Content, is UiState.Refreshing -> {
                    val items = if (state is UiState.Content) state.value else (state as UiState.Refreshing).stale
                    LazyColumn {
                        items(items, key = { it.id }) { list ->
                            ListChoice(list = list, busy = list.id in busy, onToggle = { viewModel.toggle(list) })
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        ListEditorDialog(
            initialName = "",
            initialDescription = "",
            isNew = true,
            onDismiss = { creating = false },
            onSave = { name, description ->
                creating = false
                viewModel.createWithTitle(name, description)
            },
        )
    }
}

@Composable
private fun ListChoice(list: ListSummaryResponse, busy: Boolean, onToggle: () -> Unit) {
    val isOn = list.containsTitle == true
    ListItem(
        supportingContent = {
            Text(pluralStringResource(R.plurals.lists_title_count, list.itemCount, list.itemCount))
        },
        leadingContent = { ListArtwork(posterUrls = list.posterUrls, name = list.name) },
        trailingContent = {
            when {
                busy -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                isOn -> Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        // A checkbox to TalkBack: "ticked" or "not ticked", and a tap toggles.
        modifier = Modifier.toggleable(value = isOn, enabled = !busy, role = Role.Checkbox, onValueChange = { onToggle() }),
        content = { Text(list.name) },
    )
}

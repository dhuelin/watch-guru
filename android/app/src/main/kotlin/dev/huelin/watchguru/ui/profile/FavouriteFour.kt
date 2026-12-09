package dev.huelin.watchguru.ui.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FavouriteTitleResponse
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.POSTER_ASPECT_RATIO
import dev.huelin.watchguru.ui.components.UiState

/**
 * Four poster slots on the profile: the titles the user says stand for their
 * taste. A filled slot opens its title; an empty one opens the editor.
 */
@Composable
fun FavouriteFourRow(
    favourites: List<FavouriteTitleResponse>,
    onOpenTitle: (Long) -> Unit,
    onEdit: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        repeat(MAX_FAVOURITES) { index ->
            val favourite = favourites.getOrNull(index)
            val slot = Modifier.weight(1f)
            if (favourite != null) {
                val openLabel = stringResource(R.string.social_feed_open_title)
                // Named by the title itself: without a poster, the tile shows
                // initials, which TalkBack would otherwise read out.
                Poster(
                    url = favourite.posterUrl,
                    title = favourite.title,
                    modifier = slot
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClickLabel = openLabel) { onOpenTitle(favourite.titleId) }
                        .clearAndSetSemantics {
                            contentDescription = favourite.title
                            role = Role.Button
                            onClick(label = openLabel) {
                                onOpenTitle(favourite.titleId)
                                true
                            }
                        },
                )
            } else {
                val label = stringResource(R.string.profile_favourites_add)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = slot
                        .aspectRatio(POSTER_ASPECT_RATIO)
                        .clip(RoundedCornerShape(8.dp))
                        .border(
                            BorderStroke(1.5.dp, MaterialTheme.colorScheme.outlineVariant),
                            RoundedCornerShape(8.dp),
                        )
                        .clickable(role = Role.Button, onClick = onEdit),
                ) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = label,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Picks, orders and removes the favourite four, from the titles in the
 * library: that is where somebody's favourites already are, and every one of
 * them is a title the server knows.
 *
 * Arrows rather than drag handles for the order: there are at most four rows,
 * and buttons work the same with TalkBack, switch access and a keyboard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavouritesEditorDialog(
    state: FavouritesEditorState,
    onToggle: (FavouriteChoice) -> Unit,
    onMove: (index: Int, by: Int) -> Unit,
    onRetry: () -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    onDismissError: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.profile_favourites)) },
                    navigationIcon = {
                        IconButton(onClick = onClose, enabled = !state.saving) {
                            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_cancel))
                        }
                    },
                    actions = {
                        if (state.saving) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.padding(end = 16.dp).width(24.dp),
                            )
                        } else {
                            TextButton(onClick = onSave) { Text(stringResource(R.string.action_save)) }
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
                item { EditorHeader(stringResource(R.string.favourites_yours)) }
                if (state.chosen.isEmpty()) {
                    item { EditorNote(stringResource(R.string.favourites_pick_hint)) }
                }
                itemsIndexed(state.chosen, key = { _, it -> "chosen-${it.id}" }) { index, choice ->
                    ChoiceRow(choice) {
                        IconButton(onClick = { onMove(index, -1) }, enabled = index > 0) {
                            Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.favourites_move_up, choice.title))
                        }
                        IconButton(onClick = { onMove(index, 1) }, enabled = index < state.chosen.lastIndex) {
                            Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.favourites_move_down, choice.title))
                        }
                        IconButton(onClick = { onToggle(choice) }) {
                            Icon(Icons.Outlined.RemoveCircleOutline, stringResource(R.string.favourites_remove, choice.title))
                        }
                    }
                }
                if (state.chosen.size > 1) {
                    item { EditorNote(stringResource(R.string.favourites_order_hint)) }
                }

                item { EditorHeader(stringResource(R.string.favourites_from_library)) }
                when (val library = state.library) {
                    is UiState.Content, is UiState.Refreshing -> {
                        val all = (library as? UiState.Content)?.value
                            ?: (library as UiState.Refreshing).stale
                        item {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = { Text(stringResource(R.string.favourites_search)) },
                                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                        if (state.chosen.size >= MAX_FAVOURITES) {
                            item { EditorNote(stringResource(R.string.favourites_full)) }
                        }
                        val needle = query.trim()
                        val shown = if (needle.isEmpty()) all else all.filter { it.title.contains(needle, ignoreCase = true) }
                        if (shown.isEmpty()) {
                            item { EditorNote(stringResource(R.string.favourites_no_match)) }
                        }
                        items(shown, key = { "library-${it.id}" }) { choice ->
                            LibraryChoiceRow(
                                choice = choice,
                                picked = state.chosen.any { it.id == choice.id },
                                full = state.chosen.size >= MAX_FAVOURITES,
                                onToggle = { onToggle(choice) },
                            )
                        }
                    }
                    UiState.Loading -> item {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    UiState.Empty -> item { EditorNote(stringResource(R.string.favourites_library_empty)) }
                    is UiState.Error -> item {
                        ErrorView(library.failure, onRetry = onRetry, modifier = Modifier.padding(24.dp))
                    }
                }
            }
        }
    }

    if (state.saveFailed) {
        AlertDialog(
            onDismissRequest = onDismissError,
            title = { Text(stringResource(R.string.favourites_save_failed_title)) },
            text = { Text(stringResource(R.string.favourites_save_failed_body)) },
            confirmButton = {
                TextButton(onClick = onDismissError) { Text(stringResource(R.string.action_ok)) }
            },
        )
    }
}

@Composable
private fun EditorHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun EditorNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun ChoiceRow(
    choice: FavouriteChoice,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Poster(
            url = choice.posterUrl,
            title = choice.title,
            modifier = Modifier.width(34.dp).clearAndSetSemantics { },
        )
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(choice.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            choice.year?.let {
                Text(
                    it.toString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

@Composable
private fun LibraryChoiceRow(choice: FavouriteChoice, picked: Boolean, full: Boolean, onToggle: () -> Unit) {
    val enabled = picked || !full
    ChoiceRow(
        choice = choice,
        modifier = Modifier
            .toggleable(value = picked, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() })
            .alpha(if (enabled) 1f else 0.5f),
    ) {
        Icon(
            if (picked) Icons.Outlined.CheckCircle else Icons.Outlined.AddCircleOutline,
            contentDescription = null,
            tint = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp),
        )
    }
}

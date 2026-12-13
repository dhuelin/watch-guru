package dev.huelin.watchguru.ui.lists

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.SharedListResponse
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.RowCard
import dev.huelin.watchguru.ui.components.RowCardList
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.UiState

/**
 * A list somebody shared by link (#295), read-only: their order, their notes
 * and whose it is. Opened from watchguru://lists/shared/{token}.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedListScreen(
    onBack: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    viewModel: SharedListViewModel = hiltViewModel(),
) {
    val state by viewModel.list.collectAsStateWithLifecycle()
    val list: SharedListResponse? = when (val s = state) {
        is UiState.Content -> s.value
        is UiState.Refreshing -> s.stale
        else -> null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        list?.name ?: stringResource(R.string.lists_shared_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        when (val s = state) {
            is UiState.Loading -> SkeletonList(modifier = Modifier.padding(padding))
            is UiState.Error -> ErrorView(s.failure, Modifier.padding(padding), onRetry = viewModel::refresh)
            is UiState.Empty -> Unit
            is UiState.Content, is UiState.Refreshing -> {
                val current = list ?: return@Scaffold
                SharedItems(current, Modifier.padding(padding), onOpenTitle)
            }
        }
    }
}

@Composable
private fun SharedItems(list: SharedListResponse, modifier: Modifier, onOpenTitle: (Long) -> Unit) {
    val owner = when {
        list.own -> stringResource(R.string.lists_your_list)
        list.ownerName != null && list.ownerHandle != null ->
            stringResource(R.string.lists_by_handle, list.ownerName!!, list.ownerHandle!!)
        list.ownerName != null -> stringResource(R.string.lists_by, list.ownerName!!)
        else -> null
    }
    if (list.items.isEmpty() && owner == null && list.description.isNullOrBlank()) {
        FullScreenMessage(
            icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
            message = stringResource(R.string.lists_no_titles),
            modifier = modifier,
        )
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = RowCardList.contentPadding,
        verticalArrangement = RowCardList.spacing,
    ) {
        if (owner != null) {
            item(key = "owner") {
                Text(
                    text = owner,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
        val description = list.description
        if (!description.isNullOrBlank()) {
            item(key = "description") {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
        items(list.items, key = { it.titleId }) { item ->
            RowCard(onClick = { onOpenTitle(item.titleId) }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Poster(url = item.posterUrl, title = item.title, modifier = Modifier.width(44.dp))
                    Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = kindAndYear(item),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        item.note?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
        item(key = "count") {
            Text(
                text = pluralStringResource(R.plurals.lists_title_count, list.items.size, list.items.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                textAlign = TextAlign.Center,
            )
        }
    }
}

package dev.huelin.watchguru.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.CollectionLayout
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.LayoutToggle
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.ProgressStrip
import dev.huelin.watchguru.ui.components.RowCard
import dev.huelin.watchguru.ui.components.RowCardList
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.navigation.TitleId
import dev.huelin.watchguru.ui.theme.style

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenTitle: (TitleId) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    // Posters unless rows were chosen: the shelf is the library's own look.
    val layout = viewModel.layout.collectAsStateWithLifecycle().value ?: CollectionLayout.GRID

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tab_library)) },
                actions = { LayoutToggle(layout = layout, onChange = viewModel::setLayout) },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = filter == null,
                    onClick = { viewModel.setFilter(null) },
                    label = { Text(stringResource(R.string.library_filter_all)) },
                )
                WatchlistControllerApi.StatusListWatchlist.entries.forEach { status ->
                    FilterChip(
                        selected = filter == status,
                        onClick = { viewModel.setFilter(status) },
                        label = { Text(stringResource(labelFor(status))) },
                    )
                }
            }

            val content = items.contentOrNull()
            when {
                content != null && layout == CollectionLayout.LIST -> LazyColumn(
                    // A readable width on a tablet, centred, rather than rows
                    // with a bar running across the whole screen.
                    modifier = Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 720.dp),
                    contentPadding = RowCardList.contentPadding,
                    verticalArrangement = RowCardList.spacing,
                ) {
                    items(content, key = { it.id }) { item ->
                        LibraryRow(item = item, onOpen = { onOpenTitle(TitleId(item.title.id)) })
                    }
                }

                // A shelf of posters: about three across on a phone, as many
                // as fit on a tablet. Posters are what people recognise a title by.
                content != null -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 96.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    gridItems(content, key = { it.id }) { item ->
                        LibraryPosterCell(item = item, onOpen = { onOpenTitle(TitleId(item.title.id)) })
                    }
                }

                items is UiState.Loading -> SkeletonList()

                items is UiState.Error -> ErrorView(
                    failure = (items as UiState.Error).failure,
                    onRetry = viewModel::refresh,
                )

                else -> FullScreenMessage(
                    icon = Icons.Outlined.VideoLibrary,
                    message = stringResource(R.string.empty_library),
                )
            }
        }
    }
}

/**
 * One title on the shelf: its poster with how far in along the bottom edge,
 * then its name and where it stands. One node for TalkBack.
 */
@Composable
private fun LibraryPosterCell(item: WatchlistItemResponse, onOpen: () -> Unit) {
    val style = item.status.style()
    val completed = item.status == WatchlistItemResponse.Status.COMPLETED

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onOpen)
            .semantics(mergeDescendants = true) {},
    ) {
        Box {
            Poster(url = item.title.posterUrl, title = item.title.primaryTitle, modifier = Modifier.fillMaxWidth())
            val progress = item.progress
            if (completed) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = Color(0xFF2FB36B),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(24.dp)
                        .background(Color.White, CircleShape),
                )
            }
            if (progress != null && progress.airedEpisodes > 0 && !completed) {
                ProgressStrip(
                    fraction = progress.watchedEpisodes.toFloat() / progress.airedEpisodes,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .clip(RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp)),
                )
            }
        }

        Text(
            text = item.title.primaryTitle,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )

        // Icon and label alongside the colour: status is never conveyed by
        // colour alone.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            Icon(
                imageVector = style.icon,
                contentDescription = null,
                tint = style.color,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(style.label),
                style = MaterialTheme.typography.labelSmall,
                color = style.color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp),
            )
        }

        // Null for films, which have no episode progress.
        item.progress?.takeIf { !completed }?.let { progress ->
            Text(
                text = stringResource(R.string.library_progress_short, progress.watchedEpisodes, progress.airedEpisodes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

/**
 * One title as a row: a small poster, then its name, where it stands and, for
 * a series, a bar of how far in. For scanning a long library by name, where a
 * shelf of posters makes you look at every cover.
 */
@Composable
private fun LibraryRow(item: WatchlistItemResponse, onOpen: () -> Unit) {
    val style = item.status.style()
    val completed = item.status == WatchlistItemResponse.Status.COMPLETED

    RowCard(onClick = onOpen) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Poster(url = item.title.posterUrl, title = item.title.primaryTitle, modifier = Modifier.width(56.dp))

            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = item.title.primaryTitle,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                // Icon and label alongside the colour: status is never
                // conveyed by colour alone.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    Icon(
                        imageVector = style.icon,
                        contentDescription = null,
                        tint = style.color,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(style.label),
                        style = MaterialTheme.typography.labelMedium,
                        color = style.color,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }

                // Null for films, which have no episode progress.
                item.progress?.takeIf { !completed && it.airedEpisodes > 0 }?.let { progress ->
                    LinearProgressIndicator(
                        progress = { progress.watchedEpisodes.toFloat() / progress.airedEpisodes },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            // The line under it says the same in words; a
                            // percentage on top of it is noise for TalkBack.
                            .clearAndSetSemantics {},
                    )
                    Text(
                        text = stringResource(R.string.library_progress_short, progress.watchedEpisodes, progress.airedEpisodes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            if (completed) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = Color(0xFF2FB36B),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

// The same strings the status badges use, so a chip and the rows it filters
// cannot name one status two ways -- and so the chips are translated at all.
@StringRes
private fun labelFor(status: WatchlistControllerApi.StatusListWatchlist): Int = when (status) {
    WatchlistControllerApi.StatusListWatchlist.WATCHLIST -> R.string.status_watchlist
    WatchlistControllerApi.StatusListWatchlist.WATCHING -> R.string.status_watching
    WatchlistControllerApi.StatusListWatchlist.COMPLETED -> R.string.status_completed
    WatchlistControllerApi.StatusListWatchlist.ON_HOLD -> R.string.status_on_hold
    WatchlistControllerApi.StatusListWatchlist.DROPPED -> R.string.status_dropped
}

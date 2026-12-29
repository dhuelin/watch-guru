package dev.huelin.watchguru.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.ShelfTitle
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.imports.BringHistoryDialog
import dev.huelin.watchguru.ui.navigation.TitleId

/**
 * Up Next with nothing in progress: the first screen after the taste setup
 * for many, so it leads on (#416). The Watchlist's series to start with one
 * tap, else a history to bring; and Search either way.
 *
 * @param top last month's wrap, which scrolls with the rest rather than share
 *   a fixed screen height with it, so that landscape and large text keep its
 *   Share button in reach.
 */
@Composable
fun EmptyUpNext(
    onOpenTitle: (TitleId) -> Unit,
    onOpenSearch: () -> Unit,
    onHistoryBrought: () -> Unit,
    top: (@Composable () -> Unit)?,
    viewModel: StartWatchingViewModel = hiltViewModel(),
) {
    val answer by viewModel.series.collectAsStateWithLifecycle()
    var bringingHistory by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(viewModel) {
        viewModel.load()
        onPauseOrDispose {}
    }
    if (bringingHistory) {
        BringHistoryDialog(
            onDismiss = {
                bringingHistory = false
                viewModel.load()
                onHistoryBrought()
            },
        )
    }

    // The skeleton of the load before stays until it is known what to offer:
    // a shelf that arrives late would push the buttons away under a finger.
    val series = answer ?: return SkeletonList(posterWidth = 64.dp)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            top?.invoke()
            Column(
                // Centred while it fits, scrolling once it does not.
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (top == null) Modifier.heightIn(min = height) else Modifier)
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.PlayCircle,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.empty_up_next),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(start = 32.dp, top = 16.dp, end = 32.dp)
                        // Said when it replaces the list, as in FullScreenMessage.
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (series.isNotEmpty()) {
                    ShelfTitle(
                        text = stringResource(R.string.start_from_watchlist),
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 32.dp, end = 16.dp),
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(series, key = { it.id }) { title ->
                            StartCard(title, onOpen = { onOpenTitle(TitleId(title.id)) })
                        }
                    }
                }
                FilledTonalButton(onClick = onOpenSearch, modifier = Modifier.padding(top = 24.dp)) {
                    Text(stringResource(R.string.action_find_something))
                }
                // For whoever has nothing here yet. With a Watchlist to start
                // from it would be one offer too many.
                if (series.isEmpty()) {
                    TextButton(onClick = { bringingHistory = true }) {
                        Text(stringResource(R.string.bring_history_title))
                    }
                }
            }
        }
    }
}

/** A poster and its name; TalkBack reads the name once. */
@Composable
private fun StartCard(title: TitleResponse, onOpen: () -> Unit) {
    Column(
        Modifier
            .width(112.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onOpen),
    ) {
        Poster(
            url = title.posterUrl,
            title = title.primaryTitle,
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
        Text(
            text = title.primaryTitle,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

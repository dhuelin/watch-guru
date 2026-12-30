package dev.huelin.watchguru.ui.social

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Recommend
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.ui.components.AskForMore
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.PeopleSkeleton
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.listEnd
import dev.huelin.watchguru.analytics.rememberUsageLog
import dev.huelin.watchguru.data.UsageEvent

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecommendationsScreen(
    onBack: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    onOpenUser: (String) -> Unit,
    viewModel: RecommendationsViewModel = hiltViewModel(),
) {
    val count = rememberUsageLog()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val end by viewModel.end.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val reported by viewModel.reported.collectAsStateWithLifecycle()
    val wanted by viewModel.wanted.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var reporting by rememberSaveable { mutableStateOf<Long?>(null) }

    val failureText = failure?.let { socialFailureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            viewModel.dismissFailure()
        }
    }
    val reportedText = stringResource(R.string.social_reported)
    LaunchedEffect(reported) {
        if (reported) {
            snackbar.showSnackbar(reportedText)
            viewModel.dismissReported()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.social_recommendations)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize()
        PullToRefresh(
            busy = items is UiState.Loading || refreshing,
            onRefresh = viewModel::load,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            when (val state = items) {
                is UiState.Loading -> PeopleSkeleton(modifier)
                is UiState.Error -> PullScrollable {
                    SocialErrorView(state.failure, onRetry = viewModel::load, modifier = modifier)
                }
                is UiState.Content -> LazyColumn(modifier) {
                    itemsIndexed(state.value, key = { _, item -> item.id }) { index, item ->
                        AskForMore(index, state.value.size, canAsk = end == ListEnd.MORE && !refreshing, onMore = viewModel::loadMore)
                        RecommendationRow(
                            item = item,
                            onOpenTitle = {
                                count(UsageEvent.recommendationOpened(UsageEvent.RecommendationSource.FRIEND))
                                onOpenTitle(item.titleId)
                            },
                            onOpenPerson = { onOpenUser(item.handle) },
                            onDismiss = { viewModel.dismiss(item) },
                            onReport = { reporting = item.id },
                            want = libraryState(item, wanted[item.titleId]),
                            canAdd = canAdd(item),
                            onAdd = { viewModel.addToWatchlist(item) },
                        )
                    }
                    listEnd(end, onRetry = viewModel::retryMore)
                }
                else -> PullScrollable {
                    FullScreenMessage(
                        icon = Icons.Outlined.Recommend,
                        message = stringResource(R.string.social_recommendations_empty),
                        modifier = modifier,
                    )
                }
            }
        }
    }

    val target = (items as? UiState.Content)?.value?.firstOrNull { it.id == reporting }
    if (target != null) {
        ReportDialog(
            name = target.name,
            onSend = { reason, note -> viewModel.report(target, reason, note) },
            onDismiss = { reporting = null },
        )
    }
}

/**
 * Who recommended what, with their note. The row opens the title; the avatar
 * opens the person; the menu dismisses or reports.
 */
@Composable
private fun RecommendationRow(
    item: RecommendationResponse,
    onOpenTitle: () -> Unit,
    onOpenPerson: () -> Unit,
    onDismiss: () -> Unit,
    onReport: () -> Unit,
    want: WantState? = null,
    canAdd: Boolean = false,
    onAdd: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    val profileLabel = stringResource(R.string.social_feed_open_profile, item.name)
    val title = item.year?.let { "${item.title} ($it)" } ?: item.title
    val time = DateUtils.getRelativeTimeSpanString(
        item.createdAt.toInstant().toEpochMilli(),
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
    ).toString()
    val openLabel = stringResource(R.string.social_feed_open_title)
    ListItem(
        supportingContent = {
            Column {
                item.note?.let {
                    Text(
                        text = stringResource(R.string.social_recommendation_note, it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(time, maxLines = 1)
                // Its own control, so adding never opens the title.
                when (want) {
                    WantState.ADDED -> DoneLine(stringResource(R.string.social_feed_want_added))
                    WantState.ALREADY_IN_LIBRARY -> DoneLine(stringResource(R.string.social_feed_want_already))
                    WantState.ADDING -> Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    }
                    null -> if (canAdd) {
                        TextButton(onClick = onAdd, contentPadding = PaddingValues(horizontal = 0.dp)) {
                            Icon(Icons.Outlined.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.social_feed_want), modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        },
        leadingContent = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClickLabel = profileLabel, role = Role.Button, onClick = onOpenPerson)
                    .semantics { contentDescription = profileLabel },
            ) { Avatar(name = item.name, handle = item.handle) }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Poster(url = item.posterUrl, title = item.title, modifier = Modifier.width(40.dp))
                MoreMenu(menu = menu, onOpen = { menu = true }, onClose = { menu = false }, onDismiss = onDismiss, onReport = onReport)
            }
        },
        onClick = onOpenTitle,
        modifier = Modifier.semantics {
            // The ListItem's own click has no label or role; these merge into it.
            role = Role.Button
            onClick(label = openLabel, action = null)
        },
        content = {
            Text(stringResource(R.string.social_recommended_by, item.name, title), maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
    )
}

@Composable
private fun MoreMenu(menu: Boolean, onOpen: () -> Unit, onClose: () -> Unit, onDismiss: () -> Unit, onReport: () -> Unit) {
    Box {
        IconButton(onClick = onOpen) {
            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.social_more))
        }
        DropdownMenu(expanded = menu, onDismissRequest = onClose) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.social_recommendation_dismiss)) },
                onClick = { onClose(); onDismiss() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.social_report)) },
                onClick = { onClose(); onReport() },
            )
        }
    }
}

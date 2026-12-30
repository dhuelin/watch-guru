package dev.huelin.watchguru.ui.social

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.LikeActivityResponse
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.ui.components.AskForMore
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.PeopleSkeleton
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.components.listEnd

/** Who liked what the caller watched, newest first (#186). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LikesScreen(
    onBack: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    onOpenUser: (String) -> Unit,
    viewModel: LikesViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val end by viewModel.end.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.social_likes)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        PullToRefresh(state = items, onRefresh = viewModel::load, modifier = modifier) {
            val shown = items.contentOrNull()
            when {
                shown != null -> LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(shown, key = { _, item -> "${item.viewingId}/${item.person.handle}" }) { index, item ->
                        AskForMore(index, shown.size, canAsk = items is UiState.Content && end == ListEnd.MORE, onMore = viewModel::loadMore)
                        LikeRow(
                            item = item,
                            onOpenTitle = { onOpenTitle(item.titleId) },
                            onOpenPerson = { onOpenUser(item.person.handle) },
                        )
                    }
                    listEnd(end, onRetry = viewModel::retryMore)
                }
                items is UiState.Loading ->
                    PeopleSkeleton()
                else -> PullScrollable {
                    val state = items
                    if (state is UiState.Error) {
                        SocialErrorView(state.failure, onRetry = viewModel::load, modifier = Modifier.fillMaxSize())
                    } else {
                        FullScreenMessage(
                            icon = Icons.Outlined.FavoriteBorder,
                            message = stringResource(R.string.social_likes_empty),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

/** One like: who, on what, when. The row opens the title; the avatar opens the person. */
@Composable
private fun LikeRow(item: LikeActivityResponse, onOpenTitle: () -> Unit, onOpenPerson: () -> Unit) {
    val profileLabel = stringResource(R.string.social_feed_open_profile, item.person.name)
    val time = DateUtils.getRelativeTimeSpanString(
        item.likedAt.toInstant().toEpochMilli(),
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
    ).toString()
    val episode = item.episodeCode?.let { code -> listOfNotNull(EpisodePlace.short(code, LocalResources.current), item.episodeName).joinToString(" · ") }
    // Read short, heard in full (#381).
    val heard = item.episodeCode?.let { code -> listOfNotNull(EpisodePlace.spoken(code, LocalResources.current), item.episodeName).joinToString(" · ") }
    ListItem(
        supportingContent = {
            Column {
                episode?.let {
                    Text(
                        it,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = heard ?: it },
                    )
                }
                Text(time, maxLines = 1)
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
            ) { Avatar(name = item.person.name, handle = item.person.handle) }
        },
        trailingContent = { Poster(url = item.posterUrl, title = item.title, modifier = Modifier.width(40.dp)) },
        modifier = Modifier.clickable(
            onClickLabel = stringResource(R.string.social_feed_open_title),
            role = Role.Button,
            onClick = onOpenTitle,
        ),
    ) {
        Text(stringResource(R.string.social_liked, item.person.name, item.title), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Who liked one of the caller's own viewings (#186). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LikersScreen(
    onBack: () -> Unit,
    onOpenUser: (String) -> Unit,
    viewModel: LikersViewModel = hiltViewModel(),
) {
    val people by viewModel.people.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.social_liked_by)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (val state = people) {
            is UiState.Loading -> PeopleSkeleton(modifier)
            is UiState.Error -> SocialErrorView(state.failure, onRetry = viewModel::load, modifier = modifier)
            is UiState.Content -> LazyColumn(modifier) {
                items(state.value, key = { it.handle }) { user ->
                    PersonRow(user = user, onClick = { onOpenUser(user.handle) })
                }
            }
            else -> FullScreenMessage(
                icon = Icons.Outlined.FavoriteBorder,
                message = stringResource(R.string.social_likers_empty),
                modifier = modifier,
            )
        }
    }
}

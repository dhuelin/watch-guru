package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FollowState
import dev.huelin.watchguru.ui.components.AskForMore
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.PeopleSkeleton
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.listEnd

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleListScreen(
    onBack: () -> Unit,
    onOpenUser: (String) -> Unit,
    viewModel: PeopleListViewModel = hiltViewModel(),
) {
    val people by viewModel.people.collectAsStateWithLifecycle()
    val end by viewModel.end.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val accepted by viewModel.accepted.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val kind = viewModel.kind

    val failureText = failure?.let { socialFailureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbarHostState.showSnackbar(failureText)
            viewModel.dismissFailure()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when (kind) {
                                PeopleList.FOLLOWERS -> R.string.social_followers
                                PeopleList.FOLLOWING -> R.string.social_following
                                PeopleList.REQUESTS -> R.string.social_requests
                                PeopleList.BLOCKED -> R.string.social_blocked
                            },
                        ),
                    )
                },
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
            busy = people is UiState.Loading || refreshing,
            onRefresh = viewModel::load,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            when (val state = people) {
                is UiState.Loading -> PeopleSkeleton(modifier)
                is UiState.Error -> PullScrollable {
                    SocialErrorView(state.failure, onRetry = viewModel::load, modifier = modifier)
                }
                is UiState.Empty -> PullScrollable {
                    FullScreenMessage(
                        icon = when (kind) {
                            PeopleList.REQUESTS -> Icons.Outlined.PersonAddAlt
                            PeopleList.BLOCKED -> Icons.Outlined.Block
                            else -> Icons.Outlined.Groups
                        },
                        message = stringResource(
                            when (kind) {
                                PeopleList.FOLLOWERS -> R.string.social_followers_empty
                                PeopleList.FOLLOWING -> R.string.social_following_empty
                                PeopleList.REQUESTS -> R.string.social_requests_empty
                                PeopleList.BLOCKED -> R.string.social_blocked_empty
                            },
                        ),
                        modifier = modifier,
                    )
                }
                is UiState.Content -> LazyColumn(modifier) {
                    itemsIndexed(state.value, key = { _, user -> user.handle }) { index, user ->
                        AskForMore(index, state.value.size, canAsk = end == ListEnd.MORE && !refreshing, onMore = viewModel::loadMore)
                        val busy = user.handle in pending
                        PersonRow(
                            user = user,
                            // A blocked account's profile is not open to the
                            // person who blocked it either; the row is for
                            // unblocking.
                            onClick = if (kind == PeopleList.BLOCKED) null else { { onOpenUser(user.handle) } },
                            trailing = when {
                                kind == PeopleList.REQUESTS && user.handle in accepted -> {
                                    {
                                        when (user.followState) {
                                            FollowState.NONE -> Button(
                                                onClick = { viewModel.followBack(user.handle) },
                                                enabled = !busy,
                                            ) { Text(stringResource(R.string.social_follow_back)) }
                                            FollowState.REQUESTED -> Text(
                                                stringResource(R.string.social_requested),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            FollowState.FOLLOWING -> Text(
                                                stringResource(R.string.social_following_state),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            FollowState.unknown_default_open_api -> Unit
                                        }
                                    }
                                }
                                kind == PeopleList.REQUESTS -> {
                                    {
                                        Row {
                                            OutlinedButton(onClick = { viewModel.decline(user.handle) }, enabled = !busy) {
                                                Text(stringResource(R.string.social_decline))
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Button(onClick = { viewModel.accept(user.handle) }, enabled = !busy) {
                                                Text(stringResource(R.string.social_accept))
                                            }
                                        }
                                    }
                                }
                                kind == PeopleList.BLOCKED -> {
                                    {
                                        OutlinedButton(onClick = { viewModel.unblock(user.handle) }, enabled = !busy) {
                                            Text(stringResource(R.string.social_unblock))
                                        }
                                    }
                                }
                                else -> null
                            },
                        )
                    }
                    listEnd(end, onRetry = viewModel::retryMore)
                }
                else -> Unit
            }
        }
    }
}

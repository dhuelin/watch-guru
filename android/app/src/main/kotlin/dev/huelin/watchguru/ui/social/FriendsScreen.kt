package dev.huelin.watchguru.ui.social

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.api.models.OwnSocialProfileResponse
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.api.models.Visibility
import dev.huelin.watchguru.ui.components.AskForMore
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.PeopleSkeleton
import dev.huelin.watchguru.ui.components.ProfileSkeleton
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.components.leavingTopBar
import dev.huelin.watchguru.ui.components.listEnd

/**
 * The Friends tab.
 *
 * Before a profile exists it is an invitation and nothing else: no search box,
 * no lists, because none of them work without one and an empty search that
 * says "make a profile first" is a worse first impression than saying so up
 * front.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendsScreen(
    onEditProfile: () -> Unit,
    onOpenUser: (String) -> Unit,
    onOpenFollowers: (String) -> Unit,
    onOpenFollowing: (String) -> Unit,
    onOpenRequests: () -> Unit,
    onOpenBlocked: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    onOpenRecommendations: () -> Unit,
    onOpenLikes: () -> Unit,
    onOpenQuizzes: () -> Unit,
    viewModel: FriendsViewModel = hiltViewModel(),
) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val loadsInFlight by viewModel.loadsInFlight.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val feed by viewModel.feed.collectAsStateWithLifecycle()
    val feedMore by viewModel.feedMore.collectAsStateWithLifecycle()
    val feedReloading by viewModel.feedReloading.collectAsStateWithLifecycle()
    val newestRecommendation by viewModel.newestRecommendation.collectAsStateWithLifecycle()
    val wanted by viewModel.wanted.collectAsStateWithLifecycle()
    val likes by viewModel.likes.collectAsStateWithLifecycle()
    val leaving by viewModel.leaving.collectAsStateWithLifecycle()
    val actionFailure by viewModel.actionFailure.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }
    var confirmingLeave by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val uriHandler = LocalUriHandler.current

    ReloadOnReturn(viewModel::returned)

    val failureText = actionFailure?.let { socialFailureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbarHostState.showSnackbar(failureText)
            viewModel.dismissFailure()
        }
    }

    val current = status.contentOrNull()
    val own = current?.profile
    val context = LocalContext.current

    val bar = leavingTopBar(
        showing = listOf(own == null, current?.enabled, status is UiState.Error, query.isNotBlank()),
    )
    Scaffold(
        modifier = Modifier.nestedScroll(bar.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = bar,
                title = { Text(stringResource(R.string.tab_friends)) },
                actions = {
                    if (own != null && current != null && current.enabled) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.social_more))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_edit_profile)) },
                                    onClick = { menuOpen = false; onEditProfile() },
                                )
                                if (own.webProfile == true && !own.hidden) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.social_share_profile)) },
                                        onClick = { menuOpen = false; shareWebProfile(context, own.handle) },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_invite)) },
                                    onClick = { menuOpen = false; shareInvite(context, own) },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_blocked)) },
                                    onClick = { menuOpen = false; onOpenBlocked() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_guidelines)) },
                                    onClick = { menuOpen = false; uriHandler.openUri(current.guidelinesUrl) },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(R.string.social_leave),
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    enabled = !leaving,
                                    onClick = { menuOpen = false; confirmingLeave = true },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (val state = status) {
            is UiState.Loading -> ProfileSkeleton(modifier)
            is UiState.Error -> ErrorView(failure = state.failure, onRetry = viewModel::load, modifier = modifier)
            else -> when {
                current == null -> Unit
                !current.enabled -> FullScreenMessage(
                    icon = Icons.Outlined.Groups,
                    message = stringResource(R.string.social_unavailable),
                    modifier = modifier,
                )
                own == null -> Intro(current, onCreate = onEditProfile, onOpenQuizzes = onOpenQuizzes, modifier = modifier)
                // Pull to refresh over the profile and feed only (#334): the other
                // states are short and have their own way forward.
                else -> PullToRefresh(
                    busy = loadsInFlight > 0,
                    // While searching, a pull asks the search again, as on iOS.
                    onRefresh = { if (query.isNotBlank()) viewModel.retrySearch() else viewModel.load() },
                    modifier = modifier,
                ) {
                    ProfileAndSearch(
                        own = own,
                        query = query,
                        onQuery = viewModel::setQuery,
                        results = results,
                        onRetrySearch = viewModel::retrySearch,
                        feed = feed,
                        feedMore = feedMore,
                        feedReloading = feedReloading,
                        onMoreFeed = viewModel::loadMoreFeed,
                        onRetryMoreFeed = viewModel::retryMoreFeed,
                        onRetryFeed = viewModel::retryFeed,
                        newestRecommendation = newestRecommendation,
                        wanted = wanted,
                        onWantToWatch = viewModel::wantToWatch,
                        likes = likes,
                        onToggleLike = viewModel::toggleLike,
                        onOpenTitle = onOpenTitle,
                        onEditProfile = onEditProfile,
                        onOpenUser = onOpenUser,
                        onOpenFollowers = { onOpenFollowers(own.handle) },
                        onOpenFollowing = { onOpenFollowing(own.handle) },
                        onOpenRequests = onOpenRequests,
                        onOpenRecommendations = onOpenRecommendations,
                        onOpenLikes = onOpenLikes,
                        onOpenQuizzes = onOpenQuizzes,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    if (confirmingLeave) {
        AlertDialog(
            onDismissRequest = { confirmingLeave = false },
            title = { Text(stringResource(R.string.social_leave_title)) },
            text = { Text(stringResource(R.string.social_leave_message)) },
            confirmButton = {
                TextButton(onClick = { confirmingLeave = false; viewModel.leave() }) {
                    Text(stringResource(R.string.social_leave_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingLeave = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun Intro(status: SocialStatusResponse, onCreate: () -> Unit, onOpenQuizzes: () -> Unit, modifier: Modifier) {
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Groups,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        // A moderator has barred this account from Friends: saying so beats an
        // invite whose button can only fail.
        val banned = status.banned == true
        Text(
            text = stringResource(if (banned) R.string.social_banned_title else R.string.social_intro_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp).semantics { heading() },
        )
        Text(
            text = stringResource(if (banned) R.string.social_banned_body else R.string.social_intro_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (!banned) {
            Button(onClick = onCreate, modifier = Modifier.padding(top = 24.dp)) {
                Icon(Icons.Outlined.PersonAddAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.social_create_profile))
            }
            val context = LocalContext.current
            TextButton(onClick = { shareInvite(context, null) }, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(R.string.social_invite))
            }
        }
        TextButton(onClick = { uriHandler.openUri(status.guidelinesUrl) }) {
            Text(stringResource(R.string.social_guidelines))
        }
        // Watch Guru's own quizzes need no profile.
        OutlinedButton(onClick = onOpenQuizzes, modifier = Modifier.padding(top = 16.dp)) {
            Icon(Icons.Outlined.Quiz, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.social_quizzes_take))
        }
    }
}

@Composable
private fun ProfileAndSearch(
    own: OwnSocialProfileResponse,
    query: String,
    onQuery: (String) -> Unit,
    results: UiState<List<SocialUserResponse>>,
    onRetrySearch: () -> Unit,
    feed: UiState<List<FeedItemResponse>>,
    feedMore: ListEnd,
    feedReloading: Boolean,
    onMoreFeed: () -> Unit,
    onRetryMoreFeed: () -> Unit,
    onRetryFeed: () -> Unit,
    newestRecommendation: RecommendationResponse?,
    wanted: Map<Long, WantState>,
    onWantToWatch: (Long) -> Unit,
    likes: Map<Long, Likes>,
    onToggleLike: (FeedItemResponse) -> Unit,
    onOpenTitle: (Long) -> Unit,
    onEditProfile: () -> Unit,
    onOpenUser: (String) -> Unit,
    onOpenFollowers: () -> Unit,
    onOpenFollowing: () -> Unit,
    onOpenRequests: () -> Unit,
    onOpenRecommendations: () -> Unit,
    onOpenLikes: () -> Unit,
    onOpenQuizzes: () -> Unit,
    modifier: Modifier,
) {
    // While a search is typed, only the search and what it found (#299): the
    // profile, requests and quizzes above the field pushed the results away.
    val searching = query.isNotBlank()
    val listState = rememberLazyListState()
    // Back leaves the search first, as Material search does.
    BackHandler(enabled = query.isNotEmpty()) { onQuery("") }
    // The profile comes back above the field, so show it rather than leave it
    // scrolled off the top.
    // Only when a search ends: not on first showing, nor on coming back to
    // the feed, where the saved position must stay.
    var wasSearching by rememberSaveable { mutableStateOf(searching) }
    LaunchedEffect(searching) {
        if (wasSearching && !searching) listState.scrollToItem(0)
        wasSearching = searching
    }
    LazyColumn(modifier = modifier, state = listState) {
        if (!searching) profileItems(
            own = own,
            onEditProfile = onEditProfile,
            onOpenFollowers = onOpenFollowers,
            onOpenFollowing = onOpenFollowing,
            onOpenRequests = onOpenRequests,
            onOpenRecommendations = onOpenRecommendations,
            onOpenLikes = onOpenLikes,
            onOpenQuizzes = onOpenQuizzes,
        )
        item(key = "search") {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text(stringResource(R.string.social_search_hint)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQuery("") }) {
                            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_clear_search))
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Search,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        when {
            // Nothing typed: what the people one follows have been watching.
            !searching -> if (!own.hidden && own.guidelinesAccepted) {
                feedItems(
                    own = own,
                    feed = feed,
                    more = feedMore,
                    reloading = feedReloading,
                    onMore = onMoreFeed,
                    onRetryMore = onRetryMoreFeed,
                    onRetry = onRetryFeed,
                    recommendation = newestRecommendation,
                    wanted = wanted,
                    onWantToWatch = onWantToWatch,
                    likes = likes,
                    onToggleLike = onToggleLike,
                    onOpenRecommendations = onOpenRecommendations,
                    onOpenTitle = onOpenTitle,
                    onOpenUser = onOpenUser,
                    onEditProfile = onEditProfile,
                )
            }
            // Typed, but too short to search yet or still waiting out the
            // pause: say what the search finds rather than show the feed.
            results is UiState.Empty -> item(key = "search-hint") {
                Hint(stringResource(R.string.social_search_prompt))
            }
            results is UiState.Loading -> item(key = "loading") {
                PeopleSkeleton(rows = 3)
            }
            results is UiState.Error -> item(key = "error") {
                SocialErrorView(failure = results.failure, onRetry = onRetrySearch, verticalArrangement = Arrangement.Top)
            }
            else -> {
                val people = results.contentOrNull().orEmpty()
                if (people.isEmpty()) {
                    item(key = "none") { Hint(stringResource(R.string.social_search_empty)) }
                } else {
                    items(people, key = { it.handle }) { user ->
                        PersonRow(user = user, onClick = { onOpenUser(user.handle) })
                    }
                }
            }
        }
    }
}

/** The own profile, requests, recommendations and quizzes above the search. */
private fun LazyListScope.profileItems(
    own: OwnSocialProfileResponse,
    onEditProfile: () -> Unit,
    onOpenFollowers: () -> Unit,
    onOpenFollowing: () -> Unit,
    onOpenRequests: () -> Unit,
    onOpenRecommendations: () -> Unit,
    onOpenLikes: () -> Unit,
    onOpenQuizzes: () -> Unit,
) {
    item(key = "header") {
        OwnHeader(own, onOpenFollowers = onOpenFollowers, onOpenFollowing = onOpenFollowing)
    }
    if (own.hidden) {
        item(key = "hidden") { Notice(stringResource(R.string.social_hidden_notice)) }
    }
    if (!own.guidelinesAccepted) {
        item(key = "guidelines") {
            Notice(
                text = stringResource(R.string.social_guidelines_updated),
                action = stringResource(R.string.social_review),
                onAction = onEditProfile,
            )
        }
    }
    // Shown whenever there could be requests, so where to find them is
    // learnt before the first one arrives.
    if (own.pendingRequests > 0 || own.visibility == Visibility.APPROVED) {
        item(key = "requests") {
            ListItem(
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (own.pendingRequests > 0) {
                            Badge { Text(own.pendingRequests.toString()) }
                            Spacer(Modifier.width(8.dp))
                        }
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                    }
                },
                onClick = onOpenRequests,
                content = { Text(stringResource(R.string.social_requests)) },
            )
        }
    }
    // Always there once one may use Friends: recommendations come from
    // the people one follows, and this is where they will be.
    if (own.guidelinesAccepted) {
        item(key = "recommendations") {
            val unseen = own.unseenRecommendations
            val unseenText = if (unseen > 0) {
                pluralStringResource(R.plurals.social_recommendations_unseen, unseen, unseen)
            } else {
                null
            }
            val recommendationsLabel = stringResource(R.string.social_recommendations_open)
            ListItem(
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (unseen > 0) {
                            Badge { Text(unseen.toString()) }
                            Spacer(Modifier.width(8.dp))
                        }
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                    }
                },
                onClick = onOpenRecommendations,
                modifier = Modifier.semantics {
                    // The ListItem's own click has no label or role; these merge into it.
                    role = Role.Button
                    onClick(label = recommendationsLabel, action = null)
                    if (unseenText != null) stateDescription = unseenText
                },
                content = { Text(stringResource(R.string.social_recommendations)) },
            )
        }
    }
    // Who liked what you watched (#186).
    if (own.guidelinesAccepted) {
        item(key = "likes") {
            val unseen = own.unseenLikes ?: 0
            val unseenText = if (unseen > 0) pluralStringResource(R.plurals.social_likes_unseen, unseen, unseen) else null
            ListItem(
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (unseen > 0) {
                            Badge { Text(unseen.toString()) }
                            Spacer(Modifier.width(8.dp))
                        }
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                    }
                },
                modifier = Modifier
                    .clickable(
                        onClickLabel = stringResource(R.string.social_likes_open),
                        role = Role.Button,
                        onClick = onOpenLikes,
                    )
                    .semantics { if (unseenText != null) stateDescription = unseenText },
            ) { Text(stringResource(R.string.social_likes)) }
        }
    }
    item(key = "quizzes") {
        val quizzesLabel = stringResource(R.string.social_quizzes_open)
        ListItem(
            supportingContent = { Text(stringResource(R.string.social_quizzes_subtitle)) },
            leadingContent = { Icon(Icons.Outlined.Quiz, contentDescription = null) },
            trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null) },
            onClick = onOpenQuizzes,
            modifier = Modifier.semantics {
                // The ListItem's own click has no label or role; these merge into it.
                role = Role.Button
                onClick(label = quizzesLabel, action = null)
            },
            content = { Text(stringResource(R.string.social_quizzes)) },
        )
    }
}

private fun LazyListScope.feedItems(
    own: OwnSocialProfileResponse,
    feed: UiState<List<FeedItemResponse>>,
    more: ListEnd,
    reloading: Boolean,
    onMore: () -> Unit,
    onRetryMore: () -> Unit,
    onRetry: () -> Unit,
    recommendation: RecommendationResponse?,
    wanted: Map<Long, WantState>,
    onWantToWatch: (Long) -> Unit,
    likes: Map<Long, Likes>,
    onToggleLike: (FeedItemResponse) -> Unit,
    onOpenRecommendations: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    onOpenUser: (String) -> Unit,
    onEditProfile: () -> Unit,
) {
    item(key = "feed-heading") {
        Text(
            text = stringResource(R.string.social_feed_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
                .semantics { heading() },
        )
    }
    when (feed) {
        is UiState.Content -> {
            item(key = "feed-people") { RecentPeopleRail(feed.value, onOpenPerson = onOpenUser) }
            if (recommendation != null) {
                item(key = "feed-recommendation") {
                    RecommendationCard(
                        item = recommendation,
                        onOpenTitle = onOpenTitle,
                        onSeeAll = onOpenRecommendations,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                    )
                }
            }
            itemsIndexed(
                feed.value,
                key = { index, it -> "feed-$index-${it.id}" },
            ) { index, entry ->
                AskForMore(index, feed.value.size, canAsk = more == ListEnd.MORE && !reloading, onMore = onMore)
                FeedCard(
                    item = entry,
                    want = wanted[entry.titleId],
                    likes = likes[entry.id] ?: Likes(entry.likes, entry.liked),
                    onOpenTitle = onOpenTitle,
                    onOpenPerson = onOpenUser,
                    onWantToWatch = onWantToWatch,
                    onToggleLike = { onToggleLike(entry) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                )
            }
            listEnd(more, onRetry = onRetryMore)
        }
        is UiState.Error -> item(key = "feed-error") {
            SocialErrorView(failure = feed.failure, onRetry = onRetry, verticalArrangement = Arrangement.Top)
        }
        is UiState.Loading -> item(key = "feed-loading") {
            SkeletonList(rows = 4)
        }
        else -> item(key = "feed-empty") {
            Column {
                Hint(stringResource(R.string.social_feed_empty))
                // Says how to join in, once, to someone who has not.
                if (!own.shareWatching) {
                    TextButton(onClick = onEditProfile, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(stringResource(R.string.social_feed_share_yours))
                    }
                }
                val context = LocalContext.current
                TextButton(onClick = { shareInvite(context, own) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(stringResource(R.string.social_invite))
                }
            }
        }
    }
    item(key = "search-prompt") { Hint(stringResource(R.string.social_search_prompt)) }
}

@Composable
private fun OwnHeader(own: OwnSocialProfileResponse, onOpenFollowers: () -> Unit, onOpenFollowing: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Avatar(own.name, own.handle, size = 64.dp)
        Column(modifier = Modifier.padding(start = 16.dp).weight(1f)) {
            Text(own.name, style = MaterialTheme.typography.titleLarge)
            Text(
                text = stringResource(R.string.social_handle, own.handle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(visibilityLabel(own.visibility)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Count(own.followers, stringResource(R.string.social_followers), onOpenFollowers, Modifier.weight(1f))
        Count(own.following, stringResource(R.string.social_following), onOpenFollowing, Modifier.weight(1f))
    }
}

/** A number over its label, as one tap target and one spoken phrase. */
@Composable
internal fun Count(value: Int, label: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    // Read as one phrase, "12 Followers", like the clickable one.
                    Modifier.semantics(mergeDescendants = true) {}
                },
            )
            .padding(vertical = 8.dp),
    ) {
        Text(value.toString(), style = MaterialTheme.typography.titleLarge)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Notice(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (action != null && onAction != null) {
                TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End)) { Text(action) }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(24.dp),
    )
}

internal fun visibilityLabel(visibility: Visibility): Int = when (visibility) {
    Visibility.ONLY_ME -> R.string.social_visibility_only_me
    Visibility.APPROVED -> R.string.social_visibility_approved
    Visibility.EVERYONE -> R.string.social_visibility_everyone
    Visibility.unknown_default_open_api -> R.string.needs_update
}

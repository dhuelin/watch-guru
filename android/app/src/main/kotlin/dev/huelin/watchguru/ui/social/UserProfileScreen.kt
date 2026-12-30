package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.api.models.FollowState
import dev.huelin.watchguru.api.models.ReportReason
import dev.huelin.watchguru.api.models.SocialProfileResponse
import dev.huelin.watchguru.data.SocialCodes
import dev.huelin.watchguru.data.socialCode
import dev.huelin.watchguru.ui.components.ConfirmDialog
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.ProfileSkeleton
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.UiState

/** What the confirmation dialog on screen is asking about, if any. */
private enum class Confirm { UNFOLLOW, CANCEL_REQUEST, REMOVE_FOLLOWER, BLOCK, REPORT, ALSO_REPORT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserProfileScreen(
    onBack: () -> Unit,
    onEditOwn: () -> Unit,
    onOpenFollowers: (String) -> Unit,
    onOpenFollowing: (String) -> Unit,
    onOpenTitle: (Long) -> Unit,
    /** Who liked one of the caller's own viewings (#186); only on their own profile. */
    onOpenLikers: ((Long) -> Unit)? = null,
    viewModel: UserProfileViewModel = hiltViewModel(),
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val watching by viewModel.watching.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val banned by viewModel.banned.collectAsStateWithLifecycle()
    val event by viewModel.event.collectAsStateWithLifecycle()
    ReloadOnReturn(viewModel::returned)
    var menuOpen by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf<Confirm?>(null) }
    // Blocked from this screen: it closes once the offer to report as well
    // is answered, or after the report's thanks.
    var blocked by rememberSaveable { mutableStateOf(false) }
    var closeNow by remember { mutableStateOf(false) }
    LaunchedEffect(closeNow) { if (closeNow) onBack() }
    val snackbarHostState = remember { SnackbarHostState() }

    val loaded = (profile as? UiState.Content)?.value

    val message = when (val e = event) {
        is UserProfileViewModel.Event.Failed -> socialFailureMessage(e.failure)
        UserProfileViewModel.Event.Reported -> stringResource(R.string.social_reported)
        is UserProfileViewModel.Event.Blocked -> null
        null -> null
    }
    val blockLabel = stringResource(R.string.social_block)
    LaunchedEffect(event) {
        when (event) {
            is UserProfileViewModel.Event.Blocked -> {
                val offer = (event as UserProfileViewModel.Event.Blocked).offerReport
                viewModel.consumeEvent()
                if (offer) {
                    blocked = true
                    confirm = Confirm.ALSO_REPORT
                } else {
                    onBack()
                }
            }
            null -> Unit
            UserProfileViewModel.Event.Reported -> if (blocked) {
                viewModel.consumeEvent()
                snackbarHostState.showSnackbar(message.orEmpty())
                onBack()
            } else {
                // Reported, and still able to reach the caller: offer the
                // one step that stops it now, the way Instagram does.
                val result = snackbarHostState.showSnackbar(
                    message = message.orEmpty(),
                    actionLabel = blockLabel,
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
                viewModel.consumeEvent()
                if (result == SnackbarResult.ActionPerformed) viewModel.block(offerReport = false)
            }
            else -> {
                message?.let { snackbarHostState.showSnackbar(it) }
                viewModel.consumeEvent()
                // A report after a block that failed: the profile is still not theirs to see.
                if (blocked) onBack()
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.social_handle, viewModel.handle)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (loaded != null && !loaded.isYou) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.social_more))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (loaded.followsYou) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.social_remove_follower)) },
                                        onClick = { menuOpen = false; confirm = Confirm.REMOVE_FOLLOWER },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_block)) },
                                    onClick = { menuOpen = false; confirm = Confirm.BLOCK },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(stringResource(R.string.social_report), color = MaterialTheme.colorScheme.error)
                                    },
                                    onClick = { menuOpen = false; confirm = Confirm.REPORT },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (val state = profile) {
            // Reached from a link (#428) by somebody without a profile of
            // their own, which seeing anybody's needs: it is made from here,
            // and this one shows on the way back.
            is UiState.Error -> if (state.failure.socialCode == SocialCodes.PROFILE_REQUIRED) {
                FullScreenMessage(
                    icon = Icons.Outlined.Groups,
                    message = stringResource(if (banned) R.string.social_banned_body else R.string.social_intro_body),
                    modifier = modifier,
                    actionLabel = stringResource(R.string.social_create_profile).takeUnless { banned },
                    onAction = onEditOwn,
                )
            } else {
                SocialErrorView(state.failure, onRetry = viewModel::load, modifier = modifier)
            }
            is UiState.Content -> Profile(
                user = state.value,
                busy = busy,
                onAccept = viewModel::acceptRequest,
                onDecline = viewModel::declineRequest,
                onFollowButton = {
                    when (state.value.followState) {
                        FollowState.NONE -> viewModel.follow()
                        FollowState.REQUESTED -> confirm = Confirm.CANCEL_REQUEST
                        FollowState.FOLLOWING -> confirm = Confirm.UNFOLLOW
                        FollowState.unknown_default_open_api -> Unit
                    }
                },
                onEditOwn = onEditOwn,
                onOpenFollowers = { onOpenFollowers(state.value.handle) },
                onOpenFollowing = { onOpenFollowing(state.value.handle) },
                watching = watching,
                onOpenTitle = onOpenTitle,
                onOpenLikers = onOpenLikers,
                modifier = modifier,
            )
            else -> ProfileSkeleton(modifier)
        }
    }

    val name = loaded?.name ?: viewModel.handle
    when (confirm) {
        Confirm.UNFOLLOW -> ConfirmDialog(
            title = stringResource(R.string.social_unfollow_title, name),
            text = null,
            action = stringResource(R.string.social_unfollow),
            onConfirm = viewModel::unfollow,
            onDismiss = { confirm = null },
        )
        Confirm.CANCEL_REQUEST -> ConfirmDialog(
            title = stringResource(R.string.social_cancel_request),
            text = null,
            action = stringResource(R.string.social_cancel_request),
            onConfirm = viewModel::unfollow,
            onDismiss = { confirm = null },
        )
        Confirm.REMOVE_FOLLOWER -> ConfirmDialog(
            title = stringResource(R.string.social_remove_follower_title, name),
            text = stringResource(R.string.social_not_told),
            action = stringResource(R.string.social_remove_follower),
            onConfirm = viewModel::removeFollower,
            onDismiss = { confirm = null },
        )
        Confirm.BLOCK -> ConfirmDialog(
            title = stringResource(R.string.social_block_title, name),
            text = stringResource(R.string.social_block_message),
            action = stringResource(R.string.social_block),
            destructive = true,
            onConfirm = viewModel::block,
            onDismiss = { confirm = null },
        )
        Confirm.REPORT -> ReportDialog(
            name = name,
            onSend = { reason, note ->
                // Sending dismisses first: stay until the thanks has been shown.
                closeNow = false
                viewModel.report(reason, note)
            },
            onDismiss = {
                confirm = null
                if (blocked) closeNow = true
            },
        )
        // Blocked: reporting as well is what tells the moderators.
        Confirm.ALSO_REPORT -> AlertDialog(
            onDismissRequest = {
                confirm = null
                closeNow = true
            },
            title = { Text(stringResource(R.string.social_blocked_report_title, name)) },
            text = { Text(stringResource(R.string.social_blocked_report_text)) },
            confirmButton = {
                TextButton(onClick = { confirm = Confirm.REPORT }) {
                    Text(stringResource(R.string.social_report), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    confirm = null
                    closeNow = true
                }) { Text(stringResource(R.string.social_not_now)) }
            },
        )
        null -> Unit
    }
}

@Composable
private fun Profile(
    user: SocialProfileResponse,
    busy: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onFollowButton: () -> Unit,
    onEditOwn: () -> Unit,
    onOpenFollowers: () -> Unit,
    onOpenFollowing: () -> Unit,
    watching: List<FeedItemResponse>?,
    onOpenTitle: (Long) -> Unit,
    onOpenLikers: ((Long) -> Unit)?,
    modifier: Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Avatar(user.name, user.handle, size = 96.dp)
        Text(
            text = user.name,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = stringResource(R.string.social_handle, user.handle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (user.requestedYou == true) {
            // Answered here too, not only from the requests list: opening
            // the profile is how people decide.
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = stringResource(R.string.social_asked_to_follow, user.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        textAlign = TextAlign.Center,
                    )
                    Row(modifier = Modifier.padding(top = 8.dp)) {
                        OutlinedButton(onClick = onDecline, enabled = !busy) {
                            Text(stringResource(R.string.social_decline))
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onAccept, enabled = !busy) {
                            Text(stringResource(R.string.social_accept))
                        }
                    }
                }
            }
        }
        if (user.followsYou) {
            // A label, not a chip: there is nothing to tap.
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.social_follows_you),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        // A profile shown only because it follows the caller has no
        // counts to show: its owner chose only me.
        if (user.canFollow || user.isYou) Row(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Count(
                value = user.followers,
                label = stringResource(R.string.social_followers),
                onClick = if (user.connectionsVisible) onOpenFollowers else null,
                modifier = Modifier.weight(1f),
            )
            Count(
                value = user.following,
                label = stringResource(R.string.social_following),
                onClick = if (user.connectionsVisible) onOpenFollowing else null,
                modifier = Modifier.weight(1f),
            )
        }

        if (user.isYou) {
            Text(
                text = stringResource(R.string.social_this_is_you),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 16.dp),
            )
            TextButton(onClick = onEditOwn) { Text(stringResource(R.string.social_edit_profile)) }
        } else {
            // Without canFollow there is nothing to start, but a follow that
            // already exists can still be undone.
            if (user.canFollow || user.followState != FollowState.NONE) {
                FollowButton(
                    state = user.followState,
                    enabled = !busy,
                    onClick = onFollowButton,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                )
            }
            val note = when {
                !user.canFollow -> stringResource(R.string.social_private_follower, user.name)
                !user.connectionsVisible -> stringResource(R.string.social_connections_private, user.name)
                user.requiresApproval && user.followState == FollowState.NONE ->
                    stringResource(R.string.social_approval_needed, user.name)
                else -> null
            }
            note?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        if (watching != null) {
            Text(
                text = stringResource(R.string.social_recently_watched),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp, bottom = 4.dp)
                    .semantics { heading() },
            )
            if (watching.isEmpty()) {
                Text(
                    text = stringResource(R.string.social_recently_watched_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                watching.forEach {
                    FeedRow(it, showPerson = false, onOpenTitle = onOpenTitle,
                        onOpenLikers = onOpenLikers?.takeIf { user.isYou })
                }
            }
        }
    }
}

/**
 * Why, and optionally more. The reason is required: a report with none is one
 * a moderator has to guess at.
 */
@Composable
internal fun ReportDialog(name: String, onSend: (ReportReason, String?) -> Unit, onDismiss: () -> Unit) {
    var reason by rememberSaveable { mutableStateOf<ReportReason?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.social_report_title, name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Column(Modifier.selectableGroup()) {
                    ReportReason.entries.filter { it != ReportReason.unknown_default_open_api }.forEach { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = option == reason,
                                    role = Role.RadioButton,
                                    onClick = { reason = option },
                                )
                                .padding(vertical = 4.dp),
                        ) {
                            RadioButton(selected = option == reason, onClick = null)
                            Text(
                                text = stringResource(reasonLabel(option)),
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(500) },
                    label = { Text(stringResource(R.string.social_report_note)) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = reason != null,
                onClick = {
                    val chosen = reason ?: return@TextButton
                    onDismiss()
                    onSend(chosen, note)
                },
            ) { Text(stringResource(R.string.social_report_send)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

internal fun reasonLabel(reason: ReportReason): Int = when (reason) {
    ReportReason.ABUSE -> R.string.social_report_abuse
    ReportReason.INAPPROPRIATE -> R.string.social_report_inappropriate
    ReportReason.IMPERSONATION -> R.string.social_report_impersonation
    ReportReason.SPAM -> R.string.social_report_spam
    ReportReason.OTHER, ReportReason.unknown_default_open_api -> R.string.social_report_other
}

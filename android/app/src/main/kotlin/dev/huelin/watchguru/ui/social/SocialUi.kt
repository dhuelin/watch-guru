package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FollowState
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialCodes
import dev.huelin.watchguru.data.socialCode
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.failureMessage

/**
 * A person's initial in a circle.
 *
 * There are no profile pictures, on purpose: a photo is the one thing on a
 * profile that needs moderating by eye, and the first version has nobody to
 * do that. The colour comes from the handle, so a person keeps theirs.
 */
@Composable
fun Avatar(name: String, handle: String, size: Dp = 40.dp) {
    val colours = listOf(
        MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer,
        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer,
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer,
    )
    val (background, foreground) = colours[Math.floorMod(handle.hashCode(), colours.size)]
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            // Decorative: the name is always read out beside it.
            .clearAndSetSemantics { },
    ) {
        Text(
            text = initial(name),
            color = foreground,
            style = if (size >= 64.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
        )
    }
}

/** The first letter a reader would call the person by, or # when there is none. */
internal fun initial(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "#"
    val end = trimmed.offsetByCodePoints(0, 1)
    return trimmed.substring(0, end).uppercase()
}

/**
 * One person in a list: avatar, name, @handle, and "Follows you" when it is
 * true, because that is what decides whether to follow back.
 */
@Composable
fun PersonRow(
    user: SocialUserResponse,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    ListItem(
        supportingContent = {
            val handle = stringResource(R.string.social_handle, user.handle)
            Text(
                text = if (user.followsYou) "$handle · ${stringResource(R.string.social_follows_you)}" else handle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = { Avatar(user.name, user.handle) },
        trailingContent = trailing,
        modifier = if (onClick != null) modifier.clickable(onClick = onClick) else modifier,
        content = { Text(user.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

/**
 * Follow, Requested or Following.
 *
 * Filled only when it is an invitation to act; once the caller follows or has
 * asked, it turns outlined, so a screen of people one already follows does not
 * look like a screen of things to do.
 */
@Composable
fun FollowButton(state: FollowState, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    when (state) {
        FollowState.NONE -> Button(onClick = onClick, enabled = enabled, modifier = modifier) {
            Text(stringResource(R.string.social_follow))
        }
        FollowState.REQUESTED -> OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) {
            Text(stringResource(R.string.social_requested))
        }
        FollowState.FOLLOWING -> OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) {
            Text(stringResource(R.string.social_following_state))
        }
        // No button rather than one that says or does the wrong thing (#438).
        FollowState.unknown_default_open_api -> Unit
    }
}

/**
 * A whole-screen failure on a social screen: the server's reason in words,
 * and Retry only where trying again could help. A refusal (not found, private,
 * hidden) will say the same thing the second time.
 */
@Composable
fun SocialErrorView(
    failure: ApiResult.Failure,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Center,
) {
    if (failure.socialCode == null) {
        ErrorView(failure, modifier = modifier, onRetry = onRetry, verticalArrangement = verticalArrangement)
    } else {
        FullScreenMessage(
            icon = if (failure.socialCode == SocialCodes.USER_NOT_FOUND) Icons.Outlined.PersonOff else Icons.Outlined.Lock,
            message = socialFailureMessage(failure),
            modifier = modifier,
            verticalArrangement = verticalArrangement,
        )
    }
}

/**
 * What to tell the user about a failed social request: the server's reason
 * when it gave one this screen knows, the app's usual wording otherwise.
 */
@Composable
fun socialFailureMessage(failure: ApiResult.Failure): String = when (failure.socialCode) {
    SocialCodes.HANDLE_TAKEN -> stringResource(R.string.social_error_handle_taken)
    SocialCodes.HANDLE_INVALID -> stringResource(R.string.social_error_handle_invalid)
    SocialCodes.NAME_INVALID -> stringResource(R.string.social_error_name_invalid)
    SocialCodes.NOT_ALLOWED -> stringResource(R.string.social_error_not_allowed)
    SocialCodes.GUIDELINES_REQUIRED -> stringResource(R.string.social_error_guidelines)
    SocialCodes.USER_NOT_FOUND -> stringResource(R.string.social_error_not_found)
    SocialCodes.TOO_MANY_REPORTS -> stringResource(R.string.social_error_too_many_reports)
    SocialCodes.TOO_MANY_FOLLOWS -> stringResource(R.string.social_error_too_many_follows)
    SocialCodes.HIDDEN -> stringResource(R.string.social_error_hidden)
    SocialCodes.BANNED -> stringResource(R.string.social_error_banned)
    SocialCodes.CONNECTIONS_PRIVATE -> stringResource(R.string.social_error_connections_private)
    SocialCodes.DISABLED -> stringResource(R.string.social_unavailable)
    SocialCodes.TOO_MANY_RECOMMENDATIONS -> stringResource(R.string.social_error_too_many_recommendations)
    SocialCodes.NOTE_INVALID -> stringResource(R.string.social_error_note_invalid)
    SocialCodes.TITLE_NOT_FOUND -> stringResource(R.string.social_error_title_not_found)
    SocialCodes.PROFILE_PRIVATE -> stringResource(R.string.social_error_profile_private)
    SocialCodes.QUIZ_NOT_FOUND -> stringResource(R.string.social_error_quiz_not_found)
    SocialCodes.QUIZ_INVALID -> stringResource(R.string.social_quiz_invalid)
    SocialCodes.TOO_MANY_QUIZZES -> stringResource(R.string.social_error_too_many_quizzes)
    null -> failureMessage(failure)
    else -> stringResource(R.string.social_action_failed)
}

package dev.huelin.watchguru.ui.social

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.ui.components.Poster

/**
 * One entry of the feed: who watched what, and when.
 *
 * The row opens the title. In the feed, the person's avatar leads the row and
 * is its own button to their profile, as in other apps' feeds; on a person's
 * own profile the name and avatar are left out, since the whole list is theirs.
 */
@Composable
fun FeedRow(
    item: FeedItemResponse,
    showPerson: Boolean,
    onOpenTitle: (Long) -> Unit,
    onOpenPerson: ((String) -> Unit)? = null,
) {
    val what = when {
        item.episodeCount > 1 -> pluralStringResource(R.plurals.social_feed_episodes, item.episodeCount,
            item.episodeCount, item.title)
        item.episodeCount == 1 -> stringResource(R.string.social_feed_episode, item.title, item.episodeCode.orEmpty())
        else -> item.title
    }
    val headline = if (showPerson) stringResource(R.string.social_feed_watched, item.name, what) else what
    val time = DateUtils.getRelativeTimeSpanString(
        item.watchedAt.toInstant().toEpochMilli(),
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
    ).toString()
    val detail = listOfNotNull(
        item.episodeName?.takeIf { item.episodeCount == 1 },
        stringResource(R.string.social_feed_rewatch).takeIf { item.rewatch },
        time,
    ).joinToString(" · ")
    val poster = @Composable { Poster(url = item.posterUrl, title = item.title, modifier = Modifier.width(40.dp)) }
    val profileLabel = stringResource(R.string.social_feed_open_profile, item.name)
    ListItem(
        headlineContent = { Text(headline, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = if (showPerson && onOpenPerson != null) {
            {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = profileLabel, role = Role.Button) { onOpenPerson(item.handle) }
                        .semantics { contentDescription = profileLabel },
                ) { Avatar(name = item.name, handle = item.handle) }
            }
        } else {
            poster
        },
        trailingContent = if (showPerson && onOpenPerson != null) poster else null,
        modifier = Modifier.clickable(
            onClickLabel = stringResource(R.string.social_feed_open_title),
            role = Role.Button,
        ) { onOpenTitle(item.titleId) },
    )
}

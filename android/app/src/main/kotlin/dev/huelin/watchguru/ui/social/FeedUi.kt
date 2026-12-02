package dev.huelin.watchguru.ui.social

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.ui.components.Poster

/**
 * One entry of the feed: who watched what, and when.
 *
 * The row opens the title; the person is named in the text and reached from
 * their own profile, so one row has one target. On a person's own profile the
 * name is left out, since the whole list is theirs.
 */
@Composable
fun FeedRow(item: FeedItemResponse, showPerson: Boolean, onOpenTitle: (Long) -> Unit) {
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
    ListItem(
        headlineContent = { Text(headline, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Poster(url = item.posterUrl, title = item.title, modifier = Modifier.width(40.dp)) },
        modifier = Modifier.clickable(role = Role.Button) { onOpenTitle(item.titleId) },
    )
}

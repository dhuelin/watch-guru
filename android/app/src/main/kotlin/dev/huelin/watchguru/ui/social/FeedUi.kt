package dev.huelin.watchguru.ui.social

import android.text.format.DateUtils
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.theme.card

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
    /** On one's own viewings: opens who liked it (#186). Only the owner may see. */
    onOpenLikers: ((Long) -> Unit)? = null,
) {
    val what = when {
        item.episodeCount > 1 -> pluralStringResource(R.plurals.social_feed_episodes, item.episodeCount,
            item.episodeCount, item.title)
        item.episodeCount == 1 -> stringResource(R.string.social_feed_episode, item.title, EpisodePlace.short(item.episodeCode.orEmpty(), LocalResources.current))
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
    val likersLabel = pluralStringResource(R.plurals.social_liked_by_count, item.likes, item.likes)
    val likeCount: @Composable () -> Unit = if (onOpenLikers != null) {
        {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(CircleShape)
                    .clickable(onClickLabel = stringResource(R.string.social_liked_by_open), role = Role.Button) {
                        onOpenLikers(item.id)
                    }
                    .clearAndSetSemantics { contentDescription = likersLabel },
            ) { LikeCount(item.likes) }
        }
    } else {
        { LikeCount(item.likes) }
    }
    val trailing: (@Composable () -> Unit)? = when {
        showPerson && onOpenPerson != null -> poster
        // So the person liked sees it on their own list too.
        item.likes > 0 -> likeCount
        else -> null
    }
    val openLabel = stringResource(R.string.social_feed_open_title)
    ListItem(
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
        trailingContent = trailing,
        onClick = { onOpenTitle(item.titleId) },
        modifier = Modifier.semantics {
            // The ListItem's own click has no label or role; these merge into it.
            role = Role.Button
            onClick(label = openLabel, action = null)
        },
        content = { Text(headline, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    )
}

/**
 * The people behind the feed, as a row of avatars at its top.
 *
 * Built from the entries already loaded, so it needs no request of its own:
 * each person once, most recent first. A ring in the accent marks someone who
 * watched something in the last day, the "who's watching now" of other social
 * apps, without claiming anyone is watching at this very moment.
 */
@Composable
fun RecentPeopleRail(items: List<FeedItemResponse>, onOpenPerson: (String) -> Unit) {
    val people = remember(items) { recentPeople(items) }
    if (people.isEmpty()) return
    val dayAgo = remember(items) { System.currentTimeMillis() - DateUtils.DAY_IN_MILLIS }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.padding(vertical = 4.dp),
    ) {
        items(people, key = { it.handle }) { person ->
            val recent = person.watchedAt.toInstant().toEpochMilli() > dayAgo
            val description = if (recent) {
                stringResource(R.string.social_feed_person_recent, person.name)
            } else {
                person.name
            }
            val openLabel = stringResource(R.string.social_feed_open_profile, person.name)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(64.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .clickable(onClickLabel = openLabel, role = Role.Button) { onOpenPerson(person.handle) }
                    .clearAndSetSemantics { contentDescription = description },
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(60.dp)
                        .border(
                            width = if (recent) 2.5.dp else 1.5.dp,
                            color = if (recent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape,
                        ),
                ) { Avatar(name = person.name, handle = person.handle, size = 50.dp) }
                Text(
                    text = person.name,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/** Each person once, in the order the feed has them (newest first). */
internal fun recentPeople(items: List<FeedItemResponse>, limit: Int = 12): List<FeedItemResponse> =
    items.distinctBy { it.handle }.take(limit)

/**
 * One entry of the feed as a card: who, then the poster and what they watched,
 * then a way to keep it for later.
 *
 * Artwork leads, as on the other main screens. The person is their own button,
 * the title another, and "Add to watchlist" a third, so a tap always does what it
 * lands on.
 */
@Composable
fun FeedCard(
    item: FeedItemResponse,
    want: WantState?,
    likes: Likes,
    onOpenTitle: (Long) -> Unit,
    onOpenPerson: (String) -> Unit,
    onWantToWatch: (Long) -> Unit,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val time = DateUtils.getRelativeTimeSpanString(
        item.watchedAt.toInstant().toEpochMilli(),
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
    ).toString()
    val episode = when {
        item.episodeCount > 1 -> pluralStringResource(R.plurals.social_feed_card_episodes, item.episodeCount, item.episodeCount)
        item.episodeCount == 1 -> item.episodeCode?.let { code ->
            listOfNotNull(EpisodePlace.short(code, LocalResources.current), item.episodeName).joinToString(" · ")
        }
        else -> null
    }
    // Read short, heard in full (#381).
    val heardEpisode = when {
        item.episodeCount == 1 -> item.episodeCode?.let { code ->
            listOfNotNull(EpisodePlace.spoken(code, LocalResources.current), item.episodeName).joinToString(" · ")
        }
        else -> episode
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.card),
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        onClickLabel = stringResource(R.string.social_feed_open_profile, item.name),
                        role = Role.Button,
                    ) { onOpenPerson(item.handle) }
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .semantics(mergeDescendants = true) {},
            ) {
                Avatar(name = item.name, handle = item.handle, size = 36.dp)
                Column(modifier = Modifier.padding(start = 10.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = stringResource(R.string.social_feed_card_watched, time),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        onClickLabel = stringResource(R.string.social_feed_open_title),
                        role = Role.Button,
                    ) { onOpenTitle(item.titleId) }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics(mergeDescendants = true) {},
            ) {
                Poster(
                    url = item.posterUrl,
                    title = item.title,
                    // The title is read beside it.
                    modifier = Modifier.width(72.dp).clip(MaterialTheme.shapes.small).clearAndSetSemantics {},
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f).padding(start = 14.dp),
                ) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (episode != null) {
                        Text(
                            episode,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = heardEpisode ?: episode },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (item.rewatch) {
                        Text(
                            stringResource(R.string.social_feed_rewatch),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            ) {
                LikeButton(likes, onToggleLike)
                Box(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                    when (want) {
                        WantState.ADDED -> DoneLine(stringResource(R.string.social_feed_want_added))
                        WantState.ALREADY_IN_LIBRARY -> DoneLine(stringResource(R.string.social_feed_want_already))
                        WantState.ADDING, null -> OutlinedButton(
                            onClick = { onWantToWatch(item.titleId) },
                            enabled = want == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (want == WantState.ADDING) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                Icon(Icons.Outlined.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(stringResource(R.string.social_feed_want), modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A heart and how many, as on every social feed: the lightest way to say
 * "nice one" to somebody.
 */
@Composable
private fun LikeButton(likes: Likes, onToggle: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (likes.liked) 1f else 0.9f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "like",
    )
    val label = stringResource(R.string.social_feed_like)
    val countText = if (likes.count > 0) {
        pluralStringResource(R.plurals.social_feed_likes, likes.count, likes.count)
    } else {
        null
    }
    TextButton(
        onClick = {
            if (!likes.liked) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onToggle()
        },
        modifier = Modifier
            .heightIn(min = 48.dp)
            // One announcement: "Like", its count, and selected when liked.
            .clearAndSetSemantics {
                contentDescription = listOfNotNull(label, countText).joinToString(", ")
                selected = likes.liked
                role = Role.Button
                onClick(label = label) { onToggle(); true }
            },
    ) {
        Icon(
            imageVector = if (likes.liked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = null,
            tint = if (likes.liked) LikeRed else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp).scale(scale),
        )
        if (likes.count > 0) {
            Text(
                text = likes.count.toString(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

/** A read-only heart and count, on a person's own list of what they watched. */
@Composable
private fun LikeCount(count: Int) {
    val description = pluralStringResource(R.plurals.social_feed_likes, count, count)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Icon(Icons.Filled.Favorite, contentDescription = null, tint = LikeRed, modifier = Modifier.size(16.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** The heart's red, the same in light and dark. */
private val LikeRed = Color(0xFFE5395B)


@Composable
internal fun DoneLine(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(
            Icons.Filled.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/**
 * The newest recommendation nobody has looked at yet, in the feed itself
 * rather than only behind "Recommended to you", where it waited unseen.
 */
@Composable
fun RecommendationCard(
    item: RecommendationResponse,
    onOpenTitle: (Long) -> Unit,
    onSeeAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.card),
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Avatar(name = item.name, handle = item.handle, size = 36.dp)
                Text(
                    text = stringResource(R.string.social_feed_recommends, item.name),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        onClickLabel = stringResource(R.string.social_feed_open_title),
                        role = Role.Button,
                    ) { onOpenTitle(item.titleId) }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics(mergeDescendants = true) {},
            ) {
                Poster(
                    url = item.posterUrl,
                    title = item.title,
                    modifier = Modifier.width(56.dp).clip(MaterialTheme.shapes.small).clearAndSetSemantics {},
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f).padding(start = 14.dp),
                ) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    item.note?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = stringResource(R.string.social_feed_quote, it),
                            style = MaterialTheme.typography.bodyMedium,
                            fontStyle = FontStyle.Italic,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            TextButton(onClick = onSeeAll, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.social_feed_see_all_recommendations))
            }
        }
    }
}

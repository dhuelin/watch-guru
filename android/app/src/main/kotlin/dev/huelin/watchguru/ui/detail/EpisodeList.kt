package dev.huelin.watchguru.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.SeasonResponse
import dev.huelin.watchguru.ui.components.SwipeToMark
import dev.huelin.watchguru.ui.components.markAction

/**
 * A season, collapsed to a header until opened.
 *
 * Long-running series have twenty seasons; rendering every episode of every one
 * at once is both slow and unreadable.
 */
@Composable
fun SeasonSection(
    season: SeasonResponse,
    expanded: Boolean,
    marking: Boolean,
    onToggle: () -> Unit,
    onToggleEpisode: (EpisodeResponse) -> Unit,
    onMarkUpTo: (EpisodeResponse) -> Unit,
    onMarkSeason: () -> Unit,
    onOpenEpisode: (EpisodeResponse) -> Unit,
) {
    var seasonMenuOpen by remember { mutableStateOf(false) }
    val seasonTitle = if (season.seasonNumber == 0) {
        stringResource(R.string.season_specials)
    } else {
        season.name ?: stringResource(R.string.season_number, season.seasonNumber)
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = seasonTitle,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    // Specials are shown but excluded from series progress, so
                    // saying so here avoids the counts looking wrong. Two whole
                    // sentences rather than one plus a glued-on clause: the
                    // clause has nowhere to go in a language that puts it
                    // somewhere else.
                    text = stringResource(
                        if (season.seasonNumber == 0) {
                            R.string.season_progress_specials
                        } else {
                            R.string.season_progress
                        },
                        season.watchedEpisodes,
                        season.airedEpisodes,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // A menu rather than a bare button: marking a whole season is too
            // big to sit one stray tap away.
            if (season.episodes.any { it.aired && !it.watched }) {
                Box {
                    IconButton(onClick = { seasonMenuOpen = true }, enabled = !marking) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = stringResource(R.string.cd_more_actions, seasonTitle),
                        )
                    }
                    DropdownMenu(expanded = seasonMenuOpen, onDismissRequest = { seasonMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_mark_season_watched)) },
                            onClick = {
                                seasonMenuOpen = false
                                onMarkSeason()
                            },
                        )
                    }
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = stringResource(
                    if (expanded) R.string.cd_collapse_season else R.string.cd_expand_season,
                ),
            )
        }

        if (expanded) {
            season.episodes.forEach { episode ->
                EpisodeRow(
                    episode = episode,
                    marking = marking,
                    onToggle = { onToggleEpisode(episode) },
                    onMarkUpTo = { onMarkUpTo(episode) },
                    onOpen = { onOpenEpisode(episode) },
                )
            }
        }
        HorizontalDivider()
    }
}

/**
 * One episode.
 *
 * The watched control is the highest-traffic thing in the app. It is a
 * 48dp target because people press it repeatedly, on a sofa, one-handed, and
 * its accessibility label names the episode rather than announcing "button".
 * Swiping the row from the start edge does the same as the circle, for
 * ticking off a run of episodes without aiming at it each time.
 */
@Composable
private fun EpisodeRow(
    episode: EpisodeResponse,
    marking: Boolean,
    onToggle: () -> Unit,
    onMarkUpTo: () -> Unit,
    onOpen: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val openLabel = stringResource(R.string.action_episode_details)
    // Hoisted: stringResource is composable and the semantics lambda is
    // not, so the label has to be resolved before the modifier is built.
    val watchLabel = stringResource(R.string.cd_mark_episode_watched, episode.code)
    val unwatchLabel = stringResource(R.string.cd_mark_episode_unwatched, episode.code)

    SwipeToMark(
        enabled = episode.aired && !marking,
        onSwipe = onToggle,
        undo = episode.watched,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Merged, so TalkBack has one node for the row to carry the
                // swipe's action; the circle and the menu keep their own focus.
                .semantics(mergeDescendants = true) {}
                // Tapping the row opens the episode: its plot, still and air
                // date have nowhere else to go. On the row rather than the
                // text, so the one node TalkBack reads carries both this and
                // the mark action.
                .clickable(onClickLabel = openLabel, onClick = onOpen)
                .markAction(
                    enabled = episode.aired && !marking,
                    label = if (episode.watched) unwatchLabel else watchLabel,
                    onAction = onToggle,
                )
                // Opaque, so the swipe background only shows where the row has
                // been dragged away from.
                .background(MaterialTheme.colorScheme.surface)
                .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {

            IconButton(
                onClick = onToggle,
                // An unaired episode cannot be watched, so the control is disabled
                // rather than offering something that would be rejected. A watched
                // one is now un-markable, which is the common correction: people
                // tick the row below the one they meant.
                enabled = episode.aired && !marking,
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = if (episode.watched) {
                            unwatchLabel
                        } else {
                            watchLabel
                        }
                    },
            ) {
                Icon(
                    imageVector = if (episode.watched) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = null,
                    tint = if (episode.watched) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "${episode.code}${episode.name?.let { " · $it" } ?: ""}",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (episode.aired) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (!episode.aired) {
                    Text(
                        text = episode.airDate
                            ?.let { stringResource(R.string.episode_airs_on, it) }
                            ?: stringResource(R.string.episode_not_aired),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (episode.watchCount > 1) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.episode_watch_count,
                            episode.watchCount,
                            episode.watchCount,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (episode.aired) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            imageVector = Icons.Outlined.ExpandMore,
                            contentDescription = stringResource(R.string.cd_more_actions, episode.code),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_mark_up_to_here)) },
                            onClick = {
                                menuOpen = false
                                onMarkUpTo()
                            },
                        )
                    }
                }
            }
        }
    }
}

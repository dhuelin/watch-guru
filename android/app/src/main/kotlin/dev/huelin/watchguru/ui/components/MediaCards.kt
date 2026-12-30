package dev.huelin.watchguru.ui.components

import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.disabled
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.huelin.watchguru.R

/*
 * The building blocks of the poster-first screens: artwork leads, text
 * follows. Up Next, Library, Search and Profile are built from these, so a
 * card, a strip of progress or an icon tile looks the same wherever it is.
 */

/**
 * A section's title on a screen of shelves: bigger and bolder than a list's
 * group header, because a section here is a row of artwork, not settings.
 */
@Composable
fun ShelfTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        modifier = modifier.semantics { heading() },
    )
}

/**
 * A thin bar of progress along the bottom edge of artwork, the way streaming
 * apps show how far into something you are. Decoration: whoever shows it says
 * the same in words for TalkBack.
 */
@Composable
fun ProgressStrip(fraction: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .background(Color.Black.copy(alpha = 0.45f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

/**
 * The narrowest a poster in a grid may be: three across on a phone, two with
 * large text, where a narrower one held a word or less per line. Not wider
 * than two of them fit on a 320dp screen.
 */
@Composable
@ReadOnlyComposable
fun posterCellWidth(): Dp = 96.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)

/**
 * An episode still at 16:9, the hero artwork on Up Next. TMDB has no still
 * for many episodes, new ones above all, so the poster stands in, cropped to
 * fill; with neither, a tinted surface with the title's initials, as
 * [Poster] does.
 */
@Composable
fun Still(
    url: String?,
    fallbackUrl: String?,
    title: String,
    modifier: Modifier = Modifier,
) {
    val source = url?.takeIf { it.isNotBlank() } ?: fallbackUrl?.takeIf { it.isNotBlank() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(BACKDROP_ASPECT_RATIO)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (source == null) {
            Text(
                text = initialsOf(title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        } else {
            AsyncImage(
                model = source,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * The round "mark watched" control: filled on artwork, where it has to stand
 * out from a busy still, outlined in a list, where a column of filled circles
 * would shout.
 *
 * @param done marked, and waiting for the next episode to take its place. It
 *   turns with the tap (#414): filled in a list, inverted on artwork, where it
 *   was filled already. A spinner here said "wait" about something the user
 *   was finished with.
 * @param leaving the episode marked is still fading out: the tick stays with
 *   it, so that it goes when the episode does and not before.
 */
@Composable
fun CheckCircleButton(
    filled: Boolean,
    done: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leaving: Boolean = false,
) {
    val haptics = LocalHapticFeedback.current
    val watched = stringResource(R.string.status_completed)
    val ticked = done || leaving
    // A small bounce with the tap, as the ticks in Reminders and Tasks have.
    val scale by animateFloatAsState(
        targetValue = if (ticked) 1.25f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "marked",
    )
    // One button that changes its colours: one that made way for another
    // would take TalkBack's focus with it, and "Watched" would not be heard.
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = when {
            filled && ticked -> scheme.onPrimary
            filled || ticked -> scheme.primary
            else -> scheme.primary.copy(alpha = 0f)
        },
        label = "container",
    )
    val content by animateColorAsState(
        targetValue = if (filled == ticked) scheme.primary else scheme.onPrimary,
        label = "content",
    )
    OutlinedIconButton(
        // Takes the taps while it is ticked, too: a disabled button lets them
        // through to the card under it, and a double tap opened the title.
        onClick = {
            if (!ticked) {
                haptics.confirm()
                onClick()
            }
        },
        modifier = modifier
            .semantics {
                contentDescription = label
                if (done) stateDescription = watched
                if (ticked) disabled()
            }
            .size(48.dp),
        border = if (filled) null else BorderStroke(1.5.dp, scheme.primary.copy(alpha = 0.45f)),
        colors = IconButtonDefaults.outlinedIconButtonColors(
            containerColor = container,
            contentColor = content,
        ),
    ) {
        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.scale(scale))
    }
}

/**
 * A coloured tile with a white icon, in front of a settings row: the colour
 * lets the eye find a row before reading it.
 */
@Composable
fun IconTile(icon: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(tint),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** The initials on the brand colour: an avatar without asking for a photo. */
@Composable
fun InitialsAvatar(name: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(60.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initialsOf(name),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.padding(4.dp),
        )
    }
}

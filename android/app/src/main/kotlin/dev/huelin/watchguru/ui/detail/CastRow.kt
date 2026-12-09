package dev.huelin.watchguru.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.CastMemberResponse
import dev.huelin.watchguru.ui.components.initialsOf

/** The page margin the row reaches past, to run to the screen's edges. */
private val EDGE = 16.dp

/**
 * The main cast as a row of round headshots, name and role, that scrolls
 * sideways like the poster rails. Information only: there is no person
 * screen to open yet.
 */
@Composable
fun CastRow(cast: List<CastMemberResponse>, modifier: Modifier = Modifier) {
    // The photo grows with the font, so names under it keep their width.
    val photo = 72.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.detail_cast),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        // To the screen's edges like the Home rails, while the heading keeps
        // the page margin: measured 16dp wider on each side than the column.
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(horizontal = EDGE),
            modifier = Modifier
                .padding(top = 10.dp)
                .layout { measurable, constraints ->
                    val extra = (EDGE * 2).roundToPx()
                    val placeable = measurable.measure(
                        constraints.copy(
                            minWidth = constraints.maxWidth + extra,
                            maxWidth = constraints.maxWidth + extra,
                        ),
                    )
                    layout(constraints.maxWidth, placeable.height) {
                        placeable.placeRelative(-extra / 2, 0)
                    }
                },
        ) {
            items(cast, key = { it.personId }) { member ->
                val spoken = member.character
                    ?.let { stringResource(R.string.detail_cast_as, member.name, it) }
                    ?: member.name
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(photo + 16.dp)
                        .clearAndSetSemantics { contentDescription = spoken },
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(photo)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Text(
                            initialsOf(member.name),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        member.profileUrl?.let { url ->
                            AsyncImage(
                                model = url,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Text(
                        member.name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    member.character?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

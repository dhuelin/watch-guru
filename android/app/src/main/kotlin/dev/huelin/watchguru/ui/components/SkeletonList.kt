package dev.huelin.watchguru.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R

/**
 * Placeholder rows shown while a list loads for the first time.
 *
 * Shaped like the rows they stand in for, so the screen does not jump when the
 * real ones arrive, and so a slow first load reads as "your list is on its way"
 * rather than a spinner in the middle of nothing. Only for a first load: a
 * refresh keeps the rows the user is already looking at.
 *
 * @param posterWidth the width of the real rows' poster, or null for lists
 *   whose rows carry no artwork, such as one title's quizzes
 */
@Composable
fun SkeletonList(
    modifier: Modifier = Modifier,
    rows: Int = 6,
    posterWidth: Dp? = 56.dp,
) {
    SkeletonColumn(modifier = modifier.fillMaxSize()) {
        repeat(rows) {
            SkeletonRow(posterWidth)
        }
    }
}

/** People while they load: a round picture and two lines, as in `PersonRow`. */
@Composable
fun PeopleSkeleton(modifier: Modifier = Modifier, rows: Int = 6) {
    SkeletonColumn(modifier = modifier.fillMaxSize()) {
        repeat(rows) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Block(Modifier.size(40.dp), radius = 20.dp)
                Column(
                    modifier = Modifier.padding(start = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Block(Modifier.width(150.dp).height(14.dp))
                    Block(Modifier.width(100.dp).height(10.dp))
                }
            }
        }
    }
}

/** Settings, a connection or a quiz while it loads: a paragraph, then rows with something at their end. */
@Composable
fun FormSkeleton(modifier: Modifier = Modifier, rows: Int = 4) {
    SkeletonColumn(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Block(Modifier.fillMaxWidth().height(12.dp))
            Block(Modifier.fillMaxWidth(0.7f).height(12.dp))
        }
        repeat(rows) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Block(Modifier.width(180.dp).height(14.dp))
                    Block(Modifier.width(120.dp).height(10.dp))
                }
                Block(Modifier.width(48.dp).height(28.dp), radius = 14.dp)
            }
        }
    }
}

@Composable
private fun SkeletonRow(posterWidth: Dp?) {
    val fill = MaterialTheme.colorScheme.surfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (posterWidth != null) {
            Box(
                modifier = Modifier
                    .width(posterWidth)
                    .aspectRatio(POSTER_ASPECT_RATIO)
                    .clip(RoundedCornerShape(8.dp))
                    .background(fill),
            )
        }
        Column(
            modifier = Modifier.padding(horizontal = if (posterWidth != null) 12.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(180.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(fill),
            )
            Box(
                modifier = Modifier
                    .width(110.dp)
                    .height(10.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(fill),
            )
        }
    }
}

/**
 * What every placeholder is drawn in: a column with a slow pulse that says
 * "still working" (Compose skips it when the system's animator scale is off,
 * which is how Remove animations reaches apps; read at draw time, so the
 * pulse doesn't recompose), and one node for TalkBack, not a dozen
 * unlabelled shapes.
 */
@Composable
private fun SkeletonColumn(
    modifier: Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val description = stringResource(R.string.cd_loading)
    val pulse by rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 1f,
        targetValue = 0.5f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "skeleton-alpha",
    )
    Column(
        modifier = modifier
            .graphicsLayer { alpha = pulse }
            .clearAndSetSemantics { contentDescription = description },
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}

/** A rounded grey block, the unit every placeholder is drawn with. */
@Composable
private fun Block(modifier: Modifier, radius: Dp = 4.dp) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
}

/**
 * The title screen while it loads (#333), drawn on the real header's
 * measurements (`DetailHeader`): the backdrop band, a centred poster pulled
 * up over it, centred title and facts lines, the main button, then
 * episode-sized rows. Nothing moves when the title lands.
 */
@Composable
fun TitleDetailSkeleton(modifier: Modifier = Modifier, backdropHeight: Dp = BACKDROP_HEIGHT) {
    val overlap = 150.dp
    SkeletonColumn(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Block(Modifier.fillMaxWidth().height(backdropHeight), radius = 0.dp)
        // Lifted as the real poster is: laid out shorter than it is, since an
        // offset would leave its whole height as a gap below.
        Block(
            Modifier
                .width(140.dp)
                .aspectRatio(POSTER_ASPECT_RATIO)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val lift = overlap.roundToPx()
                    layout(placeable.width, placeable.height - lift) { placeable.place(0, -lift) }
                },
            radius = 8.dp,
        )
        Block(Modifier.padding(top = 14.dp).width(220.dp).height(26.dp))
        Block(Modifier.padding(top = 8.dp).width(150.dp).height(14.dp))
        Block(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp).fillMaxWidth().height(48.dp),
            radius = 24.dp,
        )
        Column(Modifier.padding(top = 16.dp)) { repeat(4) { SkeletonRow(posterWidth = 56.dp) } }
    }
}

/** A profile while it loads (#333), own or a friend's: avatar and name, stat tiles, rows. */
@Composable
fun ProfileSkeleton(modifier: Modifier = Modifier, rows: Int = 4) {
    SkeletonColumn(
        modifier = modifier.fillMaxSize().padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Block(Modifier.size(60.dp), radius = 30.dp)
            Column(
                modifier = Modifier.padding(start = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Block(Modifier.width(160.dp).height(18.dp))
                Block(Modifier.width(100.dp).height(12.dp))
            }
        }
        StatTiles(count = 3)
        Column { repeat(rows) { SkeletonRow(posterWidth = 56.dp) } }
    }
}

/** Statistics while they load (#333): the big hours figure, then tiles. */
@Composable
fun StatsSkeleton(modifier: Modifier = Modifier) {
    SkeletonColumn(modifier = modifier.fillMaxSize().padding(16.dp)) {
        // Where the period selector sits, then the real screen's spacing.
        Block(Modifier.fillMaxWidth().height(40.dp), radius = 20.dp)
        Block(Modifier.padding(top = 24.dp).fillMaxWidth().height(150.dp), radius = 22.dp)
        Box(Modifier.padding(top = 24.dp)) { StatTiles(count = 3, padded = false) }
        Block(Modifier.padding(top = 32.dp).fillMaxWidth().height(120.dp), radius = 16.dp)
    }
}

@Composable
private fun StatTiles(count: Int, padded: Boolean = true) {
    Row(
        modifier = Modifier.padding(horizontal = if (padded) 16.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(count) { Block(Modifier.weight(1f).height(72.dp), radius = 14.dp) }
    }
}

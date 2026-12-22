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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
 *   whose rows carry no artwork, such as History
 */
@Composable
fun SkeletonList(
    modifier: Modifier = Modifier,
    rows: Int = 6,
    posterWidth: Dp? = 56.dp,
) {
    Column(modifier = modifier.fillMaxSize().then(skeletonLook())) {
        repeat(rows) {
            SkeletonRow(posterWidth)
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
 * What every placeholder shares: a slow pulse that says "still working"
 * (Compose skips it when the system's animator scale is off, which is how
 * Remove animations reaches apps), and one node for TalkBack, not a dozen
 * unlabelled shapes.
 */
@Composable
private fun skeletonLook(): Modifier {
    val description = stringResource(R.string.cd_loading)
    val pulse by rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 1f,
        targetValue = 0.5f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "skeleton-alpha",
    )
    return Modifier.alpha(pulse).clearAndSetSemantics { contentDescription = description }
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
 * The title screen while it loads (#333): a backdrop band, the poster and
 * title lines beside it, the main button, then episode-sized rows. Close
 * enough to the real layout that nothing jumps when it lands.
 */
@Composable
fun TitleDetailSkeleton(modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxSize().then(skeletonLook())) {
        Block(Modifier.fillMaxWidth().aspectRatio(16f / 9f), radius = 0.dp)
        Row(
            modifier = Modifier.padding(horizontal = 16.dp).offset(y = (-48).dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Block(Modifier.width(96.dp).aspectRatio(POSTER_ASPECT_RATIO), radius = 10.dp)
            Column(
                modifier = Modifier.padding(start = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Block(Modifier.width(200.dp).height(20.dp))
                Block(Modifier.width(140.dp).height(12.dp))
            }
        }
        Block(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(48.dp).offset(y = (-32).dp), radius = 24.dp)
        repeat(4) { SkeletonRow(posterWidth = 56.dp) }
    }
}

/** A profile while it loads (#333), own or a friend's: avatar and name, stat tiles, rows. */
@Composable
fun ProfileSkeleton(modifier: Modifier = Modifier, rows: Int = 4) {
    Column(
        modifier = modifier.fillMaxSize().then(skeletonLook()).padding(vertical = 16.dp),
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
    Column(
        modifier = modifier.fillMaxSize().then(skeletonLook()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Block(Modifier.fillMaxWidth().height(150.dp), radius = 22.dp)
        StatTiles(count = 3, padded = false)
        Block(Modifier.fillMaxWidth().height(120.dp), radius = 16.dp)
        StatTiles(count = 2, padded = false)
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

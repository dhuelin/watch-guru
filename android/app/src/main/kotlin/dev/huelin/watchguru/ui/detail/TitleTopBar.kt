package dev.huelin.watchguru.ui.detail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.components.BACKDROP_HEIGHT

/** Material's height of a small top bar, without the status bar above it. */
private val BAR_HEIGHT = 64.dp

/** Where the bar begins to turn solid, just before the poster slides under it, and over how far. */
private val SOLID_FROM = 24.dp
private val SOLID_OVER = 48.dp

/**
 * The bar of a title's screen (#482): the artwork runs up under it to the top
 * edge, and it turns solid as the page scrolls.
 *
 * The page says the name itself, so the bar does only once that has scrolled
 * away.
 *
 * @param scrolled how far the page has scrolled, in pixels; read while
 *   drawing, so a scroll does not compose the bar again
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TitleTopBar(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    name: String = "",
    showsName: Boolean = false,
    scrolled: () -> Int = { 0 },
    actions: @Composable RowScope.() -> Unit = {},
) {
    val surface = MaterialTheme.colorScheme.surface
    TopAppBar(
        title = {
            AnimatedVisibility(visible = showsName, enter = fadeIn(), exit = fadeOut()) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = {
            Box(Modifier.overArtwork(surface)) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            }
        },
        actions = { Row(Modifier.overArtwork(surface), content = actions) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
        ),
        modifier = modifier.drawBehind {
            // The clock and the battery are read on this, whatever the picture.
            drawRect(Brush.verticalGradient(listOf(surface.copy(alpha = 0.75f), surface.copy(alpha = 0f))))
            val solid = (scrolled() - SOLID_FROM.toPx()) / SOLID_OVER.toPx()
            drawRect(surface, alpha = solid.coerceIn(0f, 1f))
        },
    )
}

/** A round ground behind the bar's buttons, so they are seen on any picture. It vanishes on the solid bar. */
private fun Modifier.overArtwork(color: Color): Modifier = drawBehind {
    val inset = 4.dp.toPx()
    // No buttons yet, while the title loads.
    if (size.width <= 2 * inset) return@drawBehind
    val height = size.height - 2 * inset
    drawRoundRect(
        color = color,
        topLeft = Offset(inset, inset),
        size = Size(size.width - 2 * inset, height),
        cornerRadius = CornerRadius(height / 2),
        alpha = 0.75f,
    )
}

/** What a page under [TitleTopBar] keeps of the scaffold's padding: not the bar's, which the artwork fills. */
@Composable
internal fun Modifier.underTheBar(padding: PaddingValues): Modifier {
    val direction = LocalLayoutDirection.current
    return padding(
        start = padding.calculateStartPadding(direction),
        end = padding.calculateEndPadding(direction),
        bottom = padding.calculateBottomPadding(),
    )
}

/**
 * How tall the artwork is under the bar: as much taller as the status bar, so
 * the poster over its lower edge stays clear of the buttons.
 */
internal fun backdropHeight(padding: PaddingValues): Dp =
    BACKDROP_HEIGHT + (padding.calculateTopPadding() - BAR_HEIGHT).coerceAtLeast(0.dp)

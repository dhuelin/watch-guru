package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.ui.theme.card

/**
 * One item in a list, as a card on the tinted background.
 *
 * Every list of titles uses this, so Up Next, Library and Search agree on the
 * colour, the corners and the gap between rows. Flat rows on the background
 * read as a page of text; a card reads as a thing you can open.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RowCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** A long press, for entering selection (#159). The card's own onClick
     *  cannot take one, so a card with it is clicked through a modifier. */
    onLongClick: (() -> Unit)? = null,
    /** What TalkBack says a long press does, beside [onLongClick]. */
    onLongClickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // The same colour when disabled: a card is disabled only while its
    // tap is already being answered, which is not a reason to grey it.
    val colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.card,
        disabledContainerColor = MaterialTheme.colorScheme.card,
        disabledContentColor = MaterialTheme.colorScheme.onSurface,
    )
    val shape = MaterialTheme.shapes.large
    if (onLongClick == null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            enabled = enabled,
            shape = shape,
            colors = colors,
            content = content,
        )
    } else {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .combinedClickable(
                    enabled = enabled,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onLongClickLabel = onLongClickLabel,
                ),
            shape = shape,
            colors = colors,
            content = content,
        )
    }
}

/**
 * The padding around, and the gap between, every list of [RowCard]s.
 *
 * 6 apart rather than 10: the rows are all one height now, and a tighter
 * rhythm reads as one list (SBB's connections are 5 apart).
 */
object RowCardList {
    val contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp)
    val spacing = Arrangement.spacedBy(6.dp)
}

/**
 * The sizes every same-height title row shares, so Library and Search line up
 * row for row: a 2:3 poster 56 wide (84 tall) beside three one-line lines, with
 * 12 around it, which makes a 108dp card, the height of an SBB connection.
 */
object TitleRowMetrics {
    val posterWidth = 56.dp
    val padding = PaddingValues(12.dp)
    val lineSpacing = 6.dp

    /**
     * One line for a name, so rows stay one height; three from 130% font
     * scale up, where one line holds only a word or two and reading the name
     * matters more than an even list.
     */
    @Composable
    @ReadOnlyComposable
    fun titleMaxLines(): Int = if (LocalDensity.current.fontScale >= 1.3f) 3 else 1

    /** Even-width digits, so counts and years line up down the list. */
    const val TABULAR_DIGITS = "tnum"
}

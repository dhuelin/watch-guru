package dev.huelin.watchguru.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.CollectionLayout

/**
 * Switches a screen of titles between posters and rows.
 *
 * The icon shows what a tap switches *to*, the way Files and Photos do it, and
 * the label says so in words, so TalkBack reads an action rather than a state.
 */
@Composable
fun LayoutToggle(
    layout: CollectionLayout,
    onChange: (CollectionLayout) -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = {
            onChange(if (layout == CollectionLayout.GRID) CollectionLayout.LIST else CollectionLayout.GRID)
        },
        modifier = modifier,
    ) {
        if (layout == CollectionLayout.GRID) {
            Icon(Icons.AutoMirrored.Outlined.ViewList, contentDescription = stringResource(R.string.action_show_as_list))
        } else {
            Icon(Icons.Outlined.GridView, contentDescription = stringResource(R.string.action_show_as_grid))
        }
    }
}

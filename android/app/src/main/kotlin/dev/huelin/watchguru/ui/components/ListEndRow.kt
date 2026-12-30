package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R

/**
 * The foot of a list that arrives a page at a time (DESIGN.md, "More"): a
 * spinner while the next page loads, one button when it failed.
 */
fun LazyListScope.listEnd(end: ListEnd, onRetry: () -> Unit) {
    when (end) {
        ListEnd.LOADING -> item(key = "list-end") {
            val loading = stringResource(R.string.cd_loading)
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
            }
        }
        ListEnd.FAILED -> item(key = "list-end") {
            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                TextButton(
                    onClick = onRetry,
                    // On the button, whose text is what there is to say.
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) { Text(stringResource(R.string.list_more_failed)) }
            }
        }
        ListEnd.MORE, ListEnd.COMPLETE -> Unit
    }
}

/**
 * In the row at [index] of [count]: asks for the next page once one of the
 * last five rows is drawn. [canAsk] is a key, so that it asks again when that
 * becomes true with those rows still on screen: nothing would come into view
 * to ask.
 */
@Composable
fun AskForMore(index: Int, count: Int, canAsk: Boolean, onMore: () -> Unit) {
    if (index < count - 5) return
    LaunchedEffect(count, canAsk) { if (canAsk) onMore() }
}

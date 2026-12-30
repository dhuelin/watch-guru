package dev.huelin.watchguru.ui.imports

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.profile.NavRow
import dev.huelin.watchguru.ui.theme.TileColors
import dev.huelin.watchguru.ui.trakt.TraktScreen
import java.util.UUID

/**
 * "Coming from TV Time, Trakt or Letterboxd?" (#254): one place that sends
 * somebody switching apps straight to the right import, before the taste
 * setup asks them to swipe through titles they already logged elsewhere.
 *
 * Full screen over the taste setup rather than a route: the setup is an
 * overlay above the navigation graph, so a route would open underneath it.
 * Every row opens a screen that already exists (the file import, Trakt).
 *
 * @param onSeeLibrary shows the Library after an import; the dialog closes
 *   first. Null where that is not the next step, as in the taste setup.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BringHistoryDialog(onDismiss: () -> Unit, onSeeLibrary: (() -> Unit)? = null) {
    var page by rememberSaveable { mutableStateOf(Page.LIST) }
    // Each file row opens a fresh import, as on iOS: without a key every row
    // would share one view model, and Letterboxd would open on the TV Time
    // preview picked a moment ago. Random rather than a counter: the view
    // models outlive the dialog (they belong to the taste screen), and a
    // counter would start again at the same key when the dialog is reopened.
    var importKey by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf(ImportSource.OTHER) }
    fun openImport(from: ImportSource) {
        source = from
        importKey = UUID.randomUUID().toString()
        page = Page.IMPORT
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (page) {
                Page.IMPORT -> {
                    BackHandler { page = Page.LIST }
                    ImportScreen(
                        onBack = { page = Page.LIST },
                        onSeeLibrary = onSeeLibrary?.let { see ->
                            {
                                onDismiss()
                                see()
                            }
                        },
                        source = source,
                        viewModel = hiltViewModel(key = "bring-history-import-$importKey"),
                    )
                }
                Page.TRAKT -> {
                    BackHandler { page = Page.LIST }
                    TraktScreen(onBack = { page = Page.LIST })
                }
                Page.LIST -> Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(stringResource(R.string.bring_history_title)) },
                            navigationIcon = {
                                IconButton(onClick = onDismiss) {
                                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.taste_close))
                                }
                            },
                        )
                    },
                ) { padding ->
                    Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
                        NavRow(
                            icon = Icons.Outlined.Tv,
                            title = stringResource(R.string.bring_history_tvtime),
                            supporting = stringResource(R.string.bring_history_tvtime_detail),
                            onClick = { openImport(ImportSource.TV_TIME) },
                            tint = TileColors.amber,
                        )
                        NavRow(
                            icon = Icons.Outlined.Movie,
                            title = stringResource(R.string.bring_history_letterboxd),
                            supporting = stringResource(R.string.bring_history_letterboxd_detail),
                            onClick = { openImport(ImportSource.LETTERBOXD) },
                            tint = TileColors.green,
                        )
                        NavRow(
                            icon = Icons.Outlined.Sync,
                            title = stringResource(R.string.title_trakt),
                            supporting = stringResource(R.string.bring_history_trakt_detail),
                            onClick = { page = Page.TRAKT },
                            tint = TileColors.red,
                        )
                        NavRow(
                            icon = Icons.Outlined.Description,
                            title = stringResource(R.string.bring_history_other),
                            supporting = stringResource(R.string.bring_history_other_detail),
                            onClick = { openImport(ImportSource.OTHER) },
                            tint = TileColors.grey,
                        )
                        Text(
                            stringResource(R.string.bring_history_footer),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

private enum class Page { LIST, IMPORT, TRAKT }

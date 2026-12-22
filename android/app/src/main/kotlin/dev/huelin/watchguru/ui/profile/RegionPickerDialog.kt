package dev.huelin.watchguru.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.Regions
import java.util.Locale

/**
 * Picks the country whose streaming offers the user sees.
 *
 * A bottom sheet with the search field on top, the shape JustWatch, Google
 * Play's own country switcher and most sign-up forms use: a plain dropdown
 * of two hundred names cannot be searched, and the old dialog squeezed the
 * list into a small box. Flags make the list scannable before a letter is
 * typed, and the country in use (plus the phone's own, when it differs) sits
 * on top so the common case is one tap.
 *
 * Every country rather than a shortlist of the popular ones: a shortlist is a
 * judgement about whose custom matters, and the person it excludes is left
 * with an app that is quietly wrong for them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegionPickerDialog(
    currentRegion: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    // Built once: the list is the same for the life of the sheet, and
    // rebuilding it on every keystroke would sort two hundred strings through
    // a Collator for nothing.
    val regions = remember { Regions.all() }
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(regions, query) { Regions.search(regions, query) }
    val deviceRegion = LocalLocale.current.platformLocale.country
    val suggested = remember(regions, currentRegion, deviceRegion) {
        Regions.suggested(regions, currentRegion, deviceRegion)
    }
    val listState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    // Back to the top when the query changes, so a search never opens
    // scrolled past its own first result.
    LaunchedEffect(query) { listState.scrollToItem(0) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Straight to full height: the keyboard takes the bottom half, and a
        // half-open sheet would leave room for two rows.
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Text(
            stringResource(R.string.region_picker_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.region_search_hint)) },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_clear_search))
                    }
                }
            },
            singleLine = true,
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            shape = MaterialTheme.shapes.extraLarge,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Search,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )

        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
            // Only while not searching: once a letter is typed, the matches
            // are the whole answer, and a second copy of a row above them
            // would read as a duplicate.
            if (query.isBlank() && suggested.isNotEmpty()) {
                item(key = "suggested-header") { SectionLabel(stringResource(R.string.region_suggested)) }
                items(suggested, key = { "suggested-${it.code}" }) { region ->
                    RegionRow(region, region.code.equals(currentRegion, ignoreCase = true)) { onPick(region.code) }
                }
                item(key = "all-header") { SectionLabel(stringResource(R.string.region_all)) }
            }
            items(matches, key = { it.code }) { region ->
                RegionRow(region, region.code.equals(currentRegion, ignoreCase = true)) { onPick(region.code) }
            }
            if (matches.isEmpty()) {
                item(key = "none") {
                    Text(
                        stringResource(R.string.region_no_match, query.trim()),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun RegionRow(region: Regions.Region, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        leadingContent = {
            Text(
                Regions.flag(region.code),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        trailingContent = {
            if (selected) {
                Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            // Picking a row is the change: no confirm button for a decision
            // already made.
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected },
        content = { Text(region.name) },
    )
}

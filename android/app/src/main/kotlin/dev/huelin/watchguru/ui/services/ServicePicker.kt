package dev.huelin.watchguru.ui.services

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.StreamingServiceResponse
import dev.huelin.watchguru.data.matchingServices

/**
 * The search field above a list of services (#537), as on the other search
 * fields in the app: a magnifier, the hint, and a clear button once there is
 * something to clear.
 */
@Composable
fun ServiceSearchField(
    query: String,
    onQuery: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(stringResource(R.string.services_search)) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_clear_search))
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier = modifier.fillMaxWidth(),
    )
}

/** What a search that found nothing says, in place of an empty list. */
@Composable
fun NoServiceMatches(query: String, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.empty_search, query.trim()),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(16.dp),
    )
}

/**
 * Choosing one streaming service from a long list (#537): a sheet with a
 * search field and one radio row per service. A country's sixty services do
 * not fit a row of chips anybody can scroll through.
 *
 * @param noneLabel the "no service" row ("Any service"), or null when there is
 *                  no such choice. It is hidden while searching: it is not a
 *                  service anybody types the name of.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServicePickerSheet(
    title: String,
    noneLabel: String?,
    services: List<StreamingServiceResponse>,
    selected: Long?,
    onPick: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Straight to full height, as the recommend sheet opens: a list with
        // a search field above it has nothing to show at half height.
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        ServicePickerContent(title, noneLabel, services, selected, onPick)
    }
}

/**
 * The picker itself, for a sheet that is already open: the History editor
 * shows it in place of its own content rather than stacking a second sheet
 * on top of the first. There it passes [onBack], which puts a back arrow
 * before the title: swiping the sheet away would close the editor too.
 */
@Composable
fun ServicePickerContent(
    title: String,
    noneLabel: String?,
    services: List<StreamingServiceResponse>,
    selected: Long?,
    onPick: (Long?) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val hits = matchingServices(services, query)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = if (onBack == null) 16.dp else 4.dp, end = 16.dp),
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
        }
        ServiceSearchField(
            query = query,
            onQuery = { query = it },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (hits.isEmpty() && query.isNotBlank()) {
            NoServiceMatches(query)
        }
        LazyColumn(modifier = Modifier.selectableGroup()) {
            if (noneLabel != null && query.isBlank()) {
                item(key = "none") {
                    ServiceChoice(label = noneLabel, chosen = selected == null) { onPick(null) }
                }
            }
            items(hits, key = { it.id }) { service ->
                ServiceChoice(label = service.name, chosen = selected == service.id) { onPick(service.id) }
            }
        }
    }
}

@Composable
private fun ServiceChoice(label: String, chosen: Boolean, onClick: () -> Unit) {
    ListItem(
        leadingContent = { RadioButton(selected = chosen, onClick = null) },
        modifier = Modifier.selectable(selected = chosen, role = Role.RadioButton, onClick = onClick),
    ) { Text(label) }
}

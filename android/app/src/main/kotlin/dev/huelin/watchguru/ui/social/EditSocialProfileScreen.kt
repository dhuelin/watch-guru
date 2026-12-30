package dev.huelin.watchguru.ui.social

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.HandleCheckResponse
import dev.huelin.watchguru.api.models.Visibility
import dev.huelin.watchguru.data.SocialCodes
import dev.huelin.watchguru.data.socialCode
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditSocialProfileScreen(
    onBack: () -> Unit,
    viewModel: EditSocialProfileViewModel = hiltViewModel(),
) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val form by viewModel.form.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    val handleCheck by viewModel.handleCheck.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    var confirmingDiscard by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(saved) { if (saved) onBack() }

    // From the form collected above, so that this is looked at again with
    // every edit: a value read from the view model alone would not be.
    val changed = viewModel.hasChanges(form)

    // Back, by button or gesture, asks before throwing edits away.
    val leave: () -> Unit = {
        if (changed) {
            confirmingDiscard = true
        } else {
            onBack()
        }
    }
    // Only while there is something to lose, so predictive back still
    // previews the way out otherwise.
    BackHandler(enabled = !saved && changed) { confirmingDiscard = true }
    if (confirmingDiscard) {
        AlertDialog(
            onDismissRequest = { confirmingDiscard = false },
            title = { Text(stringResource(R.string.social_discard_title)) },
            confirmButton = {
                TextButton(onClick = { confirmingDiscard = false; onBack() }) {
                    Text(stringResource(R.string.social_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDiscard = false }) {
                    Text(stringResource(R.string.social_keep_editing))
                }
            },
        )
    }

    val current = (status as? UiState.Content)?.value
    val creating = current?.profile == null

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(if (creating) R.string.social_create_profile else R.string.social_edit_profile))
                },
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
        when (val state = status) {
            is UiState.Error -> ErrorView(state.failure, onRetry = viewModel::load, modifier = modifier)
            is UiState.Content -> {
                val needsAgreement = viewModel.needsAgreement(state.value)
                val code = failure?.socialCode
                Column(
                    modifier = modifier
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                ) {
                    OutlinedTextField(
                        value = form.handle,
                        onValueChange = viewModel::setHandle,
                        label = { Text(stringResource(R.string.social_handle_label)) },
                        prefix = { Text("@") },
                        supportingText = {
                            // What the server said about the handle as typed,
                            // read out once it arrives; the rule otherwise.
                            // Only the result is a live region, so typing
                            // does not make TalkBack read the rule each time.
                            val hint = when (handleCheck) {
                                HandleCheckResponse.Result.AVAILABLE ->
                                    stringResource(R.string.social_handle_available, form.handle)
                                HandleCheckResponse.Result.TAKEN ->
                                    stringResource(R.string.social_handle_taken_hint, form.handle)
                                HandleCheckResponse.Result.NOT_ALLOWED -> stringResource(R.string.social_handle_not_allowed)
                                HandleCheckResponse.Result.INVALID -> stringResource(R.string.social_handle_needs_letter)
                                HandleCheckResponse.Result.YOURS, HandleCheckResponse.Result.unknown_default_open_api, null -> null
                            }
                            if (hint != null) {
                                Text(
                                    hint,
                                    color = if (handleCheck == HandleCheckResponse.Result.AVAILABLE) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        androidx.compose.ui.graphics.Color.Unspecified
                                    },
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            } else {
                                Text(stringResource(R.string.social_handle_supporting))
                            }
                        },
                        isError = code == SocialCodes.HANDLE_TAKEN || code == SocialCodes.HANDLE_INVALID ||
                            handleCheck == HandleCheckResponse.Result.TAKEN ||
                            handleCheck == HandleCheckResponse.Result.NOT_ALLOWED ||
                            handleCheck == HandleCheckResponse.Result.INVALID,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = form.name,
                        onValueChange = viewModel::setName,
                        label = { Text(stringResource(R.string.social_name_label)) },
                        supportingText = { Text(stringResource(R.string.social_name_supporting)) },
                        isError = code == SocialCodes.NAME_INVALID,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )

                    Text(
                        text = stringResource(R.string.social_visibility_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp).semantics { heading() },
                    )
                    Column(Modifier.selectableGroup()) {
                        Visibility.entries.filter { it != Visibility.unknown_default_open_api }.forEach { option ->
                            VisibilityOption(
                                option = option,
                                selected = option == form.visibility,
                                onSelect = { viewModel.setVisibility(option) },
                            )
                        }
                    }
                    if (form.visibility == Visibility.unknown_default_open_api) {
                        Text(
                            text = stringResource(R.string.social_visibility_choose),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    // Opening up answers every waiting request at once; say so
                    // before it happens rather than after.
                    val pending = state.value.profile?.pendingRequests ?: 0
                    if (form.visibility == Visibility.EVERYONE && pending > 0 &&
                        state.value.profile?.visibility != Visibility.EVERYONE
                    ) {
                        Text(
                            text = pluralStringResource(R.plurals.social_everyone_accepts, pending, pending),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }

                    Text(
                        text = stringResource(R.string.social_watching_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp).semantics { heading() },
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = form.shareWatching,
                                role = Role.Switch,
                                onValueChange = viewModel::setShareWatching,
                            )
                            .padding(vertical = 8.dp),
                    ) {
                        Column(Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(stringResource(R.string.social_share_watching), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = stringResource(R.string.social_share_watching_detail),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = form.shareWatching, onCheckedChange = null)
                    }

                    Text(
                        text = stringResource(R.string.social_web_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp).semantics { heading() },
                    )
                    val webAvailable = form.visibility != Visibility.ONLY_ME
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = form.webProfile,
                                enabled = webAvailable,
                                role = Role.Switch,
                                onValueChange = viewModel::setWebProfile,
                            )
                            .padding(vertical = 8.dp),
                    ) {
                        // Material's disabled list item dims all of it, not only the switch.
                        val alpha = if (webAvailable) 1f else 0.38f
                        Column(Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(
                                stringResource(R.string.social_web_profile),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                            )
                            Text(
                                text = stringResource(
                                    if (webAvailable) R.string.social_web_profile_detail else R.string.social_web_profile_unavailable,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = form.webProfile, onCheckedChange = null, enabled = webAvailable)
                    }
                    // Once the page is saved as on, the link is one tap away.
                    val savedOwn = state.value.profile
                    if (form.webProfile && savedOwn != null && savedOwn.webProfile == true && !savedOwn.hidden) {
                        val context = LocalContext.current
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    onClickLabel = stringResource(R.string.social_share_profile),
                                    role = Role.Button,
                                ) { shareWebProfile(context, savedOwn.handle) }
                                .padding(vertical = 12.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Share,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 16.dp),
                            )
                            Column {
                                Text(stringResource(R.string.social_share_profile), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = webProfileAddress(savedOwn.handle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    if (needsAgreement) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 16.dp)
                                .toggleable(
                                    value = form.accepted,
                                    role = Role.Checkbox,
                                    onValueChange = viewModel::setAccepted,
                                ),
                        ) {
                            Checkbox(checked = form.accepted, onCheckedChange = null)
                            Text(
                                text = stringResource(R.string.social_accept_guidelines),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                        TextButton(onClick = { uriHandler.openUri(state.value.guidelinesUrl) }) {
                            Text(stringResource(R.string.social_read_guidelines))
                        }
                    }

                    failure?.let {
                        Text(
                            text = socialFailureMessage(it),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .padding(top = 16.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    Button(
                        onClick = viewModel::save,
                        enabled = !saving && form.complete(handleCheck) && (!needsAgreement || form.accepted),
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                    ) {
                        if (saving) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(if (creating) R.string.social_create_profile else R.string.action_save))
                        }
                    }
                }
            }
            else -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
    }
}

@Composable
private fun VisibilityOption(option: Visibility, selected: Boolean, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(stringResource(visibilityLabel(option)), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(
                    when (option) {
                        Visibility.ONLY_ME -> R.string.social_visibility_only_me_detail
                        Visibility.APPROVED -> R.string.social_visibility_approved_detail
                        Visibility.EVERYONE -> R.string.social_visibility_everyone_detail
                        Visibility.unknown_default_open_api -> R.string.needs_update
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

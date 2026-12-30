package dev.huelin.watchguru.ui.profile

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FavouriteTitleResponse
import dev.huelin.watchguru.api.models.UserResponse
import dev.huelin.watchguru.api.models.Visibility
import dev.huelin.watchguru.data.AccountIdentity
import dev.huelin.watchguru.data.Appearance
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.IconTile
import dev.huelin.watchguru.ui.components.InitialsAvatar
import dev.huelin.watchguru.ui.components.ProfileSkeleton
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.imports.BringHistoryDialog
import dev.huelin.watchguru.ui.share.ShareCard
import dev.huelin.watchguru.ui.share.rememberShareCardSharer
import dev.huelin.watchguru.ui.social.shareWebProfile
import dev.huelin.watchguru.ui.theme.TileColors

/**
 * The signed-in user's profile.
 *
 * What the person watches: the header, the figures, the favourite four and
 * the diary. Settings are one tap away behind the gear, in [SettingsScreen].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    onOpenHistory: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    onOpenTaste: () -> Unit,
    onOpenLibrary: () -> Unit,
    onEditFriendsProfile: () -> Unit,
    viewModel: ProfileViewModel = hiltViewModel(),
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val wallpaperColours by viewModel.wallpaperColours.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val diary by viewModel.diary.collectAsStateWithLifecycle()
    val favourites by viewModel.favourites.collectAsStateWithLifecycle()
    val friendsProfile by viewModel.friendsProfile.collectAsStateWithLifecycle()
    val favouritesEditor by viewModel.editor.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var editingName by rememberSaveable { mutableStateOf(false) }
    val nameError by viewModel.nameError.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // A viewing logged elsewhere belongs at the top of the diary, so the
    // summary is re-read on the way back rather than shown as it was before.
    ReloadOnReturn(viewModel::loadSummary)

    var bringingHistory by rememberSaveable { mutableStateOf(false) }
    if (bringingHistory) {
        BringHistoryDialog(
            onDismiss = {
                bringingHistory = false
                viewModel.loadSummary()
            },
            onSeeLibrary = onOpenLibrary,
        )
    }

    val nameErrorMessage = stringResource(R.string.error_name_update)
    LaunchedEffect(nameError) {
        if (nameError) {
            snackbarHostState.showSnackbar(nameErrorMessage)
            viewModel.dismissNameError()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tab_profile)) },
                // Settings behind a gear rather than under the profile: the
                // profile is about what the person watches, and settings are
                // visited rarely. The top bar is where people look for them.
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.title_settings))
                    }
                },
            )
        },
    ) { padding ->
        when (val state = profile) {
            is UiState.Content -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                // The whole header is the way to change the name: Google
                // and Apple hand one over only at sign-in, and when that one
                // is wrong or missing there is no other place to fix it.
                AccountHeader(state.value, onClick = { editingName = true })
                if (editingName) {
                    EditNameDialog(
                        current = state.value.displayName,
                        onDismiss = { editingName = false },
                        onSave = { name ->
                            editingName = false
                            viewModel.setDisplayName(name)
                        },
                    )
                }

                // The profile's web page, or the switch that makes one: until
                // now both were behind the Friends tab's menu (#455).
                // Not for "Only me", where the web page cannot be turned on.
                friendsProfile?.takeUnless { it.hidden || it.visibility == Visibility.ONLY_ME }?.let { own ->
                    if (own.webProfile == true) {
                        NavRow(
                            icon = Icons.Outlined.Share,
                            title = stringResource(R.string.social_share_profile),
                            supporting = null,
                            onClick = { shareWebProfile(context, own.handle) },
                            tint = TileColors.violet,
                        )
                    } else {
                        NavRow(
                            icon = Icons.Outlined.OpenInBrowser,
                            title = stringResource(R.string.social_web_profile),
                            supporting = null,
                            onClick = onEditFriendsProfile,
                            tint = TileColors.violet,
                        )
                    }
                }

                // Settings-screen grouping rather than a column of links: each
                // header names the question its rows answer, and Region sits
                // with My services because together they decide which offers
                // a title screen shows.
                // What the person has watched, before any settings: the
                // figures (opening the statistics) and the latest diary
                // entries (opening the whole history).
                // Not for a new account: four zeroes read as broken.
                val shownStats = stats?.takeIf { it.totalEpisodeViewings + it.totalMovieViewings > 0 }
                if (shownStats != null) {
                    ProfileStatsStrip(shownStats, onOpenStats = onOpenStats)
                } else {
                    NavRow(
                        icon = Icons.Outlined.BarChart,
                        title = stringResource(R.string.action_view_stats),
                        supporting = stringResource(R.string.profile_stats_detail),
                        onClick = onOpenStats,
                        tint = TileColors.blue,
                    )
                }

                // Hidden until read, so a slow or failed load shows nothing
                // rather than four empty slots that suggest none were chosen.
                favourites?.let { chosen ->
                    FavouritesHeader(chosen, onEdit = viewModel::editFavourites)
                    FavouriteFourRow(chosen, onOpenTitle = onOpenTitle, onEdit = viewModel::editFavourites)
                }
                favouritesEditor?.let { editor ->
                    FavouritesEditorDialog(
                        state = editor,
                        onToggle = viewModel::toggleFavourite,
                        onMove = viewModel::moveFavourite,
                        onRetry = viewModel::loadFavouriteChoices,
                        onSave = viewModel::saveFavourites,
                        onClose = viewModel::closeFavouritesEditor,
                        onDismissError = viewModel::dismissFavouritesError,
                    )
                }

                GroupHeader(stringResource(R.string.title_history))
                val entries = diary.orEmpty()
                entries.forEach { DiaryRow(it, onOpenTitle = onOpenTitle) }
                NavRow(
                    icon = Icons.Outlined.History,
                    title = stringResource(R.string.profile_history_all),
                    supporting = stringResource(R.string.profile_history_detail).takeIf { entries.isEmpty() },
                    onClick = onOpenHistory,
                    tint = TileColors.violet,
                )
                NavRow(
                    icon = Icons.Outlined.Swipe,
                    title = stringResource(R.string.taste_profile_row),
                    supporting = stringResource(R.string.taste_profile_row_detail),
                    onClick = onOpenTaste,
                    tint = TileColors.pink,
                )
                // Here as well as in Settings: whoever comes from another app
                // looks for it on the profile first (#455).
                NavRow(
                    icon = Icons.Outlined.FileDownload,
                    title = stringResource(R.string.bring_history_title),
                    supporting = stringResource(R.string.profile_import_detail),
                    onClick = { bringingHistory = true },
                    tint = TileColors.teal,
                )
            }

            // Appearance stays reachable when the profile cannot load: it is
            // kept on the phone, and being offline is no reason to be stuck
            // with a theme.
            is UiState.Error -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    // Scrolls, so a large font in landscape cannot squeeze the
                    // message and its Retry out of view.
                    .verticalScroll(rememberScrollState()),
            ) {
                ErrorView(
                    failure = state.failure,
                    onRetry = viewModel::load,
                    modifier = Modifier.heightIn(min = 320.dp),
                )
                AppearanceSection(
                    appearance = appearance,
                    onAppearance = viewModel::setAppearance,
                    wallpaperColours = wallpaperColours,
                    onWallpaperColours = viewModel::setWallpaperColours,
                )
            }

            is UiState.Loading -> ProfileSkeleton(Modifier.padding(padding))

            else -> Unit
        }
    }
}

/**
 * Who is signed in, and the way in to changing their name.
 *
 * The address is shown only when it is one the person would recognise. A
 * synthetic or relay address is a long string of hex under the name, which
 * reads as a bug, so it is replaced by how they signed in -- on Android that
 * is always Google, the only sign-in this app offers. An account the server
 * has no name for invites one instead of greeting the user as a stand-in.
 */
@Composable
private fun AccountHeader(user: UserResponse, onClick: () -> Unit) {
    val placeholder = AccountIdentity.isPlaceholderName(user.displayName)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                onClickLabel = stringResource(R.string.profile_edit_name),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InitialsAvatar(name = user.displayName, modifier = Modifier.clearAndSetSemantics {})
        Column(modifier = Modifier.padding(start = 14.dp).weight(1f)) {
            Text(
                if (placeholder) stringResource(R.string.profile_add_name) else user.displayName,
                style = MaterialTheme.typography.headlineSmall,
                color = if (placeholder) MaterialTheme.colorScheme.primary else Color.Unspecified,
            )
            Text(
                text = if (AccountIdentity.isRelayAddress(user.email)) {
                    stringResource(R.string.profile_signed_in_with_apple)
                } else {
                    user.email
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.Outlined.Edit,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Changes the account's name. Prefilled with the current one so a typo is a
 * small fix, but empty for the server's stand-in, which nobody wants to edit
 * around. Save stays off for a blank or over-long name.
 */
@Composable
private fun EditNameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var draft by rememberSaveable {
        mutableStateOf(if (AccountIdentity.isPlaceholderName(current)) "" else current)
    }
    val clean = AccountIdentity.cleanName(draft)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_name_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.edit_name_explainer),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(stringResource(R.string.edit_name_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { clean?.let(onSave) }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { clean?.let(onSave) }, enabled = clean != null) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** The favourites' group header, with Edit at its end like a settings section's action. */
@Composable
private fun FavouritesHeader(favourites: List<FavouriteTitleResponse>, onEdit: () -> Unit) {
    val sharer = rememberShareCardSharer()
    Row(
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 12.dp),
    ) {
        Text(
            text = stringResource(R.string.profile_favourites),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp)
                .semantics { heading() },
        )
        if (favourites.isNotEmpty()) {
            val card = ShareCard.Favourites(
                // "My", not the profile's own heading: the sharer is speaking.
                heading = stringResource(R.string.share_card_favourites_heading),
                titles = favourites.take(4).map { ShareCard.Poster(it.title, it.posterUrl) },
            )
            val message = stringResource(R.string.share_card_favourites_message)
            IconButton(onClick = { sharer.share(card, message) }, enabled = !sharer.busy) {
                // The image takes a moment: posters first, then the drawing.
                if (sharer.busy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share_card_favourites_share))
                }
            }
        }
        val label = stringResource(R.string.profile_favourites_edit_label)
        TextButton(onClick = onEdit, modifier = Modifier.semantics { contentDescription = label }) {
            Text(stringResource(R.string.profile_favourites_edit))
        }
    }
}

@Composable
internal fun GroupHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

/**
 * Light, dark or the phone's setting, and on Android 12+ whether to take the
 * wallpaper's colours.
 *
 * Three segments rather than a row that opens a dialog: there are only three
 * answers, and the current one should show without a tap.
 */
@Composable
internal fun AppearanceSection(
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
    wallpaperColours: Boolean,
    onWallpaperColours: (Boolean) -> Unit,
) {
    GroupHeader(stringResource(R.string.profile_group_appearance))
    AppearanceChoice(
        selected = appearance,
        onSelect = onAppearance,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ListItem(
            supportingContent = { Text(stringResource(R.string.appearance_wallpaper_colours_detail)) },
            trailingContent = {
                // The row toggles, so the switch itself takes no clicks:
                // two targets for one setting would read it twice to TalkBack.
                Switch(checked = wallpaperColours, onCheckedChange = null)
            },
            modifier = Modifier.toggleable(
                value = wallpaperColours,
                role = Role.Switch,
                onValueChange = onWallpaperColours,
            ),
            content = { Text(stringResource(R.string.appearance_wallpaper_colours)) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceChoice(
    selected: Appearance,
    onSelect: (Appearance) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = Appearance.entries
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
            ) {
                Text(
                    stringResource(
                        when (option) {
                            Appearance.SYSTEM -> R.string.appearance_system
                            Appearance.LIGHT -> R.string.appearance_light
                            Appearance.DARK -> R.string.appearance_dark
                        },
                    ),
                )
            }
        }
    }
}

/** A row that opens another screen: icon, title, what it is for, chevron. */
@Composable
internal fun NavRow(
    icon: ImageVector,
    title: String,
    supporting: String?,
    onClick: () -> Unit,
    tint: Color = TileColors.violet,
) {
    ListItem(
        supportingContent = supporting?.let { { Text(it) } },
        // A coloured tile rather than a bare outline icon, as in the system's
        // own Settings: the colour lets the eye find a row before reading it.
        leadingContent = { IconTile(icon = icon, tint = tint) },
        trailingContent = {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
        },
        onClick = onClick,
        content = { Text(title) },
    )
}

@StringRes
internal fun serverName(slug: String): Int = when (slug) {
    "jellyfin" -> R.string.server_name_jellyfin
    "emby" -> R.string.server_name_emby
    else -> R.string.server_name_plex
}

/** Null while unknown, so a row never claims a state it has not read. */
@Composable
internal fun connectionLabel(connected: Boolean?): String? = when (connected) {
    true -> stringResource(R.string.profile_connected)
    false -> stringResource(R.string.profile_not_connected)
    null -> null
}

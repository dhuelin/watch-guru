package dev.huelin.watchguru.ui.profile

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ads.AdsViewModel
import dev.huelin.watchguru.data.AppLanguage
import dev.huelin.watchguru.data.Regions
import dev.huelin.watchguru.ui.components.ConfirmDialog
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FormSkeleton
import dev.huelin.watchguru.ui.components.IconTile
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.findActivity
import dev.huelin.watchguru.ui.signin.SignInViewModel
import dev.huelin.watchguru.ui.sync.SyncViewModel
import dev.huelin.watchguru.ui.theme.TileColors

/**
 * Everything on the profile that is a setting rather than about what the
 * person watches: where to watch, connections, data, notifications, language,
 * appearance and the account. Opened from the gear on [ProfileScreen].
 *
 * Region is editable here, and this is the only place it can be changed. It is
 * not a cosmetic preference: it decides which streaming offers the title screen
 * shows, and every account starts on the server's default, which is the wrong
 * country for most people.
 *
 * [viewModel] is the profile's own instance, so a change made here is on the
 * profile on the way back without a second load. [signIn] is the
 * Activity-scoped instance passed down from `WatchGuruApp`: signing out has to
 * change the state the whole app is gated on.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenServer: (String) -> Unit,
    onOpenTrakt: () -> Unit,
    onOpenPlex: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenMyServices: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    signIn: SignInViewModel,
    viewModel: ProfileViewModel,
    ads: AdsViewModel = hiltViewModel(),
    sync: SyncViewModel = hiltViewModel(),
) {
    val unsynced by sync.pending.collectAsStateWithLifecycle()
    var confirmingSignOut by rememberSaveable { mutableStateOf(false) }
    val adsState by ads.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val connections by viewModel.connections.collectAsStateWithLifecycle()
    val notificationsReachable by viewModel.notificationsReachable.collectAsStateWithLifecycle()
    val accountError by signIn.accountError.collectAsStateWithLifecycle()
    val deletingAccount by signIn.deletingAccount.collectAsStateWithLifecycle()
    val regionError by viewModel.regionError.collectAsStateWithLifecycle()
    val savingRegion by viewModel.savingRegion.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val wallpaperColours by viewModel.wallpaperColours.collectAsStateWithLifecycle()
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    var choosingRegion by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    // Connections change on the screens this one opens, so their state is
    // re-read on the way back rather than shown as it was before.
    ReloadOnReturn(viewModel::loadConnections)

    LaunchedEffect(accountError) {
        accountError?.let {
            snackbarHostState.showSnackbar(resources.getString(it))
            signIn.dismissAccountError()
        }
    }

    val regionErrorMessage = stringResource(R.string.error_region_update)
    LaunchedEffect(regionError) {
        if (regionError) {
            snackbarHostState.showSnackbar(regionErrorMessage)
            viewModel.dismissRegionError()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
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
                GroupHeader(stringResource(R.string.where_to_watch))
                // The region is the one preference here that changes what the
                // app shows, so its value is the supporting line: the row says
                // which country it is set to without being opened.
                ListItem(
                    supportingContent = {
                        Text(
                            stringResource(
                                R.string.profile_region_value,
                                Regions.displayName(state.value.region),
                            ),
                        )
                    },
                    leadingContent = { IconTile(icon = Icons.Outlined.Public, tint = TileColors.green) },
                    trailingContent = {
                        if (savingRegion) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                        }
                    },
                    onClick = { choosingRegion = true },
                    enabled = !savingRegion,
                    content = { Text(stringResource(R.string.region_label)) },
                )
                NavRow(
                    icon = Icons.Outlined.LiveTv,
                    title = stringResource(R.string.action_my_services),
                    supporting = stringResource(R.string.profile_my_services_detail),
                    onClick = onOpenMyServices,
                    tint = TileColors.orange,
                )

                if (choosingRegion) {
                    RegionPickerDialog(
                        currentRegion = state.value.region,
                        onDismiss = { choosingRegion = false },
                        onPick = { code ->
                            choosingRegion = false
                            viewModel.setRegion(code)
                        },
                    )
                }

                // One row per server rather than a list behind another tap:
                // somebody who runs Jellyfin does not want to read about Plex.
                GroupHeader(stringResource(R.string.profile_group_connections))
                MEDIA_SERVERS.forEach { slug ->
                    NavRow(
                        icon = Icons.Outlined.Dns,
                        title = stringResource(serverName(slug)),
                        supporting = connectionLabel(connections[slug]),
                        // Plex opens its sign-in screen, which works without
                        // Plex Pass and offers the webhook one tap further in.
                        onClick = { if (slug == "plex") onOpenPlex() else onOpenServer(slug) },
                        tint = if (slug == "plex") TileColors.amber else TileColors.indigo,
                    )
                }
                NavRow(
                    icon = Icons.Outlined.Sync,
                    title = stringResource(R.string.title_trakt),
                    supporting = connectionLabel(connections[TRAKT]),
                    onClick = onOpenTrakt,
                    tint = TileColors.red,
                )

                // Below the connections rather than above them: a live
                // connection is the better answer for anyone who has one, and
                // a file import is what is left for everybody else.
                GroupHeader(stringResource(R.string.profile_group_data))
                NavRow(
                    icon = Icons.Outlined.FileDownload,
                    title = stringResource(R.string.action_import_history),
                    supporting = stringResource(R.string.profile_import_detail),
                    onClick = onOpenImport,
                    tint = TileColors.teal,
                )
                ExportDataRow()

                // Its own row rather than a switch here: there is a global
                // setting and one per series, and a list of series does not
                // belong on the profile screen.
                // Hidden while the server has no way to send to Android: it
                // would lead to switches that do nothing (#422).
                if (notificationsReachable) {
                    GroupHeader(stringResource(R.string.title_notifications))
                    NavRow(
                        icon = Icons.Outlined.Notifications,
                        title = stringResource(R.string.notifications_new_episodes),
                        supporting = stringResource(R.string.profile_notifications_detail),
                        onClick = onOpenNotifications,
                        tint = TileColors.pink,
                    )
                }

                // Android 13 and up keep a language per app in system
                // settings, and that is where this row goes: one answer the
                // system and the app share, rather than a second picker here
                // that could disagree with it. Below 13 there is no such
                // setting and the phone's language decides, so no row.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    GroupHeader(stringResource(R.string.profile_group_language))
                    NavRow(
                        icon = Icons.Outlined.Translate,
                        title = stringResource(R.string.profile_app_language),
                        supporting = AppLanguage.name(stringResource(R.string.content_language)),
                        onClick = { openAppLanguageSettings(context) },
                        tint = TileColors.teal,
                    )
                }

                AppearanceSection(
                    appearance = appearance,
                    onAppearance = viewModel::setAppearance,
                    wallpaperColours = wallpaperColours,
                    onWallpaperColours = viewModel::setWallpaperColours,
                )

                GroupHeader(stringResource(R.string.profile_group_privacy))
                CrashReportsRow()

                // Only where the law gives the user a say over ad consent
                // after the first answer (EEA, UK, Switzerland): Google's
                // consent tool decides, and elsewhere there is nothing to
                // change. The privacy policy points here.
                if (adsState.privacyOptionsRequired) {
                    NavRow(
                        icon = Icons.Outlined.PrivacyTip,
                        title = stringResource(R.string.action_ad_privacy),
                        supporting = stringResource(R.string.profile_ad_privacy_detail),
                        onClick = { ads.showPrivacyOptions(context.findActivity()) },
                        tint = TileColors.grey,
                    )
                }

                HelpSection(onOpenDiagnostics = onOpenDiagnostics)

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                ListItem(
                    leadingContent = {
                        Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null)
                    },
                    onClick = {
                        confirmingSignOut = true
                        // What waits is sent if it can be, and the question
                        // then has less to say.
                        if (unsynced > 0) sync.syncNow()
                    },
                    // The end of the deletion signs out anyway.
                    enabled = !deletingAccount,
                    content = { Text(stringResource(R.string.action_sign_out)) },
                )
                ListItem(
                    supportingContent = { Text(stringResource(R.string.delete_account_footer)) },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Outlined.DeleteForever,
                            contentDescription = null,
                            tint = if (deletingAccount) LocalContentColor.current else MaterialTheme.colorScheme.error,
                        )
                    },
                    trailingContent = if (deletingAccount) {
                        { CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp) }
                    } else {
                        null
                    },
                    onClick = { confirmingDelete = true },
                    enabled = !deletingAccount,
                    content = {
                        // One text that changes, so TalkBack says that it did.
                        Text(
                            text = stringResource(
                                if (deletingAccount) R.string.delete_account_running else R.string.action_delete_account,
                            ),
                            color = if (deletingAccount) Color.Unspecified else MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    },
                )

                Text(
                    text = stringResource(R.string.tmdb_attribution),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp),
                )
            }

            is UiState.Error -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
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

            else -> FormSkeleton(Modifier.padding(padding))
        }
    }

    // Deletes what has not been sent, so it says how much that is (#457).
    if (confirmingSignOut) {
        val stays = stringResource(R.string.sign_out_message)
        ConfirmDialog(
            title = stringResource(R.string.sign_out_title),
            text = if (unsynced == 0) stays
            else stays + " " + pluralStringResource(R.plurals.sign_out_unsynced, unsynced, unsynced),
            action = stringResource(R.string.action_sign_out),
            onConfirm = signIn::signOut,
            onDismiss = { confirmingSignOut = false },
            destructive = true,
        )
    }

    // Irreversible and cascading, so it asks first.
    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(R.string.delete_account_title)) },
            text = { Text(stringResource(R.string.delete_account_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingDelete = false
                        signIn.deleteAccount()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_delete_account),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/**
 * Opens this app's page under Settings, App languages.
 *
 * Falls back to the app's details page, which links to the same setting, on
 * the rare build that does not answer the direct intent.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun openAppLanguageSettings(context: Context) {
    val app = Uri.fromParts("package", context.packageName, null)
    try {
        context.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, app))
    } catch (e: ActivityNotFoundException) {
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)) }
    }
}

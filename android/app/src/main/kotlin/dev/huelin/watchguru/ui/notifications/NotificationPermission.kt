package dev.huelin.watchguru.ui.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.huelin.watchguru.R

/**
 * Whether Android lets this app notify, and the way to ask it.
 *
 * Android 13 and later ask the user once or twice and then stay silent;
 * before that the app is allowed from the start and can only be turned off in
 * Android's settings. Both end in [denied], where those settings are the only
 * way on.
 */
@Stable
class NotificationPermission internal constructor(private val context: Context) {

    var allowed by mutableStateOf(notificationsAllowed(context))
        private set

    /** Asked, and the answer was no. */
    var denied by mutableStateOf(false)
        internal set

    internal var launch: () -> Unit = {}
    internal var onAllowed: () -> Unit = {}
    private var then: (() -> Unit)? = null

    /** Does [then] at once when allowed, or as soon as the user says yes. */
    fun ask(then: () -> Unit = {}) {
        if (allowed) return then()
        this.then = then
        launch()
    }

    internal fun answered() {
        update()
        denied = !allowed
        if (allowed) then?.invoke()
        then = null
    }

    /** Android's settings are the other place this changes. */
    internal fun update() {
        val now = notificationsAllowed(context)
        val news = now && !allowed
        allowed = now
        if (now) denied = false
        // The moment the backend can be told about this phone, rather than
        // the next launch.
        if (news) onAllowed()
    }

    fun openAndroidSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        )
    }
}

private fun notificationsAllowed(context: Context) =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

/**
 * This screen's [NotificationPermission], which registers the phone once the
 * answer is yes.
 *
 * @param snackbar where a "no" is explained, with the way to Android's
 *   settings; null for a screen that says so itself
 */
@Composable
fun rememberNotificationPermission(
    snackbar: SnackbarHostState? = null,
    viewModel: NotificationAskViewModel = hiltViewModel(),
    onAllowed: () -> Unit = viewModel::register,
): NotificationPermission {
    val context = LocalContext.current
    val permission = remember(context) { NotificationPermission(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission.answered()
    }
    permission.launch = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
    permission.onAllowed = onAllowed
    LifecycleResumeEffect(permission) {
        permission.update()
        onPauseOrDispose {}
    }

    if (snackbar != null) {
        val message = stringResource(R.string.notifications_permission_denied)
        val action = stringResource(R.string.action_open_android_settings)
        LaunchedEffect(permission.denied) {
            if (!permission.denied) return@LaunchedEffect
            val result = snackbar.showSnackbar(
                message = message,
                actionLabel = action,
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            permission.denied = false
            if (result == SnackbarResult.ActionPerformed) permission.openAndroidSettings()
        }
    }
    return permission
}

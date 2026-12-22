package dev.huelin.watchguru.ui.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.AppUpdate
import dev.huelin.watchguru.data.UpdateNeed
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UpdateViewModel @Inject constructor(private val update: AppUpdate) : ViewModel() {
    val need: StateFlow<UpdateNeed> = update.need
    fun check() {
        viewModelScope.launch { update.checkIfDue() }
    }
    fun dismiss() = update.dismissRecommendation()
}

/**
 * Wraps the app (#327): below the minimum version only [UpdateRequiredScreen]
 * shows, because every other screen would fail one by one; below the
 * recommended version a dialog suggests updating, once per version.
 */
@Composable
fun UpdateGate(viewModel: UpdateViewModel, content: @Composable () -> Unit) {
    val need by viewModel.need.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.check() }
    val context = LocalContext.current

    when (val n = need) {
        is UpdateNeed.Required -> UpdateRequiredScreen(onUpdate = { openStore(context, n.storeUrl) })
        else -> content()
    }
    (need as? UpdateNeed.Recommended)?.let { recommended ->
        AlertDialog(
            onDismissRequest = viewModel::dismiss,
            title = { Text(stringResource(R.string.update_available_title)) },
            text = { Text(stringResource(R.string.update_available_body)) },
            confirmButton = {
                TextButton(onClick = {
                    openStore(context, recommended.storeUrl)
                    viewModel.dismiss()
                }) { Text(stringResource(R.string.action_update)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismiss) { Text(stringResource(R.string.action_not_now)) }
            },
        )
    }
}

@Composable
fun UpdateRequiredScreen(onUpdate: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Outlined.SystemUpdate,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(R.string.update_required_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.update_required_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            Button(onClick = onUpdate) { Text(stringResource(R.string.action_update)) }
        }
    }
}

/** The Play Store app when there is one, else the web page. */
private fun openStore(context: Context, url: String) {
    val uri = url.toUri()
    val playId = uri.getQueryParameter("id")
    val market = if (uri.host == "play.google.com" && playId != null) "market://details?id=$playId".toUri() else uri
    if (tryOpen(context, market)) return
    if (market != uri) tryOpen(context, uri)
}

/** False when nothing on the phone can open it (no store, no browser): never a crash. */
private fun tryOpen(context: Context, uri: android.net.Uri): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
}

package dev.huelin.watchguru.ui.profile

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.apis.ExportControllerApi
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.apiCall
import dev.huelin.watchguru.ui.components.IconTile
import dev.huelin.watchguru.ui.theme.TileColors
import java.io.File
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody

/**
 * Settings → Data → Export my data (#329): the account's history, library,
 * lists and ratings as a ZIP of CSV files, handed to the share sheet so it can
 * go to Files, Drive, a mail or another app. iOS has the same row
 * (ExportDataRow.swift).
 */
@HiltViewModel
class ExportDataViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: ExportControllerApi,
) : ViewModel() {

    sealed interface State {
        data object Idle : State
        data object Working : State
        data class Ready(val file: Uri) : State
        data class Failed(val reason: Reason) : State

        enum class Reason { TOO_SOON, OFFLINE, OTHER }
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    fun export() {
        if (_state.value == State.Working) return
        _state.value = State.Working
        viewModelScope.launch {
            _state.value = when (val result = apiCall { api.exportMyData() }) {
                // A full disk or a cleared cache must not crash the app.
                is ApiResult.Success -> try {
                    State.Ready(save(result.value))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    State.Failed(State.Reason.OTHER)
                }
                is ApiResult.Failure -> State.Failed(
                    when {
                        result is ApiResult.Failure.Unexpected && result.status == 429 -> State.Reason.TOO_SOON
                        result is ApiResult.Failure.Offline -> State.Reason.OFFLINE
                        else -> State.Reason.OTHER
                    },
                )
            }
        }
    }

    fun done() {
        _state.value = State.Idle
    }

    /** In the cache, under a folder the FileProvider shares; older exports go. */
    private suspend fun save(body: ResponseBody): Uri = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "exports").apply { mkdirs() }
        directory.listFiles()?.forEach { it.delete() }
        val file = File(directory, "watch-guru-export-${LocalDate.now()}.zip")
        // Written off the main thread.
        body.use { response -> file.outputStream().use { response.byteStream().copyTo(it) } }
        FileProvider.getUriForFile(context, "${context.packageName}.sharecards", file)
    }
}

@Composable
internal fun ExportDataRow(viewModel: ExportDataViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val title = stringResource(R.string.export_data)

    LaunchedEffect(state) {
        val ready = state as? ExportDataViewModel.State.Ready ?: return@LaunchedEffect
        share(context, ready.file, title)
        viewModel.done()
    }

    ListItem(
        onClick = viewModel::export,
        content = { Text(title) },
        supportingContent = { Text(stringResource(R.string.export_data_detail)) },
        leadingContent = { IconTile(icon = Icons.Outlined.FileUpload, tint = TileColors.blue) },
        trailingContent = {
            if (state == ExportDataViewModel.State.Working) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        },
    )

    (state as? ExportDataViewModel.State.Failed)?.let { failed ->
        AlertDialog(
            onDismissRequest = viewModel::done,
            title = { Text(stringResource(R.string.export_data_failed)) },
            text = {
                Text(
                    stringResource(
                        when (failed.reason) {
                            ExportDataViewModel.State.Reason.TOO_SOON -> R.string.export_data_too_soon
                            ExportDataViewModel.State.Reason.OFFLINE -> R.string.export_data_offline
                            ExportDataViewModel.State.Reason.OTHER -> R.string.social_action_failed
                        },
                    ),
                )
            },
            confirmButton = { TextButton(onClick = viewModel::done) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

private fun share(context: Context, file: Uri, title: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/zip")
        .putExtra(Intent.EXTRA_STREAM, file)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        // Every device has a share target; nothing to do without one.
    }
}

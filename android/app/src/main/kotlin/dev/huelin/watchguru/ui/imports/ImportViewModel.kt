package dev.huelin.watchguru.ui.imports

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.api.models.CommitImport
import dev.huelin.watchguru.api.models.ImportPreviewResponse
import dev.huelin.watchguru.api.models.ImportResultResponse
import dev.huelin.watchguru.api.models.ImportRowResponse
import dev.huelin.watchguru.api.models.ImportSelection
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ImportFile
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.data.UsageEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import javax.inject.Inject

/**
 * Where an import is up to.
 *
 * Four states rather than a pile of booleans, because they are genuinely
 * exclusive: a file cannot be being read while a preview is on screen, and the
 * result replaces the preview rather than sitting underneath it.
 */
sealed interface ImportStage {
    /** Nothing chosen yet. What the screen opens on. */
    data object Choosing : ImportStage
    data object Reading : ImportStage
    /** A big file being matched in batches: rows done, rows in the file. */
    data class Matching(val done: Int, val total: Int) : ImportStage
    data class Previewing(val preview: ImportPreviewResponse) : ImportStage
    data class Committing(
        val preview: ImportPreviewResponse,
        /** Rows sent so far and rows to send, when it goes in several slices. */
        val done: Int = 0,
        val total: Int = 0,
    ) : ImportStage
    data class Finished(val result: ImportResultResponse) : ImportStage
}

/** What the selected rows add up to, shown in place of a list of them. */
data class ImportSummary(val episodes: Int, val shows: Int, val titles: Int, val watchlist: Int, val lists: Int = 0) {
    val isEmpty: Boolean get() = episodes == 0 && titles == 0 && watchlist == 0 && lists == 0
}

/**
 * The list a row goes on (#256), or null for any other row. The server
 * marks such a row "list:<name, percent-encoded>:<ref>"; it records no
 * viewing.
 */
fun importListName(sourceRef: String): String? {
    if (!sourceRef.startsWith(LIST_REF_PREFIX)) return null
    val end = sourceRef.indexOf(':', LIST_REF_PREFIX.length)
    if (end < 0) return null
    return runCatching {
        java.net.URLDecoder.decode(sourceRef.substring(LIST_REF_PREFIX.length, end), "UTF-8").trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}

private const val LIST_REF_PREFIX = "list:"

/**
 * Counts only rows still selected, so switching one off in the list shows in
 * the totals at once. A "watchlist:" reference is the server's mark for a row
 * that adds to the Watchlist and records no viewing.
 */
fun importSummary(rows: List<ImportRowResponse>, chosen: Map<String, Long>): ImportSummary {
    var episodes = 0
    var titles = 0
    var watchlist = 0
    var lists = 0
    val shows = HashSet<Long>()
    for (row in rows) {
        val titleId = chosen[row.sourceRef] ?: continue
        when {
            row.sourceRef.startsWith("watchlist:") -> watchlist++
            importListName(row.sourceRef) != null -> lists++
            row.episodeId != null -> {
                episodes++
                shows += titleId
            }
            else -> titles++
        }
    }
    return ImportSummary(episodes = episodes, shows = shows.size, titles = titles, watchlist = watchlist, lists = lists)
}

/**
 * Reading somebody's history in from a file they exported somewhere else.
 *
 * The two server calls are deliberately two: the preview writes nothing to the
 * user's library, and the commit writes only the rows still selected when they
 * pressed the button. That is the whole reason the selection lives here rather
 * than being inferred at send time -- an import the user did not get to
 * disagree with is worse than no import, because undoing four hundred wrong
 * rows by hand is the worst first hour this app could offer.
 */
@HiltViewModel
class ImportViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    @ApplicationContext private val context: Context,
    private val analytics: Analytics,
    private val profileEvents: ProfileEvents,
) : ViewModel() {

    private val _stage = MutableStateFlow<ImportStage>(ImportStage.Choosing)
    val stage: StateFlow<ImportStage> = _stage.asStateFlow()

    /**
     * Every row that will be sent, and the title it will be recorded against.
     *
     * A row is included exactly when it has an entry here, so a matched row
     * turned off and an ambiguous row never resolved are the same thing to the
     * commit -- which is what stops an unresolved row being sent against a
     * title the app picked and the user never saw.
     */
    private val _chosen = MutableStateFlow<Map<String, Long>>(emptyMap())
    val chosen: StateFlow<Map<String, Long>> = _chosen.asStateFlow()

    private val _error = MutableStateFlow<ImportError?>(null)
    val error: StateFlow<ImportError?> = _error.asStateFlow()

    /** What went wrong, in terms the screen turns into a sentence. */
    enum class ImportError { UNREADABLE, TOO_LARGE, PREVIEW_FAILED, MATCHING_STOPPED, COMMIT_FAILED, COMMIT_PARTIAL }

    fun fileChosen(uri: Uri) {
        viewModelScope.launch {
            _stage.value = ImportStage.Reading
            val file = read(uri)
            if (file == null) {
                _stage.value = ImportStage.Choosing
                return@launch
            }
            var result = repository.previewImport(file, fileName(uri), stepwise = true)
            // A big file comes back a batch at a time. The server holds it, so
            // each next batch is a small request, and it ends the batches
            // itself once one settles nothing. The cap is only a backstop.
            var batches = 0
            while (result is ApiResult.Success && batches < MAX_BATCHES) {
                val continuation = result.value.continuation ?: break
                val pending = result.value.pendingRows ?: break
                if (pending <= 0) break
                batches++
                val total = result.value.totalRows ?: pending
                _stage.value = ImportStage.Matching(done = total - pending, total = total)
                result = repository.continueImportPreview(continuation)
                if (result is ApiResult.Failure) return@launch matchingStopped()
            }
            if (result is ApiResult.Success) {
                if (result.value.continuation != null) {
                    val total = result.value.totalRows ?: result.value.rows.size
                    _stage.value = ImportStage.Matching(done = total, total = total)
                }
                result = repository.withAllRows(result.value)
                if (result is ApiResult.Failure) return@launch matchingStopped()
            }
            when (result) {
                is ApiResult.Success -> {
                    _chosen.value = result.value.rows
                        .filter { it.status == ImportRowResponse.Status.MATCHED && it.titleId != null }
                        .associate { it.sourceRef to it.titleId!! }
                    _stage.value = ImportStage.Previewing(result.value)
                    analytics.log(UsageEvent.importStarted(UsageEvent.ImportSource.of(result.value.source.value)))
                }
                is ApiResult.Failure -> {
                    _error.value = ImportError.PREVIEW_FAILED
                    _stage.value = ImportStage.Choosing
                    analytics.log(UsageEvent.errorShown(UsageEvent.ErrorArea.IMPORT))
                }
            }
        }
    }

    /** Usually a server restart, which loses the kept file. */
    private fun matchingStopped() {
        _error.value = ImportError.MATCHING_STOPPED
        _stage.value = ImportStage.Choosing
        analytics.log(UsageEvent.errorShown(UsageEvent.ErrorArea.IMPORT))
    }

    /** Turns a resolved row off, or back on against the title it resolved to. */
    fun toggle(row: ImportRowResponse) {
        val titleId = _chosen.value[row.sourceRef]
        _chosen.value = if (titleId != null) {
            _chosen.value - row.sourceRef
        } else {
            val resolved = row.titleId ?: row.candidates.firstOrNull()?.titleId ?: return
            _chosen.value + (row.sourceRef to resolved)
        }
    }

    /**
     * Settles an ambiguous row on one of the candidates.
     *
     * Choosing also selects the row: somebody who has just said *that one* has
     * said everything a second tap would say.
     */
    fun choose(row: ImportRowResponse, titleId: Long) {
        _chosen.value = _chosen.value + (row.sourceRef to titleId)
    }

    fun commit() {
        val previewing = _stage.value as? ImportStage.Previewing ?: return
        val selections = previewing.preview.rows.mapNotNull { row ->
            val titleId = _chosen.value[row.sourceRef] ?: return@mapNotNull null
            ImportSelection(
                sourceRef = row.sourceRef,
                titleId = titleId,
                episodeId = row.episodeId,
                // Which episode, for a series picked by hand: only the server
                // can find it, now that it knows the series (#445).
                seasonNumber = row.seasonNumber,
                episodeNumber = row.episodeNumber,
                episodeName = row.episodeName,
                rating = row.rating,
                titleText = row.titleText,
                watchedAt = row.watchedAt,
            )
        }
        if (selections.isEmpty()) return
        val source = UsageEvent.ImportSource.of(previewing.preview.source.value)

        viewModelScope.launch {
            _stage.value = ImportStage.Committing(previewing.preview)
            try {
                // In slices: a TV Time history is ten thousand episodes, more than
                // the server takes in one request. Each row is written on its own
                // and a repeat is a no-op, so a slice that fails after others
                // landed can simply be tried again with the same file.
                var imported = 0
                var skipped = 0
                var failed = 0
                val problems = mutableListOf<String>()
                var sent = 0
                for (slice in selections.chunked(COMMIT_SLICE)) {
                    _stage.value = ImportStage.Committing(previewing.preview, done = sent, total = selections.size)
                    when (val result = repository.commitImport(CommitImport(rows = slice))) {
                        is ApiResult.Success -> {
                            imported += result.value.imported
                            skipped += result.value.skipped
                            failed += result.value.failed
                            // A series can go on in the next slice, and what to do
                            // about the failed ones is said once, at the end.
                            problems.removeAll(result.value.problems)
                            problems += result.value.problems
                            sent += slice.size
                        }
                        is ApiResult.Failure -> {
                            if (sent == 0) {
                                _error.value = ImportError.COMMIT_FAILED
                                _stage.value = previewing
                            } else {
                                _error.value = ImportError.COMMIT_PARTIAL
                                _stage.value = ImportStage.Finished(
                                    ImportResultResponse(failed = failed, imported = imported, problems = problems, skipped = skipped),
                                )
                            }
                            analytics.log(UsageEvent.importFailed(source))
                            return@launch
                        }
                    }
                }
                _stage.value = ImportStage.Finished(
                    ImportResultResponse(failed = failed, imported = imported, problems = problems, skipped = skipped),
                )
                analytics.log(UsageEvent.importFinished(source, imported))
            } finally {
                // However it ended, and also when the screen was left half
                // way: rows may have landed, and Up Next and the Library
                // must not go on showing what was there before.
                profileEvents.watchesChanged()
            }
        }
    }

    /** Back to the start, for a second file. */
    fun startOver() {
        _chosen.value = emptyMap()
        _stage.value = ImportStage.Choosing
    }

    fun dismissError() {
        _error.value = null
    }

    /**
     * Reads the whole file as text, or records why it could not.
     *
     * The length is checked here rather than left to the server so an
     * oversized export is refused before it is uploaded over a phone
     * connection. The limit is the server's own, so nothing this passes is
     * rejected on arrival for being too long.
     */
    private suspend fun read(uri: Uri): ImportFile? = withContext(Dispatchers.IO) {
        try {
            val stream = context.contentResolver.openInputStream(uri)
            if (stream == null) {
                _error.value = ImportError.UNREADABLE
                return@withContext null
            }
            // Not a byte more than could still be within the limit: a video
            // picked by mistake must not fill the memory first.
            val bytes = stream.use { it.readAtMost(MAX_BYTES) }
            // "PK\u0003\u0004": a ZIP (Letterboxd's export) whatever its name
            // says. It goes up as base64, a third bigger, which is what the
            // server's limit counts.
            val zip = bytes != null && bytes.size >= 4 && bytes[0] == 0x50.toByte() &&
                bytes[1] == 0x4B.toByte() && bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
            when {
                bytes == null -> {
                    _error.value = ImportError.TOO_LARGE
                    null
                }
                zip && (bytes.size + 2) / 3 * 4 > MAX_CONTENT -> {
                    _error.value = ImportError.TOO_LARGE
                    null
                }
                zip -> ImportFile.Zip(bytes)
                else -> {
                    val text = bytes.toString(Charsets.UTF_8)
                    if (text.length > MAX_CONTENT) {
                        _error.value = ImportError.TOO_LARGE
                        null
                    } else {
                        ImportFile.Text(text)
                    }
                }
            }
        } catch (e: Exception) {
            // A document provider that has gone away, a revoked permission, a
            // file that is not there any more: all one thing to somebody who
            // just picked it out of a list.
            _error.value = ImportError.UNREADABLE
            null
        }
    }

    /**
     * The picked file's own name, which the server needs: Letterboxd's
     * watchlist.csv has the columns of its watched.csv.
     */
    private suspend fun fileName(uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        } catch (e: Exception) {
            null
        }
    }

    private companion object {
        /** Matches the server's own cap on a preview body. */
        const val MAX_CONTENT = 10_000_000

        /** The most bytes that many characters can take: three each in UTF-8. */
        const val MAX_BYTES = 3 * MAX_CONTENT

        /**
         * Rows per commit request. Small enough that one finishes well inside
         * the 30-second read timeout on the server's single shared CPU.
         */
        const val COMMIT_SLICE = 250

        /** A backstop on preview batches; the server normally ends them first. */
        const val MAX_BATCHES = 200
    }
}

/** All of this stream, or null when it holds more than [limit] bytes. */
internal fun InputStream.readAtMost(limit: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count < 0) return out.toByteArray()
        if (out.size() + count > limit) return null
        out.write(buffer, 0, count)
    }
}

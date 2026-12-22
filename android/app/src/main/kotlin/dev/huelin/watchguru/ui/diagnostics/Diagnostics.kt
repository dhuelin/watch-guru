package dev.huelin.watchguru.ui.diagnostics

import android.net.Uri
import androidx.annotation.StringRes
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.api.models.SyncRunResponse
import dev.huelin.watchguru.data.ApiLog
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * What the Diagnostics screen (#323) shows, and the plain text report built
 * from it for support. Pure, so it is tested on a plain JVM; the facts come
 * from [DiagnosticsViewModel].
 */
object Diagnostics {

    const val SUPPORT_ADDRESS = "support@moonwiselabs.com"
    const val TAPS_TO_UNLOCK = 7
    const val PRIVACY_POLICY = "https://dhuelin.github.io/watch-guru/PRIVACY.html"
    const val WEBSITE = "https://watchguru.moonwiselabs.com"

    /** Debug builds always show Diagnostics; release builds once unlocked. */
    val alwaysAvailable: Boolean get() = BuildConfig.DEBUG

    /** "1.2.0 (45)". */
    val versionAndBuild: String get() = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    /**
     * One line of the screen and of the report. [name], when set, is shown
     * instead of [title]: a brand name, which no language translates.
     */
    data class Row(@StringRes val title: Int, val value: Value, val name: String? = null) {
        sealed interface Value {
            /** Shown as it is: versions, ids, times, codes. */
            data class Text(val text: String) : Value

            /** A word that is translated on screen and English in the report. */
            data class Word(@StringRes val word: Int) : Value
        }

        constructor(@StringRes title: Int, text: String) : this(title, Value.Text(text))
    }

    data class Group(@StringRes val title: Int, val rows: List<Row>)

    /**
     * The report as plain text: groups, then the recent requests. [english]
     * turns a string resource into its English text: support reads one
     * language.
     */
    fun report(
        groups: List<Group>,
        requests: List<ApiLog.Entry>,
        english: (Int) -> String,
        now: Instant = Instant.now(),
    ): String = buildString {
        append("Watch Guru diagnostics, ").append(timestamp(now)).append('\n')
        for (group in groups) {
            append("\n## ").append(english(group.title)).append('\n')
            for (row in group.rows) {
                val title = row.name ?: english(row.title)
                val value = when (val v = row.value) {
                    is Row.Value.Text -> v.text
                    is Row.Value.Word -> english(v.word)
                }
                append(title).append(": ").append(value).append('\n')
            }
        }
        append("\n## Recent requests (newest first)\n")
        if (requests.isEmpty()) append("none\n")
        requests.forEach { append(requestLine(it)).append('\n') }
    }.trimEnd()

    fun requestLine(entry: ApiLog.Entry): String =
        "${time(entry.at)} ${entry.method} ${entry.path} ${entry.status ?: "no answer"} ${duration(entry.milliseconds)}"

    /** "120 ms": a unit symbol, the same in every language. */
    fun duration(milliseconds: Long): String = "$milliseconds ms"

    /** ISO 8601 in UTC, the time the server's logs use. */
    fun timestamp(at: Instant): String = DateTimeFormatter.ISO_INSTANT.format(at.truncatedTo(ChronoUnit.SECONDS))

    /** The time of day in UTC, as in the server's logs. */
    fun time(at: Instant): String =
        DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC).format(at)

    /**
     * "partial 2026-12-22T10:00:00Z, 12/0/3": the last sync's outcome and its
     * imported, skipped and failed counts. Never its error message, which
     * names titles and servers.
     */
    fun lastRun(runs: List<SyncRunResponse>): String {
        val run = runs.maxByOrNull { it.startedAt } ?: return "no sync yet"
        val at = timestamp((run.finishedAt ?: run.startedAt).toInstant())
        return "${run.status.value.lowercase()} $at, ${run.itemsImported}/${run.itemsSkipped}/${run.itemsFailed}"
    }

    /** A mailto: link to support. */
    fun mail(subject: String, body: String): Uri = Uri.parse(mailto(subject, body))

    /**
     * Every character outside the unreserved set is encoded, so a report
     * with `&` or `=` arrives whole.
     */
    fun mailto(subject: String, body: String): String =
        "mailto:$SUPPORT_ADDRESS?subject=${encode(subject)}&body=${encode(body)}"

    private fun encode(text: String): String = buildString {
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt().toChar()
            if (byte >= 0 && (c.isLetterOrDigit() || c in "-._~")) {
                append(c)
            } else {
                append('%').append("%02X".format(byte.toInt() and 0xFF))
            }
        }
    }

    /** The short block at the end of every support mail. */
    fun mailFooter(system: String, device: String): String =
        "--\nWatch Guru $versionAndBuild\n$system, $device"
}

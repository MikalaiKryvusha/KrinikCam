/**
 * FileLogger — writes log lines to a rotating daily file on external storage.
 *
 * Log location: <app-external-files>/logs/kcam_YYYY-MM-DD.log
 * Retention: 7 days (older files deleted on init).
 * Format: [HH:mm:ss.SSS] [LEVEL] [TAG] message (\n throwable stacktrace if present)
 *
 * The log file can be shared via ShareLogAction — useful for remote debugging.
 * Related: KLog (caller), ShareLogAction (share intent), LoggingModule (init)
 */

package com.kriniks.kcam.core.logging

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FileLogger @Inject constructor(
    private val context: Context,
) {
    // One writer per singleton. File I/O stays off the caller's thread. [NOT-TESTED]
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val logDir: File
        get() = File(context.getExternalFilesDir(null), "logs").also { it.mkdirs() }

    private fun logFile(day: LocalDate) = File(logDir, "kcam_$day.log")

    init {
        pruneOldLogs()
    }

    fun log(level: LogLevel, tag: String, msg: String, t: Throwable? = null) {
        val at = LocalDateTime.now()
        scope.launch {
            try {
                writeLogRecord(at, level, tag, msg, t) { day, text ->
                    logFile(day).appendText(text)
                }
            } catch (_: Exception) {
                // Never crash the app due to logging failure
            }
        }
    }

    /** Returns a content:// URI suitable for sharing via Intent.ACTION_SEND */
    fun shareIntent(): Intent {
        val day = LocalDate.now()
        val file = logFile(day)
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "KrinikCam log $day")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Delete log files older than 7 days */
    private fun pruneOldLogs() {
        scope.launch {
            val cutoff = System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L
            logDir.listFiles()
                ?.filter { it.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }
    }
}

private val logTime = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

/** Use the event time even if a queued write runs after midnight. See LogRecordTest. */
internal fun writeLogRecord(
    at: LocalDateTime,
    level: LogLevel,
    tag: String,
    msg: String,
    error: Throwable?,
    append: (LocalDate, String) -> Unit,
) {
    val line = "[${at.format(logTime)}] [${level.name.padEnd(5)}] [$tag] $msg\n"
    val record = if (error == null) line else line + error.stackTraceToString() + "\n"
    append(at.toLocalDate(), record)
}

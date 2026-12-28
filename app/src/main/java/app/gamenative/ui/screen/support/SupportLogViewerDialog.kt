package app.gamenative.ui.screen.support

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.ui.component.dialog.CrashLogDialog
import app.gamenative.ui.util.SnackbarManager
import app.gamenative.utils.DebugReportUtils
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SupportLogViewerDialog(
    file: File,
    title: String = file.name,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loadingText = stringResource(R.string.support_log_loading)
    val saveErrorText = stringResource(R.string.support_log_save_failed)
    val logText by produceState(initialValue = loadingText, key1 = file.absolutePath, key2 = file.lastModified()) {
        value = withContext(Dispatchers.IO) { DebugReportUtils.readLogTextForViewer(file) }
    }
    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        DebugReportUtils.copyLogTextToStream(file, out)
                    } ?: error("Could not open destination stream")
                }.isSuccess
            }
            if (!saved) {
                SnackbarManager.show(saveErrorText)
            }
        }
    }

    CrashLogDialog(
        visible = true,
        fileName = title,
        fileText = logText,
        onSave = { saveLauncher.launch(suggestedLogFileName(title)) },
        onDismissRequest = onDismiss,
    )
}

internal fun suggestedLogFileName(rawName: String): String {
    val base = if (rawName.endsWith(".gz", ignoreCase = true)) {
        rawName.dropLast(3)
    } else {
        rawName
    }.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "game_log" }
    return if (base.endsWith(".log", ignoreCase = true) || base.endsWith(".txt", ignoreCase = true)) {
        base
    } else {
        "$base.txt"
    }
}

internal fun formatLogTimestamp(context: Context, timestampMs: Long): String {
    val absolute = DateUtils.formatDateTime(
        context,
        timestampMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
    val relative = DateUtils.getRelativeTimeSpanString(
        timestampMs,
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
    return "$absolute ($relative)"
}

internal fun formatLogSize(context: Context, sizeBytes: Long): String =
    Formatter.formatShortFileSize(context, sizeBytes.coerceAtLeast(0L))

internal fun runLogSourceLabel(context: Context, source: DebugReportUtils.RunLogSource): String =
    context.getString(
        when (source) {
            DebugReportUtils.RunLogSource.DEBUG_SESSION -> R.string.support_log_source_debug_session
            DebugReportUtils.RunLogSource.WINE_DEBUG_LOG -> R.string.support_log_source_wine_debug
            DebugReportUtils.RunLogSource.DIAGNOSTICS_LOG -> R.string.support_log_source_diagnostics
        },
    )

internal fun gameSourceLabel(source: GameSource): String = when (source) {
    GameSource.STEAM -> "Steam"
    GameSource.GOG -> "GOG"
    GameSource.EPIC -> "Epic"
    GameSource.AMAZON -> "Amazon"
    GameSource.EA -> "EA"
    GameSource.UBISOFT -> "Ubisoft"
    GameSource.CUSTOM_GAME -> "Custom"
}

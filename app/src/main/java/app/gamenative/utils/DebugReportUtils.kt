package app.gamenative.utils

import android.content.Context
import android.os.Build
import app.gamenative.BuildConfig
import app.gamenative.api.AiAgentModels
import app.gamenative.filedetect.GameFileDetection
import app.gamenative.html5.diag.Html5DebugRun
import app.gamenative.ui.screen.support.SupportComponentApplier
import app.gamenative.ui.screen.support.SupportGameFiles
import app.gamenative.ui.screen.support.SupportPatchApplier
import app.gamenative.ui.screen.support.SupportSuggestionApplier
import com.winlator.core.GPUInformation
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

object DebugReportUtils {

    enum class RunLogSource {
        DEBUG_SESSION,
        WINE_DEBUG_LOG,
        DIAGNOSTICS_LOG,
    }

    data class LatestRunLog(
        val appId: String,
        val source: RunLogSource,
        val timestampMs: Long,
        val displayName: String,
        val reportDir: File?,
        val primaryLogFile: File,
        val sizeBytes: Long,
        val attachedParts: List<String>,
    )

    data class PreparedReport(
        val header: JSONObject,
        val attachments: AiAgentModels.DiagnosticAttachments,
        val latestLog: LatestRunLog?,
    )

    private const val HEADER_FILE = "header.json"
    private const val LOG_FILE = "log.gz"
    private const val PERF_FILE = "perf.json"
    private const val LOGCAT_FILE = "logcat.gz"
    const val CPU_PROFILE_FILE = "cpu_profile.json"
    const val EXIT_TRACE_FILE = "exit_trace.txt"
    private const val CONTAINER_LOG_FILE = "container_log.gz"
    private const val GAME_LOG_FILE = "game_log.gz"
    private const val DXVK_LOG_FILE = "dxvk_log.gz"
    private const val EXIT_WINDOW_MS = 48L * 60 * 60 * 1000
    private const val RECENT_LOG_WINDOW_MS = 2L * 60 * 60 * 1000
    private const val MAX_PACKAGED_FILES = 8
    private const val MAX_SCAN_DEPTH = 3
    private const val TAR_BLOCK_SIZE = 512
    private const val TAR_NAME_LIMIT = 100

    private val CONTAINER_LINE_KEYWORDS = listOf(
        "box64", "fex", "fexcore", "dynarec", "vulkan", "vk_", "turnip", "adreno",
        "freedreno", "wrapper", "mesa", "zink", "vortek", "dxvk", "vkd3d", "loader",
        "err:module", "err:ntdll", "wineboot", "esync", "fsync", "proton", "gamescope",
        "container",
    )

    private val WELL_KNOWN_GAME_LOGS = setOf(
        "player.log",
        "player-prev.log",
        "output_log.txt",
        "crash.log",
        "crash_log.txt",
        "error.log",
        "debug.log",
        "game.log",
        "ue4.log",
        "cef.log",
    )

    private val UNSAFE_TAR_NAME_CHARS = Regex("""[\\:*?"<>|\u0000-\u001f\u007f]""")

    /** Reports built at startup from debug runs the previous process never finished (see [recoverInterruptedRuns]). */
    @Volatile
    var recovery: Deferred<List<String>>? = null

    // Recovery may run in a background process Android restarts on its own (a service), which can die before
    // the user opens the app; the offer therefore also lives on disk until a view model picks it up.
    private fun pendingOfferFile(context: Context): File = File(context.filesDir, "exit_info/pending_offer")

    fun takePendingOffer(context: Context): String? {
        val file = pendingOfferFile(context)
        val appId = try { file.takeIf { it.exists() }?.readText()?.trim() } catch (e: Exception) { null }
        file.delete()
        return appId?.takeIf { it.isNotEmpty() }
    }

    @Volatile
    private var logcatProcess: Process? = null
    private val pendingReports = ConcurrentHashMap<String, Deferred<File?>>()
    private const val LOG_HEAD_BYTES = 1L * 1024 * 1024
    private const val LOG_TAIL_BYTES = 7L * 1024 * 1024
    private const val LOG_MAX_BYTES = LOG_HEAD_BYTES + LOG_TAIL_BYTES

    fun registerPendingReport(appId: String, deferred: Deferred<File?>) {
        pendingReports[appId] = deferred
        deferred.invokeOnCompletion {
            pendingReports.remove(appId, deferred)
        }
    }

    suspend fun awaitPendingReport(appId: String): File? = pendingReports[appId]?.await()

    fun reportsDir(context: Context): File =
        File(context.getExternalFilesDir(null), "debug_reports")

    fun wineLogFile(context: Context, appId: String): File =
        File(context.getExternalFilesDir(null), "wine_logs/debug_run_$appId.log")

    fun wineDebugLogFile(context: Context): File =
        File(context.getExternalFilesDir(null), "wine_logs/wine_debug.log")

    fun wineDebugMetaFile(context: Context): File =
        File(context.getExternalFilesDir(null), "wine_logs/wine_debug.meta")

    fun recordWineDebugLogOwner(context: Context, appId: String) {
        runCatching {
            val meta = wineDebugMetaFile(context)
            meta.parentFile?.mkdirs()
            meta.writeText(
                JSONObject()
                    .put("appId", appId)
                    .put("updatedAt", System.currentTimeMillis())
                    .toString(),
            )
        }.onFailure { e ->
            Timber.w(e, "DebugReportUtils: Failed to record wine_debug.log owner for %s", appId)
        }
    }

    fun readWineDebugLogOwner(context: Context): String? = runCatching {
        val meta = wineDebugMetaFile(context)
        if (!meta.isFile) return@runCatching null
        JSONObject(meta.readText()).optString("appId", "").trim().ifEmpty { null }
    }.getOrNull()

    fun pruneOldReports(context: Context, appId: String, keep: Int = 2) {
        if (keep < 0) return
        val prefix = "${appId}_"
        val dirs = reportsDir(context).listFiles()
            ?.filter { dir ->
                dir.isDirectory &&
                    dir.name.startsWith(prefix) &&
                    dir.name.removePrefix(prefix).toLongOrNull() != null
            }
            ?.sortedByDescending { it.name.removePrefix(prefix).toLong() }
            ?: return
        dirs.drop(keep).forEach { dir ->
            runCatching { dir.deleteRecursively() }
                .onFailure { e -> Timber.w(e, "DebugReportUtils: Failed to prune old report %s", dir.name) }
        }
    }

    fun dxvkLogDir(context: Context, appId: String): File =
        File(com.winlator.xenvironment.ImageFs.find(context).rootDir, "usr/tmp/dxvk_$appId")

    fun prepareDxvkLogDir(context: Context, appId: String): File? = runCatching {
        val dir = dxvkLogDir(context, appId)
        if (dir.exists()) dir.deleteRecursively()
        if (dir.mkdirs() || dir.isDirectory) dir else null
    }.onFailure { e ->
        Timber.w(e, "DebugReportUtils: Failed to prepare DXVK log dir for %s", appId)
    }.getOrNull()

    fun headerFile(reportDir: File): File = File(reportDir, HEADER_FILE)

    fun logFile(reportDir: File): File = File(reportDir, LOG_FILE)

    fun perfFile(reportDir: File): File = File(reportDir, PERF_FILE)

    fun logcatFile(reportDir: File): File = File(reportDir, LOGCAT_FILE)

    fun cpuProfileFile(reportDir: File): File = File(reportDir, CPU_PROFILE_FILE)

    fun cpuProfileBeside(perfFile: File?): File? =
        perfFile?.parentFile?.let { cpuProfileFile(it) }?.takeIf { it.exists() }

    fun exitTraceFile(reportDir: File): File = File(reportDir, EXIT_TRACE_FILE)

    fun exitTraceBeside(logFile: File?): File? =
        logFile?.parentFile?.let { exitTraceFile(it) }?.takeIf { it.exists() && it.length() > 0L }

    fun containerLogFile(reportDir: File): File = File(reportDir, CONTAINER_LOG_FILE)

    fun gameLogFile(reportDir: File): File = File(reportDir, GAME_LOG_FILE)

    fun dxvkLogFile(reportDir: File): File = File(reportDir, DXVK_LOG_FILE)

    fun attachmentsIn(reportDir: File): AiAgentModels.DiagnosticAttachments =
        AiAgentModels.DiagnosticAttachments.of(
            AiAgentModels.DiagnosticAttachmentKind.LOG to logFile(reportDir),
            AiAgentModels.DiagnosticAttachmentKind.CONTAINER_LOG to containerLogFile(reportDir),
            AiAgentModels.DiagnosticAttachmentKind.GAME_LOG to gameLogFile(reportDir),
            AiAgentModels.DiagnosticAttachmentKind.DXVK_LOG to dxvkLogFile(reportDir),
            AiAgentModels.DiagnosticAttachmentKind.PERF to perfFile(reportDir),
            AiAgentModels.DiagnosticAttachmentKind.CPU_PROFILE to cpuProfileFile(reportDir),
            AiAgentModels.DiagnosticAttachmentKind.LOGCAT to logcatFile(reportDir),
            AiAgentModels.DiagnosticAttachmentKind.EXIT_TRACE to exitTraceFile(reportDir),
        )

    private fun rawLogcatFile(context: Context, appId: String): File =
        File(context.getExternalFilesDir(null), "wine_logs/debug_run_$appId.logcat")

    fun startLogcatCapture(context: Context, appId: String) {
        stopLogcatCapture()
        try {
            val out = rawLogcatFile(context, appId)
            out.parentFile?.mkdirs()
            if (out.exists()) out.delete()
            Runtime.getRuntime().exec(arrayOf("logcat", "-c")).waitFor()
            logcatProcess = ProcessBuilder("logcat", "-v", "threadtime")
                .redirectOutput(out)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            Timber.e(e, "DebugReportUtils: Failed to start logcat capture")
            logcatProcess = null
        }
    }

    fun stopLogcatCapture() {
        logcatProcess?.let {
            try {
                it.destroy()
            } catch (_: Exception) {
            }
        }
        logcatProcess = null
    }

    fun readHeader(reportDir: File): JSONObject? = try {
        val file = headerFile(reportDir)
        if (file.exists()) JSONObject(file.readText()) else null
    } catch (e: Exception) {
        Timber.e(e, "DebugReportUtils: Failed to read header from $reportDir")
        null
    }

    private fun applyMetadataToHeader(
        header: JSONObject,
        issueText: String,
        intent: String? = null,
        goals: List<String> = emptyList(),
        symptoms: List<String> = emptyList(),
    ) {
        header.put("issueText", issueText)
        val cleanIntent = intent?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanIntent != null) header.put("intent", cleanIntent) else header.remove("intent")
        val cleanGoals = goals.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanGoals.isNotEmpty()) header.put("goals", JSONArray(cleanGoals)) else header.remove("goals")
        val cleanSymptoms = symptoms.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanSymptoms.isNotEmpty()) header.put("symptoms", JSONArray(cleanSymptoms)) else header.remove("symptoms")
    }

    fun writeReportMetadata(
        reportDir: File,
        issueText: String,
        intent: String? = null,
        goals: List<String> = emptyList(),
        symptoms: List<String> = emptyList(),
    ): Boolean {
        return try {
            val header = readHeader(reportDir) ?: return false
            applyMetadataToHeader(header, issueText, intent, goals, symptoms)
            headerFile(reportDir).writeText(header.toString())
            true
        } catch (e: Exception) {
            Timber.e(e, "DebugReportUtils: Failed to write report metadata to $reportDir")
            false
        }
    }

    fun writeIssueText(reportDir: File, issueText: String): Boolean =
        writeReportMetadata(reportDir, issueText)

    fun newestReport(context: Context, appId: String): File? {
        val prefix = "${appId}_"
        return reportsDir(context).listFiles()
            ?.filter { dir ->
                dir.isDirectory &&
                    dir.name.startsWith(prefix) &&
                    dir.name.removePrefix(prefix).toLongOrNull() != null &&
                    headerFile(dir).exists() &&
                    attachmentsIn(dir).hasAny()
            }
            ?.maxByOrNull { it.name.removePrefix(prefix).toLong() }
    }

    suspend fun findLatestRunLog(context: Context, appId: String): LatestRunLog? = withContext(Dispatchers.IO) {
        runCatching { awaitPendingReport(appId) }
        val leftover = wineLogFile(context, appId)
        if (leftover.isFile && leftover.length() > 0L) {
            runCatching { createPendingReport(context, appId, interrupted = true) }
                .onFailure { e -> Timber.w(e, "DebugReportUtils: Failed to finalize leftover log for %s", appId) }
        }

        val candidates = mutableListOf<LatestRunLog>()

        val debugDir = newestReport(context, appId)
        if (debugDir != null) {
            val attachments = attachmentsIn(debugDir)
            val primary = logFile(debugDir).takeIf { it.isFile && it.length() > 0L }
                ?: attachments.existing().values.firstOrNull()
            if (primary != null) {
                val parsedTs = debugDir.name.removePrefix("${appId}_").toLongOrNull()
                val timestampMs = if (parsedTs != null && parsedTs > 0L) parsedTs else primary.lastModified()
                candidates += LatestRunLog(
                    appId = appId,
                    source = RunLogSource.DEBUG_SESSION,
                    timestampMs = timestampMs,
                    displayName = primary.name,
                    reportDir = debugDir,
                    primaryLogFile = primary,
                    sizeBytes = primary.length(),
                    attachedParts = attachments.partNames(),
                )
            }
        }

        val wineDebugFile = wineDebugLogFile(context)
        if (wineDebugFile.isFile && wineDebugFile.length() > 0L) {
            val owner = readWineDebugLogOwner(context)
            val hasMeta = wineDebugMetaFile(context).exists()
            val includeWineDebug = owner == appId || (!hasMeta && debugDir == null)
            if (includeWineDebug) {
                candidates += LatestRunLog(
                    appId = appId,
                    source = RunLogSource.WINE_DEBUG_LOG,
                    timestampMs = wineDebugFile.lastModified(),
                    displayName = wineDebugFile.name,
                    reportDir = null,
                    primaryLogFile = wineDebugFile,
                    sizeBytes = wineDebugFile.length(),
                    attachedParts = listOf(DebugRunParams.ATTACH_LOG),
                )
            }
        }

        val diagFile = runCatching { DiagnosticsLog.file(context, appId) }.getOrNull()
        if (diagFile != null && diagFile.isFile && diagFile.length() > 0L) {
            candidates += LatestRunLog(
                appId = appId,
                source = RunLogSource.DIAGNOSTICS_LOG,
                timestampMs = diagFile.lastModified(),
                displayName = diagFile.name,
                reportDir = null,
                primaryLogFile = diagFile,
                sizeBytes = diagFile.length(),
                attachedParts = listOf(DebugRunParams.ATTACH_CONTAINER_LOG),
            )
        }

        candidates.maxByOrNull { it.timestampMs }
    }

    fun readLogTextForViewer(file: File, maxBytes: Long = 256L * 1024L): String {
        if (!file.isFile) return "File not found: ${file.name}"
        val limit = maxBytes.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        return try {
            if (file.name.endsWith(".gz", ignoreCase = true)) {
                val ring = ByteArray(limit)
                var writePos = 0
                var totalRead = 0L
                val chunk = ByteArray(16 * 1024)
                GZIPInputStream(file.inputStream().buffered()).use { gzip ->
                    while (true) {
                        val read = gzip.read(chunk)
                        if (read <= 0) break
                        totalRead += read
                        if (read >= limit) {
                            System.arraycopy(chunk, read - limit, ring, 0, limit)
                            writePos = 0
                        } else {
                            val firstPart = minOf(read, limit - writePos)
                            System.arraycopy(chunk, 0, ring, writePos, firstPart)
                            val remaining = read - firstPart
                            if (remaining > 0) {
                                System.arraycopy(chunk, firstPart, ring, 0, remaining)
                            }
                            writePos = (writePos + read) % limit
                        }
                    }
                }
                val truncated = totalRead > limit
                val tail = if (!truncated) {
                    ring.copyOf(totalRead.toInt())
                } else {
                    ByteArray(limit).also { out ->
                        val tailLen = limit - writePos
                        System.arraycopy(ring, writePos, out, 0, tailLen)
                        System.arraycopy(ring, 0, out, tailLen, writePos)
                    }
                }
                formatViewerText(tail, truncated, (totalRead - limit).coerceAtLeast(0L))
            } else {
                val len = file.length()
                val truncated = len > limit
                val tail = readFileTailBytes(file, minOf(len, limit.toLong()))
                formatViewerText(tail, truncated, (len - limit).coerceAtLeast(0L))
            }
        } catch (e: Exception) {
            Timber.w(e, "DebugReportUtils: Failed to read log for viewer: %s", file.name)
            "Failed to read log ${file.name}: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun formatViewerText(bytes: ByteArray, truncated: Boolean, truncatedBytes: Long): String {
        val raw = String(bytes, StandardCharsets.UTF_8)
        if (!truncated) return raw
        val newlineIndex = raw.indexOf('\n')
        val body = if (newlineIndex >= 0 && newlineIndex + 1 < raw.length) raw.substring(newlineIndex + 1) else raw
        return "[... $truncatedBytes bytes truncated ...]\n$body"
    }

    fun copyLogTextToStream(file: File, out: OutputStream) {
        if (file.name.endsWith(".gz", ignoreCase = true)) {
            GZIPInputStream(file.inputStream().buffered()).use { it.copyTo(out) }
        } else {
            file.inputStream().buffered().use { it.copyTo(out) }
        }
        out.flush()
    }

    fun deleteReport(reportDir: File) {
        reportDir.deleteRecursively()
    }

    /**
     * A debug run leaves wine_logs/debug_run_<appId>.log on disk and only [createPendingReport] removes it,
     * so a leftover at process start means the last process died mid-run (the game took the app down).
     * Build the report from what survived; the header carries Android's exit record and `interrupted`.
     */
    suspend fun recoverInterruptedRuns(context: Context): List<String> = withContext(Dispatchers.IO) {
        val dir = File(context.getExternalFilesDir(null), "wine_logs")
        val leftovers = dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("debug_run_") && it.name.endsWith(".log") && it.length() > 0L }
            ?: emptyList()
        val recovered = mutableListOf<String>()
        for (log in leftovers) {
            val appId = log.name.removePrefix("debug_run_").removeSuffix(".log")
            val created = try {
                createPendingReport(context, appId, interrupted = true)
            } catch (e: Exception) {
                Timber.w(e, "DebugReportUtils: failed to recover interrupted run for %s", appId)
                null
            }
            if (created != null) {
                Timber.w("DebugReportUtils: recovered interrupted debug run for %s -> %s", appId, created.name)
                recovered += appId
            }
        }
        recovered.firstOrNull()?.let { appId ->
            try {
                pendingOfferFile(context).apply { parentFile?.mkdirs() }.writeText(appId)
            } catch (e: Exception) {
                Timber.w(e, "DebugReportUtils: failed to persist the recovery offer")
            }
        }
        recovered
    }

    suspend fun createPendingReport(context: Context, appId: String, interrupted: Boolean = false): File? = withContext(Dispatchers.IO) {
        var reportDir: File? = null
        var claimedLog: File? = null
        val wineLog = wineLogFile(context, appId)
        val dxvkDir = dxvkLogDir(context, appId)
        // a recovered run belongs to a dead process: leave any live run's sampler and logcat capture alone
        val perf = if (interrupted) null else PerfSampler.stop()
        if (!interrupted) stopLogcatCapture()
        try {
            if (!wineLog.exists() || wineLog.length() == 0L) {
                Timber.w("DebugReportUtils: No debug run log found for $appId")
                Html5DebugRun.clearSidecar(context, appId)
                return@withContext null
            }

            awaitStableSize(wineLog)

            val dir = File(reportsDir(context), "${appId}_${System.currentTimeMillis()}")
            reportDir = dir
            dir.mkdirs()

            claimedLog = File(dir, "raw.log")
            if (!wineLog.renameTo(claimedLog)) {
                val sizeBefore = wineLog.length()
                wineLog.copyTo(claimedLog, overwrite = true)
                if (wineLog.length() == sizeBefore) {
                    wineLog.delete()
                }
            }

            compressLog(claimedLog, logFile(dir))
            val header = buildHeader(context, appId, DebugRunParamsHolder.get(appId), interrupted)
            if (interrupted) header.put("interrupted", true)
            Html5DebugRun.applyToHeader(context, appId, header)
            val exits = AppExitRecorder.recentExits(context, System.currentTimeMillis() - EXIT_WINDOW_MS)
            if (exits.isNotEmpty()) {
                header.put("appExits", JSONArray(exits))
                exits.asSequence().filter { it.optBoolean("hard") }.mapNotNull { AppExitRecorder.traceFor(context, it) }.firstOrNull()
                    ?.let { trace ->
                        try {
                            trace.copyTo(exitTraceFile(dir), overwrite = true)
                        } catch (e: Exception) {
                            Timber.w(e, "DebugReportUtils: Failed to copy exit trace")
                        }
                    }
            }
            if (perf != null) {
                perfFile(dir).writeText(perf.perf.toString())
                header.put("perf", perf.verdict)
                perf.cpuProfile?.let { profile ->
                    try {
                        cpuProfileFile(dir).writeText(profile.toString())
                    } catch (e: Exception) {
                        Timber.w(e, "DebugReportUtils: Failed to write cpu profile")
                    }
                }
            }
            val rawLogcat = rawLogcatFile(context, appId)
            if (rawLogcat.exists() && rawLogcat.length() > 0L) {
                compressLog(rawLogcat, logcatFile(dir))
            }
            rawLogcat.delete()

            val nowMs = System.currentTimeMillis()
            packageContainerLog(context, appId, header, claimedLog, dir)
            packageDxvkLogs(context, appId, dxvkDir, nowMs, dir)
            packageGameLogs(context, appId, dxvkDir, nowMs, dir)

            headerFile(dir).writeText(header.toString())
            claimedLog.delete()
            Html5DebugRun.clearSidecar(context, appId)
            pruneOldReports(context, appId)

            dir
        } catch (e: Exception) {
            Timber.e(e, "DebugReportUtils: Failed to create pending report for $appId")
            claimedLog?.takeIf { it.exists() && !wineLog.exists() }?.renameTo(wineLog)
            reportDir?.deleteRecursively()
            null
        } finally {
            runCatching { if (dxvkDir.exists()) dxvkDir.deleteRecursively() }
            DebugRunParamsHolder.clear(appId)
        }
    }

    private fun packageContainerLog(
        context: Context,
        appId: String,
        header: JSONObject,
        claimedLog: File,
        reportDir: File,
    ) {
        val temp = File(reportDir, "container_raw.log")
        runCatching {
            val configs = header.optJSONObject("configs")
            temp.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                writer.write("=== GameNative Container Boot Summary ===\n")
                writer.write("appId=$appId\n")
                if (configs != null) {
                    listOf(
                        "wineVersion",
                        "emulator",
                        "fexcoreVersion",
                        "box64Version",
                        "graphicsDriver",
                        "graphicsDriverVersion",
                        "graphicsDriverConfig",
                        "dxwrapper",
                        "dxwrapperConfig",
                        "screenSize",
                        "envVars",
                    ).forEach { key ->
                        val value = configs.optString(key, "").trim()
                        if (value.isNotEmpty()) writer.write("$key=$value\n")
                    }
                }
                header.optJSONObject("runParams")?.let { runParams ->
                    writer.write("runParams=$runParams\n")
                }
                writer.write("\n=== Filtered Runtime Log ===\n")
                if (claimedLog.isFile && claimedLog.length() > 0L) {
                    claimedLog.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                        lines.forEach { line ->
                            val lower = line.lowercase(Locale.ROOT)
                            if (CONTAINER_LINE_KEYWORDS.any { it in lower }) {
                                writer.write(line)
                                writer.write("\n")
                            }
                        }
                    }
                }
                val diagFile = runCatching { DiagnosticsLog.file(context, appId) }.getOrNull()
                if (diagFile != null && diagFile.isFile && diagFile.length() > 0L) {
                    writer.write("\n=== wrapper_diag ===\n")
                    appendTailText(diagFile, writer, 2L * 1024 * 1024)
                }
            }
            packageLogsToGzipOrTarGz(listOf("container.log" to temp), containerLogFile(reportDir))
        }.onFailure { e ->
            Timber.w(e, "DebugReportUtils: Failed to package container log for %s", appId)
        }
        temp.delete()
    }

    private fun appendTailText(source: File, writer: java.io.Writer, maxBytes: Long) {
        val len = source.length()
        if (len <= maxBytes) {
            source.bufferedReader(StandardCharsets.UTF_8).use { it.copyTo(writer) }
            return
        }
        writer.write("[... ${len - maxBytes} bytes truncated ...]\n")
        val tail = readFileTailBytes(source, maxBytes)
        writer.write(String(tail, StandardCharsets.UTF_8))
    }

    private fun isDxvkLogName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower == "vkd3d-proton.log" ||
            lower.endsWith("_d3d11.log") ||
            lower.endsWith("_d3d9.log") ||
            lower.endsWith("_dxgi.log")
    }

    private fun packageDxvkLogs(
        context: Context,
        appId: String,
        dxvkDir: File,
        nowMs: Long,
        reportDir: File,
    ) {
        runCatching {
            val cutoff = nowMs - RECENT_LOG_WINDOW_MS
            val seen = mutableSetOf<String>()
            val collected = mutableListOf<Pair<String, File>>()
            if (dxvkDir.isDirectory) {
                dxvkDir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L }
                    ?.sortedByDescending { it.lastModified() }
                    ?.forEach { file ->
                        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                        if (seen.add(canonical)) collected += file.name to file
                    }
            }
            val installRoot = runCatching { SupportGameFiles.installRoot(context, appId) }.getOrNull()
            if (installRoot != null && installRoot.isDirectory) {
                scanLogs(installRoot, maxDepth = 2, cutoffMs = cutoff) { file, _ ->
                    isDxvkLogName(file.name)
                }.forEach { file ->
                    val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                    if (seen.add(canonical)) {
                        val rel = runCatching { file.relativeTo(installRoot).path }.getOrDefault(file.name)
                        collected += rel to file
                    }
                }
            }
            val bounded = collected.sortedByDescending { it.second.lastModified() }.take(MAX_PACKAGED_FILES)
            if (bounded.isNotEmpty()) {
                packageLogsToGzipOrTarGz(bounded, dxvkLogFile(reportDir))
            }
        }.onFailure { e ->
            Timber.w(e, "DebugReportUtils: Failed to package DXVK logs for %s", appId)
        }
    }

    private fun packageGameLogs(
        context: Context,
        appId: String,
        dxvkDir: File,
        nowMs: Long,
        reportDir: File,
    ) {
        runCatching {
            val roots = runCatching { SupportGameFiles.roots(context, appId) }.getOrNull() ?: return@runCatching
            val cutoff = nowMs - RECENT_LOG_WINDOW_MS
            val dxvkCanonical = runCatching { dxvkDir.canonicalPath }.getOrNull()
            val scanRoots = buildList {
                add("install" to roots.install)
                roots.userHome?.let { home ->
                    add("LocalLow" to File(home, "AppData/LocalLow"))
                    add("Local" to File(home, "AppData/Local"))
                    add("Roaming" to File(home, "AppData/Roaming"))
                }
            }
            val seen = mutableSetOf<String>()
            val collected = mutableListOf<Pair<String, File>>()
            for ((label, root) in scanRoots) {
                if (!root.isDirectory) continue
                scanLogs(root, maxDepth = MAX_SCAN_DEPTH, cutoffMs = cutoff) { file, relPath ->
                    if (isDxvkLogName(file.name)) return@scanLogs false
                    val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                    if (dxvkCanonical != null && canonical.startsWith(dxvkCanonical)) return@scanLogs false
                    val lowerName = file.name.lowercase(Locale.ROOT)
                    val lowerRel = relPath.lowercase(Locale.ROOT).replace('\\', '/')
                    lowerName in WELL_KNOWN_GAME_LOGS ||
                        (lowerName.endsWith(".log") && (lowerRel.contains("/saved/logs/") || lowerRel.contains("/logs/") || lowerRel.startsWith("logs/")))
                }.forEach { file ->
                    val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                    if (seen.add(canonical)) {
                        val rel = runCatching { file.relativeTo(root).path }.getOrDefault(file.name)
                        collected += "$label/$rel" to file
                    }
                }
            }
            val bounded = collected.sortedByDescending { it.second.lastModified() }.take(MAX_PACKAGED_FILES)
            if (bounded.isNotEmpty()) {
                packageLogsToGzipOrTarGz(bounded, gameLogFile(reportDir))
            }
        }.onFailure { e ->
            Timber.w(e, "DebugReportUtils: Failed to package game logs for %s", appId)
        }
    }

    private fun scanLogs(
        root: File,
        maxDepth: Int,
        cutoffMs: Long,
        predicate: (file: File, relPath: String) -> Boolean,
    ): List<File> {
        val matches = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (child.isDirectory) {
                    if (depth < maxDepth) walk(child, depth + 1)
                } else if (child.isFile && child.length() > 0L && child.lastModified() >= cutoffMs) {
                    val rel = runCatching { child.relativeTo(root).path }.getOrDefault(child.name)
                    if (predicate(child, rel)) matches += child
                }
            }
        }
        walk(root, 0)
        return matches
    }

    fun packageLogsToGzipOrTarGz(
        entries: List<Pair<String, File>>,
        destination: File,
        maxUncompressedBytes: Long = LOG_MAX_BYTES,
    ): Boolean {
        val valid = entries.filter { (_, file) -> file.isFile && file.length() > 0L }
        if (valid.isEmpty() || maxUncompressedBytes <= 0L) return false
        destination.parentFile?.mkdirs()
        if (valid.size == 1) {
            compressLog(valid.single().second, destination, maxUncompressedBytes)
            return destination.isFile && destination.length() > 0L
        }

        // Allocate budgets smallest-first so small logs stay intact and large logs keep their tails.
        val sortedBySize = valid.mapIndexed { idx, pair -> idx to pair.second.length() }.sortedBy { it.second }
        val allocations = LongArray(valid.size)
        var remainingBudget = maxUncompressedBytes
        var remainingCount = sortedBySize.size
        for ((idx, fileSize) in sortedBySize) {
            val share = if (remainingCount > 0) remainingBudget / remainingCount else 0L
            val alloc = minOf(fileSize, share).coerceAtLeast(0L)
            allocations[idx] = alloc
            remainingBudget -= alloc
            remainingCount--
        }

        val usedNames = mutableSetOf<String>()
        GZIPOutputStream(destination.outputStream().buffered()).use { gzip ->
            valid.forEachIndexed { idx, (rawName, file) ->
                val alloc = allocations[idx]
                if (alloc <= 0L) return@forEachIndexed
                val safeName = uniqueTarEntryName(rawName, usedNames)
                val payload = readTailPreservingPayload(file, alloc)
                writeTarHeader(gzip, safeName, payload.size.toLong(), file.lastModified() / 1000L)
                gzip.write(payload)
                val pad = (TAR_BLOCK_SIZE - (payload.size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE
                if (pad > 0) gzip.write(ByteArray(pad))
            }
            gzip.write(ByteArray(TAR_BLOCK_SIZE * 2))
        }
        return destination.isFile && destination.length() > 0L
    }

    private fun readTailPreservingPayload(file: File, maxBytes: Long): ByteArray {
        val len = file.length()
        if (len <= maxBytes) {
            return readFileTailBytes(file, len)
        }
        val marker = "[... ${len - maxBytes} bytes truncated ...]\n".toByteArray(StandardCharsets.UTF_8)
        if (maxBytes <= marker.size + 32L) {
            return readFileTailBytes(file, maxBytes)
        }
        val tailLen = maxBytes - marker.size
        val tail = readFileTailBytes(file, tailLen)
        return marker + tail
    }

    private fun readFileTailBytes(file: File, byteCount: Long): ByteArray {
        val count = byteCount.coerceAtLeast(0L).toInt()
        if (count == 0) return ByteArray(0)
        val out = ByteArray(count)
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            val start = (len - count).coerceAtLeast(0L)
            raf.seek(start)
            var offset = 0
            while (offset < count) {
                val read = raf.read(out, offset, count - offset)
                if (read <= 0) break
                offset += read
            }
            return if (offset == count) out else out.copyOf(offset)
        }
    }

    private fun sanitizeTarEntryName(rawName: String): String {
        val segments = rawName.replace('\\', '/')
            .trim()
            .trimStart('/')
            .split('/')
            .map { seg -> seg.replace(UNSAFE_TAR_NAME_CHARS, "_").trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        val joined = if (segments.isEmpty()) "log.txt" else segments.joinToString("/")
        return truncateUtf8(joined, TAR_NAME_LIMIT)
    }

    private fun uniqueTarEntryName(rawName: String, usedNames: MutableSet<String>): String {
        val base = sanitizeTarEntryName(rawName)
        if (usedNames.add(base)) return base
        val dot = base.lastIndexOf('.')
        val stem = if (dot > 0) base.substring(0, dot) else base
        val ext = if (dot > 0) base.substring(dot) else ""
        var counter = 2
        while (true) {
            val suffix = "_$counter$ext"
            val candidate = truncateUtf8(stem, (TAR_NAME_LIMIT - suffix.toByteArray(StandardCharsets.UTF_8).size).coerceAtLeast(1)) + suffix
            if (usedNames.add(candidate)) return candidate
            counter++
        }
    }

    private fun truncateUtf8(value: String, maxBytes: Int): String {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return value
        val sb = StringBuilder()
        var used = 0
        for (ch in value) {
            val len = ch.toString().toByteArray(StandardCharsets.UTF_8).size
            if (used + len > maxBytes) break
            sb.append(ch)
            used += len
        }
        return sb.toString().ifEmpty { "log" }
    }

    private fun writeTarHeader(out: OutputStream, name: String, size: Long, mtimeSeconds: Long) {
        val header = ByteArray(TAR_BLOCK_SIZE)
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(nameBytes, 0, header, 0, minOf(nameBytes.size, TAR_NAME_LIMIT))

        fun writeAscii(offset: Int, text: String) {
            val bytes = text.toByteArray(StandardCharsets.US_ASCII)
            System.arraycopy(bytes, 0, header, offset, bytes.size)
        }

        writeAscii(100, "0000644\u0000")
        writeAscii(108, "0000000\u0000")
        writeAscii(116, "0000000\u0000")
        writeAscii(124, String.format(Locale.US, "%011o\u0000", size.coerceAtLeast(0L)))
        writeAscii(136, String.format(Locale.US, "%011o\u0000", mtimeSeconds.coerceAtLeast(0L)))
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = '0'.code.toByte()
        writeAscii(257, "ustar\u0000")
        writeAscii(263, "00")

        var checksum = 0L
        for (b in header) checksum += (b.toInt() and 0xFF)
        writeAscii(148, String.format(Locale.US, "%06o\u0000 ", checksum))
        out.write(header)
    }

    private suspend fun awaitStableSize(file: File) {
        val start = System.currentTimeMillis()
        var lastSize = file.length()
        var lastChange = start
        while (System.currentTimeMillis() - start < 3_000) {
            delay(100)
            val size = file.length()
            if (size != lastSize) {
                lastSize = size
                lastChange = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - lastChange >= 500) {
                return
            }
        }
    }

    private fun refreshLiveConfigs(context: Context, appId: String, header: JSONObject) {
        val container = runCatching {
            if (ContainerUtils.hasContainer(context, appId)) ContainerUtils.getContainer(context, appId) else null
        }.getOrNull() ?: return
        runCatching { JSONObject(container.containerJson) }.getOrNull()?.let { configs ->
            if (configs.length() > 0) header.put("configs", configs)
        }
    }

    fun buildContextHeader(
        context: Context,
        appId: String,
        issueText: String = "",
        intent: String? = null,
        goals: List<String> = emptyList(),
        symptoms: List<String> = emptyList(),
        runParams: DebugRunParams? = null,
        interrupted: Boolean = false,
    ): JSONObject {
        val container = runCatching {
            if (ContainerUtils.hasContainer(context, appId)) ContainerUtils.getContainer(context, appId) else null
        }.getOrNull()

        val gpu = runCatching {
            GPUInformation.getRenderer(context)
        }.onFailure { e ->
            Timber.e(e, "DebugReportUtils: Failed to get GPU info")
        }.getOrDefault("Unknown GPU")

        // the session figures are written at a normal exit, so after a kill they still describe the previous session
        val avgFps = if (interrupted || container == null) null else container.getSessionMetadata("avg_fps", "").toFloatOrNull()
        val sessionLengthSec = if (interrupted || container == null) null else container.getSessionMetadata("session_length_sec", "").toIntOrNull()
        val totalFrames = if (interrupted || container == null) null else container.getSessionMetadata("total_frames", "").toLongOrNull()

        val header = JSONObject().apply {
            put("gameName", runCatching { ContainerUtils.resolveGameName(appId) }.getOrDefault(appId))
            put("appId", appId)
            put("deviceName", runCatching { HardwareUtils.getMachineName() }.getOrDefault(Build.MODEL.orEmpty()))
            put("deviceModel", Build.MODEL)
            put("deviceManufacturer", Build.MANUFACTURER)
            put("socName", runCatching { HardwareUtils.getSOCName() }.getOrNull() ?: JSONObject.NULL)
            put("gpuName", gpu)
            put("androidVersion", Build.VERSION.RELEASE)
            put("appVersion", BuildConfig.VERSION_NAME)
            if (container != null) {
                put("configs", JSONObject(container.containerJson))
            }
            if (avgFps != null) put("avgFps", avgFps.toDouble()) else put("avgFps", JSONObject.NULL)
            if (sessionLengthSec != null) put("sessionLengthSec", sessionLengthSec) else put("sessionLengthSec", JSONObject.NULL)
            if (totalFrames != null) put("totalFrames", totalFrames) else put("totalFrames", JSONObject.NULL)
            put("runParams", (runParams ?: DebugRunParams()).toJson())
            if (container != null) {
                runCatching { GameFileDetection.properties(container) }.getOrNull()?.forEach { (key, value) ->
                    put(key, if (value is List<*>) JSONArray(value) else value)
                }
                val appliedFile = SupportSuggestionApplier.appliedRecordFile(container)
                if (appliedFile.exists()) {
                    runCatching { JSONObject(appliedFile.readText()) }.getOrNull()?.let { put("appliedSuggestion", it) }
                }
                val patchFile = SupportPatchApplier.appliedRecordFile(container)
                if (patchFile.exists()) {
                    runCatching { JSONObject(patchFile.readText()) }.getOrNull()?.let { put("appliedPatch", it) }
                }
                val componentFile = SupportComponentApplier.appliedRecordFile(container)
                if (componentFile.exists()) {
                    runCatching { JSONObject(componentFile.readText()) }.getOrNull()?.let { put("appliedComponent", it) }
                }
            }
        }
        if (issueText.isNotBlank() || !intent.isNullOrBlank() || goals.isNotEmpty() || symptoms.isNotEmpty()) {
            applyMetadataToHeader(header, issueText, intent, goals, symptoms)
        }
        return header
    }

    suspend fun prepareReportForSubmission(
        context: Context,
        appId: String,
        latestLog: LatestRunLog?,
        issueText: String = "",
        intent: String? = null,
        goals: List<String> = emptyList(),
        symptoms: List<String> = emptyList(),
    ): PreparedReport = withContext(Dispatchers.IO) {
        when {
            latestLog?.reportDir != null && latestLog.reportDir.isDirectory -> {
                val dir = latestLog.reportDir
                val header = readHeader(dir) ?: buildContextHeader(context, appId, issueText, intent, goals, symptoms)
                refreshLiveConfigs(context, appId, header)
                applyMetadataToHeader(header, issueText, intent, goals, symptoms)
                runCatching { headerFile(dir).writeText(header.toString()) }
                val attachments = attachmentsIn(dir)
                PreparedReport(header, attachments, latestLog.copy(attachedParts = attachments.partNames()))
            }
            latestLog != null && latestLog.reportDir == null && latestLog.primaryLogFile.isFile && latestLog.primaryLogFile.length() > 0L -> {
                val dir = File(reportsDir(context), "${appId}_${latestLog.timestampMs}")
                val alreadyPackaged = dir.isDirectory && headerFile(dir).exists() && attachmentsIn(dir).hasAny()
                val header = if (alreadyPackaged) {
                    readHeader(dir) ?: buildContextHeader(context, appId, issueText, intent, goals, symptoms)
                } else {
                    dir.mkdirs()
                    compressLog(latestLog.primaryLogFile, logFile(dir))
                    val built = buildContextHeader(context, appId, issueText, intent, goals, symptoms)
                    val nowMs = System.currentTimeMillis()
                    packageContainerLog(context, appId, built, latestLog.primaryLogFile, dir)
                    packageDxvkLogs(context, appId, dxvkLogDir(context, appId), nowMs, dir)
                    packageGameLogs(context, appId, dxvkLogDir(context, appId), nowMs, dir)
                    built
                }
                refreshLiveConfigs(context, appId, header)
                applyMetadataToHeader(header, issueText, intent, goals, symptoms)
                headerFile(dir).writeText(header.toString())
                pruneOldReports(context, appId)
                val attachments = attachmentsIn(dir)
                val primary = logFile(dir).takeIf { it.isFile && it.length() > 0L } ?: latestLog.primaryLogFile
                val updatedLog = latestLog.copy(
                    reportDir = dir,
                    primaryLogFile = primary,
                    sizeBytes = primary.length(),
                    attachedParts = attachments.partNames(),
                )
                PreparedReport(header, attachments, updatedLog)
            }
            else -> {
                val header = buildContextHeader(context, appId, issueText, intent, goals, symptoms)
                PreparedReport(header, AiAgentModels.DiagnosticAttachments.EMPTY, null)
            }
        }
    }

    private fun buildHeader(context: Context, appId: String, runParams: DebugRunParams?, interrupted: Boolean = false): JSONObject =
        buildContextHeader(
            context = context,
            appId = appId,
            runParams = runParams,
            interrupted = interrupted,
        )

    private fun compressLog(source: File, destination: File, maxBytes: Long = LOG_MAX_BYTES) {
        GZIPOutputStream(destination.outputStream().buffered()).use { out ->
            val length = source.length()
            if (length <= maxBytes) {
                source.inputStream().buffered().use { it.copyTo(out) }
            } else {
                val marker = "\n[... ${length - maxBytes} bytes truncated ...]\n".toByteArray(StandardCharsets.UTF_8)
                val headBudget = if (maxBytes > marker.size + 64L) minOf(LOG_HEAD_BYTES, (maxBytes - marker.size) / 8L) else 0L
                val tailBudget = if (maxBytes > marker.size) (maxBytes - marker.size - headBudget).coerceAtLeast(0L) else maxBytes
                RandomAccessFile(source, "r").use { raf ->
                    val buffer = ByteArray(64 * 1024)
                    if (headBudget > 0L) {
                        var remaining = headBudget
                        while (remaining > 0) {
                            val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            remaining -= read
                        }
                        out.write(marker)
                    } else if (maxBytes > marker.size) {
                        out.write(marker)
                    }
                    raf.seek((length - tailBudget).coerceAtLeast(0L))
                    var tailRemaining = tailBudget
                    while (tailRemaining > 0) {
                        val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), tailRemaining).toInt())
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        tailRemaining -= read
                    }
                }
            }
        }
    }
}

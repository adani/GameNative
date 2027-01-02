package app.gamenative.api

import android.os.SystemClock
import app.gamenative.utils.DebugReportUtils
import java.io.File
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

object AiAgentModels {

    const val API_VERSION = 1

    const val TURN_REPORT = "report"
    const val TURN_LOGS = "logs"
    const val TURN_MESSAGE = "message"
    const val TURN_LISTING = "listing"
    const val TURN_FILES_UPLOADED = "files_uploaded"
    const val TURN_FIX_REQUEST = "fix_request"
    const val TURN_OUTCOME = "outcome"
    const val TURN_PATCH_OUTCOME = "patch_outcome"
    const val TURN_COMPONENT_OUTCOME = "component_outcome"

    const val STATUS_QUEUED = "queued"
    const val STATUS_ANALYSING = "analysing"
    const val STATUS_BUILDING = "building"
    const val STATUS_COMPLETED = "completed"
    const val STATUS_ACKNOWLEDGED = "acknowledged"
    const val STATUS_FAILED = "failed"

    const val INTENT_FIX = "fix"
    const val INTENT_OPTIMIZE = "optimize"
    const val INTENT_DIAGNOSE = "diagnose"

    val GOALS: List<String> = listOf("stability", "performance", "frame_pacing", "battery", "thermals", "quality")
    val SYMPTOMS: List<String> = listOf(
        "crash_on_start",
        "crash_ingame",
        "black_screen",
        "hang",
        "stutter",
        "low_fps",
        "graphics_glitch",
        "no_audio",
        "controller",
        "launcher",
        "online",
    )

    const val DEFAULT_POLL_AFTER_MS = 2_000L
    const val MIN_POLL_AFTER_MS = 1_500L
    const val MAX_POLL_AFTER_MS = 15_000L

    enum class DiagnosticAttachmentKind(
        val partName: String,
        val filename: String,
        val mediaType: String,
    ) {
        LOG("log", "log.gz", "application/gzip"),
        PERF("perf", "perf.json", "application/json"),
        LOGCAT("logcat", "logcat.gz", "application/gzip"),
        CPU_PROFILE("cpu_profile", DebugReportUtils.CPU_PROFILE_FILE, "application/json"),
        EXIT_TRACE("exit_trace", DebugReportUtils.EXIT_TRACE_FILE, "text/plain"),
        CONTAINER_LOG("container_log", "container_log.gz", "application/gzip"),
        GAME_LOG("game_log", "game_log.gz", "application/gzip"),
        DXVK_LOG("dxvk_log", "dxvk_log.gz", "application/gzip"),
        GAME_FILES("game_files", "game_files.json.gz", "application/gzip"),
    }

    data class DiagnosticAttachments(
        val files: Map<DiagnosticAttachmentKind, File> = emptyMap(),
    ) {
        fun existing(): Map<DiagnosticAttachmentKind, File> =
            files.filterValues { it.isFile && it.length() > 0L }

        fun partNames(): List<String> = existing().keys.map { it.partName }

        fun hasAny(): Boolean = existing().isNotEmpty()

        companion object {
            val EMPTY = DiagnosticAttachments()

            fun of(vararg pairs: Pair<DiagnosticAttachmentKind, File?>): DiagnosticAttachments =
                DiagnosticAttachments(
                    buildMap {
                        pairs.forEach { (kind, file) ->
                            if (file != null) put(kind, file)
                        }
                    },
                )
        }
    }

    data class HealthResponse(
        val ok: Boolean,
        val service: String?,
        val version: String?,
        val agent: String?,
        val capabilities: List<String>,
    )

    data class HistoryItem(
        val id: Long,
        val role: String,
        val text: String,
        val createdAtIso: String,
        val isReport: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("role", role)
            put("text", text)
            put("created_at", createdAtIso)
            put("is_report", isReport)
        }
    }

    data class UploadedFileInfo(
        val fileId: String,
        val path: String,
        val size: Long,
        val sha256: String,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("file_id", fileId)
            put("path", path)
            put("size", size)
            put("sha256", sha256)
        }
    }

    data class ListingPayload(
        val path: String,
        val entries: JSONArray,
        val truncated: Boolean,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("path", path)
            put("entries", entries)
            put("truncated", truncated)
        }
    }

    data class FilesContext(
        val requestId: String,
        val uploadedFiles: List<UploadedFileInfo> = emptyList(),
        val listings: List<ListingPayload> = emptyList(),
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("request_id", requestId)
            if (uploadedFiles.isNotEmpty()) {
                put("uploaded_files", JSONArray().apply { uploadedFiles.forEach { put(it.toJson()) } })
            }
            if (listings.isNotEmpty()) {
                put("listings", JSONArray().apply { listings.forEach { put(it.toJson()) } })
            }
        }
    }

    data class FeedbackPayload(
        val kind: String,
        val solved: Boolean? = null,
        val note: String? = null,
        val targetId: String? = null,
        val status: String? = null,
        val detail: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("kind", kind)
            if (solved != null) put("solved", solved)
            if (!note.isNullOrBlank()) put("note", note)
            if (!targetId.isNullOrBlank()) put("target_id", targetId)
            if (!status.isNullOrBlank()) put("status", status)
            if (!detail.isNullOrBlank()) put("detail", detail)
        }
    }

    data class DlcItem(
        val id: String,
        val name: String? = null,
        val installed: Boolean? = null,
        val enabled: Boolean? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            if (!name.isNullOrBlank()) put("name", name)
            if (installed != null) put("installed", installed)
            if (enabled != null) put("enabled", enabled)
        }
    }

    private fun JSONObject.putNonBlankStrings(key: String, values: List<String>) {
        val clean = values.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        if (clean.isNotEmpty()) put(key, JSONArray(clean))
    }

    data class GameLaunchOption(
        val id: String? = null,
        val description: String? = null,
        val executable: String,
        val arguments: String? = null,
        val workingDir: String? = null,
        val type: String? = null,
        val osList: String? = null,
        val osArch: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            if (!id.isNullOrBlank()) put("id", id)
            if (!description.isNullOrBlank()) put("description", description)
            put("executable", executable)
            if (!arguments.isNullOrBlank()) put("arguments", arguments)
            if (!workingDir.isNullOrBlank()) put("working_dir", workingDir)
            if (!type.isNullOrBlank()) put("type", type)
            if (!osList.isNullOrBlank()) put("os_list", osList)
            if (!osArch.isNullOrBlank()) put("os_arch", osArch)
        }
    }

    data class GameDepotInfo(
        val depotId: String,
        val manifestGid: String? = null,
        val size: Long? = null,
        val download: Long? = null,
        val osList: String? = null,
        val osArch: String? = null,
        val language: String? = null,
        val dlcAppId: String? = null,
        val depotFromApp: String? = null,
        val sharedInstall: Boolean? = null,
        val installed: Boolean? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("depot_id", depotId)
            if (!manifestGid.isNullOrBlank()) put("manifest_gid", manifestGid)
            if (size != null && size >= 0L) put("size", size)
            if (download != null && download >= 0L) put("download", download)
            if (!osList.isNullOrBlank()) put("os_list", osList)
            if (!osArch.isNullOrBlank()) put("os_arch", osArch)
            if (!language.isNullOrBlank()) put("language", language)
            if (!dlcAppId.isNullOrBlank()) put("dlc_app_id", dlcAppId)
            if (!depotFromApp.isNullOrBlank()) put("depot_from_app", depotFromApp)
            if (sharedInstall != null) put("shared_install", sharedInstall)
            if (installed != null) put("installed", installed)
        }
    }

    data class GameSavePath(
        val root: String? = null,
        val path: String? = null,
        val pattern: String? = null,
        val osList: String? = null,
        val recursive: Boolean? = null,
    ) {
        val isEmpty: Boolean
            get() = root.isNullOrBlank() &&
                path.isNullOrBlank() &&
                pattern.isNullOrBlank() &&
                osList.isNullOrBlank() &&
                recursive == null

        fun toJson(): JSONObject = JSONObject().apply {
            if (!root.isNullOrBlank()) put("root", root)
            if (!path.isNullOrBlank()) put("path", path)
            if (!pattern.isNullOrBlank()) put("pattern", pattern)
            if (!osList.isNullOrBlank()) put("os_list", osList)
            if (recursive != null) put("recursive", recursive)
        }
    }

    data class GameCloudSaveInfo(
        val savePaths: List<GameSavePath> = emptyList(),
    ) {
        val isEmpty: Boolean
            get() = savePaths.none { !it.isEmpty }

        fun toJson(): JSONObject = JSONObject().apply {
            val nonEmpty = savePaths.filterNot { it.isEmpty }
            if (nonEmpty.isNotEmpty()) {
                put("save_paths", JSONArray().apply { nonEmpty.forEach { put(it.toJson()) } })
            }
        }
    }

    data class ClientDetectedTech(
        val engines: List<String> = emptyList(),
        val antiCheats: List<String> = emptyList(),
        val sdks: List<String> = emptyList(),
        val launchers: List<String> = emptyList(),
        val emulators: List<String> = emptyList(),
        val bitness: Int? = null,
    ) {
        val isEmpty: Boolean
            get() = engines.none { it.isNotBlank() } &&
                antiCheats.none { it.isNotBlank() } &&
                sdks.none { it.isNotBlank() } &&
                launchers.none { it.isNotBlank() } &&
                emulators.none { it.isNotBlank() } &&
                (bitness == null || bitness <= 0)

        fun toJson(): JSONObject = JSONObject().apply {
            putNonBlankStrings("engines", engines)
            putNonBlankStrings("anti_cheats", antiCheats)
            putNonBlankStrings("sdks", sdks)
            putNonBlankStrings("launchers", launchers)
            putNonBlankStrings("emulators", emulators)
            if (bitness != null && bitness > 0) put("bitness", bitness)
        }
    }

    data class GameInfo(
        val appId: String? = null,
        val name: String,
        val store: String? = null,
        val storeAppId: String? = null,
        val version: String? = null,
        val buildId: String? = null,
        val branch: String? = null,
        val language: String? = null,
        val executable: String? = null,
        val launchArgs: String? = null,
        val installSize: Long? = null,
        val dlc: List<DlcItem> = emptyList(),
        val installDir: String? = null,
        val developers: List<String> = emptyList(),
        val publishers: List<String> = emptyList(),
        val releaseDate: String? = null,
        val osList: List<String> = emptyList(),
        val exeArch: String? = null,
        val controllerSupport: String? = null,
        val launchOptions: List<GameLaunchOption> = emptyList(),
        val depots: List<GameDepotInfo> = emptyList(),
        val installScripts: List<String> = emptyList(),
        val prerequisites: List<String> = emptyList(),
        val cloudSaves: GameCloudSaveInfo? = null,
        val drmHints: List<String> = emptyList(),
        val detectedTech: ClientDetectedTech? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            if (!appId.isNullOrBlank()) put("app_id", appId)
            if (name.isNotBlank()) put("name", name)
            if (!store.isNullOrBlank()) put("store", store)
            if (!storeAppId.isNullOrBlank()) put("store_app_id", storeAppId)
            if (!version.isNullOrBlank()) put("version", version)
            if (!buildId.isNullOrBlank()) put("build_id", buildId)
            if (!branch.isNullOrBlank()) put("branch", branch)
            if (!language.isNullOrBlank()) put("language", language)
            if (!executable.isNullOrBlank()) put("executable", executable)
            if (!launchArgs.isNullOrBlank()) put("launch_args", launchArgs)
            if (installSize != null && installSize > 0L) put("install_size", installSize)
            if (dlc.isNotEmpty()) put("dlc", JSONArray().apply { dlc.forEach { put(it.toJson()) } })
            if (!installDir.isNullOrBlank()) put("install_dir", installDir)
            putNonBlankStrings("developers", developers)
            putNonBlankStrings("publishers", publishers)
            if (!releaseDate.isNullOrBlank()) put("release_date", releaseDate)
            putNonBlankStrings("os_list", osList)
            if (!exeArch.isNullOrBlank()) put("exe_arch", exeArch)
            if (!controllerSupport.isNullOrBlank()) put("controller_support", controllerSupport)
            val validLaunches = launchOptions.filter { it.executable.isNotBlank() }
            if (validLaunches.isNotEmpty()) {
                put("launch_options", JSONArray().apply { validLaunches.forEach { put(it.toJson()) } })
            }
            val validDepots = depots.filter { it.depotId.isNotBlank() }
            if (validDepots.isNotEmpty()) {
                put("depots", JSONArray().apply { validDepots.forEach { put(it.toJson()) } })
            }
            putNonBlankStrings("install_scripts", installScripts)
            putNonBlankStrings("prerequisites", prerequisites)
            if (cloudSaves != null && !cloudSaves.isEmpty) {
                put("cloud_saves", cloudSaves.toJson())
            }
            putNonBlankStrings("drm_hints", drmHints)
            if (detectedTech != null && !detectedTech.isEmpty) {
                put("detected_tech", detectedTech.toJson())
            }
        }
    }

    data class DisplayInfo(
        val width: Int,
        val height: Int,
        val refreshHz: Double? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("width", width)
            put("height", height)
            if (refreshHz != null && refreshHz > 0.0 && refreshHz.isFinite()) put("refresh_hz", refreshHz)
        }
    }

    data class DeviceInfo(
        val name: String,
        val model: String,
        val manufacturer: String,
        val soc: String?,
        val gpu: String,
        val androidVersion: String,
        val apiLevel: Int? = null,
        val ramMb: Int? = null,
        val abi: String? = null,
        val gpuDriver: String? = null,
        val vulkanVersion: String? = null,
        val display: DisplayInfo? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            if (name.isNotBlank()) put("name", name)
            if (model.isNotBlank()) put("model", model)
            if (manufacturer.isNotBlank()) put("manufacturer", manufacturer)
            if (!soc.isNullOrBlank()) put("soc", soc)
            if (gpu.isNotBlank()) put("gpu", gpu)
            if (androidVersion.isNotBlank()) put("android_version", androidVersion)
            if (apiLevel != null && apiLevel > 0) put("api_level", apiLevel)
            if (ramMb != null && ramMb > 0) put("ram_mb", ramMb)
            if (!abi.isNullOrBlank()) put("abi", abi)
            if (!gpuDriver.isNullOrBlank()) put("gpu_driver", gpuDriver)
            if (!vulkanVersion.isNullOrBlank()) put("vulkan_version", vulkanVersion)
            if (display != null && display.width > 0 && display.height > 0) put("display", display.toJson())
        }
    }

    data class ContainerInfo(
        val id: String? = null,
        val wineVersion: String? = null,
        val emulator: String? = null,
        val emulatorVersion: String? = null,
        val graphicsDriver: String? = null,
        val graphicsDriverVersion: String? = null,
        val dxWrapper: String? = null,
        val dxWrapperVersion: String? = null,
        val vkd3dVersion: String? = null,
        val screenSize: String? = null,
    ) {
        val isEmpty: Boolean
            get() = id.isNullOrBlank() &&
                wineVersion.isNullOrBlank() &&
                emulator.isNullOrBlank() &&
                emulatorVersion.isNullOrBlank() &&
                graphicsDriver.isNullOrBlank() &&
                graphicsDriverVersion.isNullOrBlank() &&
                dxWrapper.isNullOrBlank() &&
                dxWrapperVersion.isNullOrBlank() &&
                vkd3dVersion.isNullOrBlank() &&
                screenSize.isNullOrBlank()

        fun toJson(): JSONObject = JSONObject().apply {
            if (!id.isNullOrBlank()) put("id", id)
            if (!wineVersion.isNullOrBlank()) put("wine_version", wineVersion)
            if (!emulator.isNullOrBlank()) put("emulator", emulator)
            if (!emulatorVersion.isNullOrBlank()) put("emulator_version", emulatorVersion)
            if (!graphicsDriver.isNullOrBlank()) put("graphics_driver", graphicsDriver)
            if (!graphicsDriverVersion.isNullOrBlank()) put("graphics_driver_version", graphicsDriverVersion)
            if (!dxWrapper.isNullOrBlank()) put("dx_wrapper", dxWrapper)
            if (!dxWrapperVersion.isNullOrBlank()) put("dx_wrapper_version", dxWrapperVersion)
            if (!vkd3dVersion.isNullOrBlank()) put("vkd3d_version", vkd3dVersion)
            if (!screenSize.isNullOrBlank()) put("screen_size", screenSize)
        }
    }

    data class HandoffRequest(
        val conversationId: String,
        val turnId: String,
        val turnType: String,
        val appVersion: String,
        val features: List<String>,
        val game: GameInfo,
        val device: DeviceInfo,
        val container: ContainerInfo? = null,
        val messageText: String? = null,
        val report: JSONObject? = null,
        val history: List<HistoryItem> = emptyList(),
        val filesContext: FilesContext? = null,
        val feedback: FeedbackPayload? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("api_version", API_VERSION)
            put("conversation_id", conversationId)
            put("turn_id", turnId)
            put("turn_type", turnType)
            put(
                "client",
                JSONObject().apply {
                    put("app_version", appVersion)
                    put("features", JSONArray(features))
                },
            )
            put("game", game.toJson())
            put("device", device.toJson())
            if (container != null && !container.isEmpty) {
                put("container", container.toJson())
            }
            if (messageText != null) {
                put("message", JSONObject().put("text", messageText))
            }
            if (report != null) {
                put("report", report)
            }
            put("history", JSONArray().apply { history.forEach { put(it.toJson()) } })
            if (filesContext != null) {
                put("files_context", filesContext.toJson())
            }
            if (feedback != null) {
                put("feedback", feedback.toJson())
            }
        }
    }

    data class AgentError(
        val code: String,
        val message: String,
        val retryable: Boolean,
    )

    data class ReplyEnvelope(
        val text: String,
        val authorName: String? = null,
        val attachments: List<SupportApi.Attachment> = emptyList(),
        val suggestionJson: String? = null,
        val filesRequestJson: String? = null,
        val patchJson: String? = null,
        val componentJson: String? = null,
    )

    data class HandoffResponse(
        val jobId: String?,
        val status: String,
        val progress: SupportApi.Progress?,
        val pollAfterMs: Long,
        val replies: List<ReplyEnvelope>,
        val prompted: Boolean,
        val needsCpuRun: Boolean,
        val error: AgentError?,
    ) {
        val isActive: Boolean
            get() = status == STATUS_QUEUED || status == STATUS_ANALYSING || status == STATUS_BUILDING
    }

    data class JobResponse(
        val jobId: String,
        val status: String,
        val progress: SupportApi.Progress?,
        val pollAfterMs: Long,
        val replies: List<ReplyEnvelope>,
        val needsCpuRun: Boolean = false,
        val error: AgentError?,
    ) {
        val isActive: Boolean
            get() = status == STATUS_QUEUED || status == STATUS_ANALYSING || status == STATUS_BUILDING
    }

    data class FileBeginResponse(
        val fileId: String,
        val putUrl: String,
        val method: String,
        val headers: Map<String, String>,
        val expiresAt: Long,
    )

    fun clampPollAfterMs(raw: Long?): Long =
        (raw ?: DEFAULT_POLL_AFTER_MS).coerceIn(MIN_POLL_AFTER_MS, MAX_POLL_AFTER_MS)

    private fun JSONObject.str(name: String): String? =
        if (!has(name) || isNull(name)) null else optString(name).ifBlank { null }

    fun parseTimeMs(value: Any?): Long = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
        else -> 0L
    }

    fun parseHealth(json: JSONObject): HealthResponse {
        val caps = buildList {
            val array = json.optJSONArray("capabilities")
            if (array != null) {
                for (i in 0 until array.length()) {
                    array.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }
        return HealthResponse(
            ok = json.optBoolean("ok", false),
            service = json.str("service"),
            version = json.str("version"),
            agent = json.str("agent"),
            capabilities = caps,
        )
    }

    fun parseProgress(json: JSONObject?): SupportApi.Progress? {
        if (json == null) return null
        val stage = json.str("stage") ?: return null
        val position = if (json.has("position") && !json.isNull("position")) json.optInt("position", -1).takeIf { it >= 0 } else null
        val etaRaw = when {
            json.has("eta_seconds") && !json.isNull("eta_seconds") -> json.optLong("eta_seconds", -1L)
            json.has("etaSeconds") && !json.isNull("etaSeconds") -> json.optLong("etaSeconds", -1L)
            else -> -1L
        }
        val started = parseTimeMs(json.opt("started_at") ?: json.opt("startedAt"))
        val updated = parseTimeMs(json.opt("updated_at") ?: json.opt("updatedAt"))
        return SupportApi.Progress(
            stage = stage,
            position = position,
            etaSeconds = etaRaw.takeIf { it >= 0 },
            startedAt = started,
            updatedAt = updated,
            detail = json.str("detail")?.take(200),
            receivedAt = SystemClock.elapsedRealtime(),
        )
    }

    fun parseError(json: JSONObject?): AgentError? {
        if (json == null) return null
        val code = json.str("code") ?: "agent_error"
        val message = json.str("message") ?: code
        return AgentError(code = code, message = message, retryable = json.optBoolean("retryable", false))
    }

    fun parseErrorMessage(body: String): String = try {
        val json = JSONObject(body)
        json.optJSONObject("error")?.let { it.str("message") ?: it.str("code") }
            ?: json.str("error")
            ?: json.str("reason")
            ?: body
    } catch (_: Exception) {
        body
    }

    fun parseReply(json: JSONObject, baseUrl: String? = null): ReplyEnvelope {
        val attachments = buildList {
            val array = json.optJSONArray("attachments")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val rawUrl = item.str("url")
                    val resolvedUrl = rawUrl?.let { AiServerConfig.resolveEndpoint(it, baseUrl) ?: it }
                    add(
                        SupportApi.Attachment(
                            filename = item.str("filename") ?: "file",
                            size = if (item.isNull("size")) null else item.optLong("size"),
                            url = resolvedUrl,
                        ),
                    )
                }
            }
        }
        val dataObj = json.optJSONObject("data")
        val suggestionObj = json.optJSONObject("suggestion") ?: dataObj?.optJSONObject("suggestion")
        val filesRequestObj = json.optJSONObject("files_request") ?: dataObj?.optJSONObject("files_request")
        val patchObj = json.optJSONObject("patch") ?: dataObj?.optJSONObject("patch")
        val componentObj = json.optJSONObject("component") ?: dataObj?.optJSONObject("component")
        return ReplyEnvelope(
            text = json.str("text") ?: "",
            authorName = json.str("author_name") ?: json.optJSONObject("author")?.str("name"),
            attachments = attachments,
            suggestionJson = suggestionObj?.toString(),
            filesRequestJson = filesRequestObj?.toString(),
            patchJson = patchObj?.toString(),
            componentJson = componentObj?.toString(),
        )
    }

    private fun parseReplies(json: JSONObject, baseUrl: String?): List<ReplyEnvelope> = buildList {
        val array = json.optJSONArray("replies")
        if (array != null && array.length() > 0) {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(parseReply(it, baseUrl)) }
            }
        } else {
            json.optJSONObject("reply")?.let { add(parseReply(it, baseUrl)) }
        }
    }

    fun parseHandoffResponse(json: JSONObject, baseUrl: String? = null): HandoffResponse {
        val pollRaw = if (json.has("poll_after_ms") && !json.isNull("poll_after_ms")) json.optLong("poll_after_ms") else null
        return HandoffResponse(
            jobId = json.str("job_id"),
            status = json.str("status") ?: STATUS_COMPLETED,
            progress = parseProgress(json.optJSONObject("progress")),
            pollAfterMs = clampPollAfterMs(pollRaw),
            replies = parseReplies(json, baseUrl),
            prompted = json.optBoolean("prompted", false),
            needsCpuRun = json.optBoolean("needs_cpu_run", false),
            error = parseError(json.optJSONObject("error")),
        )
    }

    fun parseJobResponse(json: JSONObject, baseUrl: String? = null): JobResponse {
        val pollRaw = if (json.has("poll_after_ms") && !json.isNull("poll_after_ms")) json.optLong("poll_after_ms") else null
        return JobResponse(
            jobId = json.optString("job_id"),
            status = json.str("status") ?: STATUS_QUEUED,
            progress = parseProgress(json.optJSONObject("progress")),
            pollAfterMs = clampPollAfterMs(pollRaw),
            replies = parseReplies(json, baseUrl),
            needsCpuRun = json.optBoolean("needs_cpu_run", false),
            error = parseError(json.optJSONObject("error")),
        )
    }

    fun parseFileBeginResponse(json: JSONObject, baseUrl: String?): FileBeginResponse {
        val rawPutUrl = json.getString("put_url")
        val resolvedPutUrl = AiServerConfig.resolveEndpoint(rawPutUrl, baseUrl) ?: rawPutUrl
        val headers = linkedMapOf<String, String>()
        json.optJSONObject("headers")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                obj.str(key)?.let { headers[key] = it }
            }
        }
        return FileBeginResponse(
            fileId = json.getString("file_id"),
            putUrl = resolvedPutUrl,
            method = json.str("method")?.uppercase() ?: "PUT",
            headers = headers,
            expiresAt = parseTimeMs(json.opt("expires_at") ?: json.opt("expiresAt")),
        )
    }
}

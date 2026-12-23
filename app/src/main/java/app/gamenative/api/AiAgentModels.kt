package app.gamenative.api

import android.os.SystemClock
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

    const val DEFAULT_POLL_AFTER_MS = 2_000L
    const val MIN_POLL_AFTER_MS = 1_500L
    const val MAX_POLL_AFTER_MS = 15_000L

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

    data class DeviceInfo(
        val name: String,
        val model: String,
        val manufacturer: String,
        val soc: String?,
        val gpu: String,
        val androidVersion: String,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("name", name)
            put("model", model)
            put("manufacturer", manufacturer)
            put("soc", soc ?: JSONObject.NULL)
            put("gpu", gpu)
            put("android_version", androidVersion)
        }
    }

    data class HandoffRequest(
        val conversationId: String,
        val turnId: String,
        val turnType: String,
        val appVersion: String,
        val features: List<String>,
        val gameAppId: String?,
        val gameName: String,
        val device: DeviceInfo,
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
            put(
                "game",
                JSONObject().apply {
                    put("app_id", gameAppId ?: JSONObject.NULL)
                    put("name", gameName)
                },
            )
            put("device", device.toJson())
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

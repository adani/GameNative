package app.gamenative.ui.screen.support

import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiServerConfig
import app.gamenative.api.LocalMockAiAgentTransport
import app.gamenative.api.SupportApi
import app.gamenative.api.SupportComponent
import app.gamenative.api.SupportFilesRequest
import app.gamenative.api.SupportPatch
import app.gamenative.api.SupportSuggestion
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

class LocalSupportStore(private val rootDir: File) {

    data class LocalMessageRecord(
        val id: Long,
        val kind: String,
        val text: String,
        val createdAt: Long,
        val authorName: String? = null,
        val isReport: Boolean = false,
        val attachments: List<SupportApi.Attachment> = emptyList(),
        val noticeType: String? = null,
        val noticeSolved: Boolean? = null,
        val noticeNote: String? = null,
        val noticeMessage: String? = null,
        val suggestionJson: String? = null,
        val filesRequestJson: String? = null,
        val patchJson: String? = null,
        val componentJson: String? = null,
    )

    data class LocalConversationRecord(
        val id: String,
        val game: String,
        val appId: String?,
        val state: String = SupportApi.STATE_ANSWERED,
        val outcome: Boolean? = null,
        val createdAt: Long = System.currentTimeMillis(),
        val lastMessageAt: Long = createdAt,
        val activeJobId: String? = null,
        val pollAfterMs: Long = AiAgentModels.DEFAULT_POLL_AFTER_MS,
        val progressStage: String? = null,
        val progressPosition: Int? = null,
        val progressEtaSeconds: Long? = null,
        val progressStartedAt: Long = 0L,
        val progressUpdatedAt: Long = 0L,
        val progressDetail: String? = null,
        val lastError: String? = null,
        val lastFailedTurnType: String? = null,
        val lastFailedText: String? = null,
        val nextMessageId: Long = 1L,
        val messages: List<LocalMessageRecord> = emptyList(),
    )

    private val mutex = Mutex()
    private val conversationsDir = File(rootDir, "conversations")

    val revision = MutableStateFlow(0L)

    private fun conversationFile(id: String): File {
        val safeId = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(conversationsDir, "$safeId.json")
    }

    private fun effectiveArtifactBaseUrl(): String? =
        if (AiServerConfig.useBuiltInMock()) LocalMockAiAgentTransport.MOCK_BASE_URL else AiServerConfig.effectiveBaseUrl()

    fun toSupportConversation(
        record: LocalConversationRecord,
        configured: Boolean = AiServerConfig.isConfigured(),
    ): SupportApi.Conversation {
        val progress = record.progressStage?.let { stage ->
            SupportApi.Progress(
                stage = stage,
                position = record.progressPosition,
                etaSeconds = record.progressEtaSeconds,
                startedAt = record.progressStartedAt,
                updatedAt = record.progressUpdatedAt,
                detail = record.progressDetail,
            )
        }
        val awaiting = progress?.active == true || record.activeJobId != null || record.state == SupportApi.STATE_WAITING
        val composer = when {
            awaiting && record.progressStage != SupportApi.STAGE_FAILED ->
                SupportApi.Composer(allowed = false, reason = SupportApi.REASON_ANALYSING)
            !configured ->
                SupportApi.Composer(allowed = false, reason = SupportApi.REASON_NOT_CONFIGURED)
            else ->
                SupportApi.Composer(allowed = true, reason = null)
        }
        val fixes = SupportApi.Fixes(
            allowed = configured,
            used = 0,
            limit = 0,
            resetsAt = null,
            roundsLimit = null,
            reason = if (record.progressStage == SupportApi.STAGE_BUILDING) "fix_in_progress" else null,
        )
        return SupportApi.Conversation(
            id = record.id,
            game = record.game,
            appId = record.appId,
            tier = "byo",
            state = record.state,
            outcome = record.outcome,
            createdAt = record.createdAt,
            lastMessageAt = record.lastMessageAt,
            composer = composer,
            progress = progress,
            fixes = fixes,
        )
    }

    fun toSupportMessage(
        record: LocalMessageRecord,
        baseUrl: String? = effectiveArtifactBaseUrl(),
    ): SupportApi.Message {
        val notice = record.noticeType?.let { type ->
            when (type) {
                "outcome" -> SupportApi.Notice.Outcome(record.noticeSolved == true, record.noticeNote)
                else -> SupportApi.Notice.Other(type, null, record.noticeMessage ?: record.text.ifBlank { null })
            }
        }
        val suggestion = if (record.kind == SupportApi.KIND_AGENT && record.suggestionJson != null) {
            runCatching { SupportSuggestion.parse(JSONObject(record.suggestionJson)) }.getOrNull()
        } else {
            null
        }
        val filesRequest = if (record.kind == SupportApi.KIND_AGENT && record.filesRequestJson != null) {
            runCatching { SupportFilesRequest.parse(JSONObject(record.filesRequestJson)) }.getOrNull()
        } else {
            null
        }
        val patch = if (record.kind == SupportApi.KIND_AGENT && record.patchJson != null) {
            runCatching { SupportPatch.parse(JSONObject(record.patchJson), baseUrl) }.getOrNull()
        } else {
            null
        }
        val component = if (record.kind == SupportApi.KIND_AGENT && record.componentJson != null) {
            runCatching { SupportComponent.parse(JSONObject(record.componentJson), baseUrl) }.getOrNull()
        } else {
            null
        }
        val resolvedAttachments = record.attachments.map { att ->
            val url = att.url?.let { AiServerConfig.resolveEndpoint(it, baseUrl) ?: it }
            att.copy(url = url)
        }
        return SupportApi.Message(
            id = record.id,
            kind = record.kind,
            text = record.text,
            createdAt = record.createdAt,
            authorName = record.authorName,
            isReport = record.isReport,
            attachments = resolvedAttachments,
            notice = notice,
            suggestion = suggestion,
            filesRequest = filesRequest,
            patch = patch,
            component = component,
        )
    }

    suspend fun listRecords(): List<LocalConversationRecord> = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadAllLocked().sortedByDescending { it.lastMessageAt }
        }
    }

    suspend fun getRecord(id: String): LocalConversationRecord? = withContext(Dispatchers.IO) {
        mutex.withLock { readLocked(id) }
    }

    suspend fun createRecord(game: String, appId: String?): LocalConversationRecord = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val record = LocalConversationRecord(
            id = UUID.randomUUID().toString(),
            game = game.ifBlank { "AI Help" },
            appId = appId?.ifBlank { null },
            state = SupportApi.STATE_ANSWERED,
            createdAt = now,
            lastMessageAt = now,
        )
        mutex.withLock {
            writeLocked(record)
            revision.value++
        }
        record
    }

    suspend fun updateRecord(
        id: String,
        transform: (LocalConversationRecord) -> LocalConversationRecord,
    ): LocalConversationRecord? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readLocked(id) ?: return@withContext null
            val updated = transform(current)
            writeLocked(updated)
            revision.value++
            updated
        }
    }

    suspend fun saveRecord(record: LocalConversationRecord) = withContext(Dispatchers.IO) {
        mutex.withLock {
            writeLocked(record)
            revision.value++
        }
    }

    suspend fun deleteRecord(id: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val deleted = conversationFile(id).delete()
            if (deleted) revision.value++
            deleted
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            conversationsDir.listFiles()?.forEach { it.delete() }
            revision.value++
        }
    }

    private fun loadAllLocked(): List<LocalConversationRecord> {
        val files = conversationsDir.listFiles { file -> file.isFile && file.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching { decodeRecord(JSONObject(file.readText())) }
                .onFailure { Timber.tag(TAG).w(it, "Skipping unreadable local AI conversation ${file.name}") }
                .getOrNull()
        }
    }

    private fun readLocked(id: String): LocalConversationRecord? {
        val file = conversationFile(id)
        if (!file.isFile) return null
        return runCatching { decodeRecord(JSONObject(file.readText())) }
            .onFailure { Timber.tag(TAG).w(it, "Failed reading local AI conversation $id") }
            .getOrNull()
    }

    private fun writeLocked(record: LocalConversationRecord) {
        conversationsDir.mkdirs()
        val target = conversationFile(record.id)
        val tmp = File(conversationsDir, ".${target.name}.tmp")
        tmp.writeText(encodeRecord(record).toString())
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun encodeRecord(r: LocalConversationRecord): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("game", r.game)
        put("app_id", r.appId ?: JSONObject.NULL)
        put("state", r.state)
        put("outcome", r.outcome ?: JSONObject.NULL)
        put("created_at", r.createdAt)
        put("last_message_at", r.lastMessageAt)
        put("active_job_id", r.activeJobId ?: JSONObject.NULL)
        put("poll_after_ms", r.pollAfterMs)
        put("progress_stage", r.progressStage ?: JSONObject.NULL)
        put("progress_position", r.progressPosition ?: JSONObject.NULL)
        put("progress_eta_seconds", r.progressEtaSeconds ?: JSONObject.NULL)
        put("progress_started_at", r.progressStartedAt)
        put("progress_updated_at", r.progressUpdatedAt)
        put("progress_detail", r.progressDetail ?: JSONObject.NULL)
        put("last_error", r.lastError ?: JSONObject.NULL)
        put("last_failed_turn_type", r.lastFailedTurnType ?: JSONObject.NULL)
        put("last_failed_text", r.lastFailedText ?: JSONObject.NULL)
        put("next_message_id", r.nextMessageId)
        put("messages", JSONArray().apply { r.messages.forEach { put(encodeMessage(it)) } })
    }

    private fun decodeRecord(json: JSONObject): LocalConversationRecord {
        fun JSONObject.optStr(key: String): String? = if (!has(key) || isNull(key)) null else optString(key).ifEmpty { null }
        val messages = buildList {
            val array = json.optJSONArray("messages")
            if (array != null) {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let { add(decodeMessage(it)) }
                }
            }
        }
        val maxId = messages.maxOfOrNull { it.id } ?: 0L
        return LocalConversationRecord(
            id = json.getString("id"),
            game = json.optString("game", ""),
            appId = json.optStr("app_id"),
            state = json.optString("state", SupportApi.STATE_ANSWERED),
            outcome = if (!json.has("outcome") || json.isNull("outcome")) null else json.optBoolean("outcome"),
            createdAt = json.optLong("created_at", 0L),
            lastMessageAt = json.optLong("last_message_at", 0L),
            activeJobId = json.optStr("active_job_id"),
            pollAfterMs = json.optLong("poll_after_ms", AiAgentModels.DEFAULT_POLL_AFTER_MS),
            progressStage = json.optStr("progress_stage"),
            progressPosition = if (!json.has("progress_position") || json.isNull("progress_position")) {
                null
            } else {
                json.optInt("progress_position")
            },
            progressEtaSeconds = if (!json.has("progress_eta_seconds") || json.isNull("progress_eta_seconds")) {
                null
            } else {
                json.optLong("progress_eta_seconds")
            },
            progressStartedAt = json.optLong("progress_started_at", 0L),
            progressUpdatedAt = json.optLong("progress_updated_at", 0L),
            progressDetail = json.optStr("progress_detail"),
            lastError = json.optStr("last_error"),
            lastFailedTurnType = json.optStr("last_failed_turn_type"),
            lastFailedText = json.optStr("last_failed_text"),
            nextMessageId = maxOf(json.optLong("next_message_id", maxId + 1L), maxId + 1L),
            messages = messages,
        )
    }

    private fun encodeMessage(m: LocalMessageRecord): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("kind", m.kind)
        put("text", m.text)
        put("created_at", m.createdAt)
        put("author_name", m.authorName ?: JSONObject.NULL)
        put("is_report", m.isReport)
        put(
            "attachments",
            JSONArray().apply {
                m.attachments.forEach { att ->
                    put(
                        JSONObject().apply {
                            put("filename", att.filename)
                            put("size", att.size ?: JSONObject.NULL)
                            put("url", att.url ?: JSONObject.NULL)
                            put("local_path", att.localPath ?: JSONObject.NULL)
                            put("timestamp_ms", att.timestampMs ?: JSONObject.NULL)
                        },
                    )
                }
            },
        )
        put("notice_type", m.noticeType ?: JSONObject.NULL)
        put("notice_solved", m.noticeSolved ?: JSONObject.NULL)
        put("notice_note", m.noticeNote ?: JSONObject.NULL)
        put("notice_message", m.noticeMessage ?: JSONObject.NULL)
        put("suggestion_json", m.suggestionJson ?: JSONObject.NULL)
        put("files_request_json", m.filesRequestJson ?: JSONObject.NULL)
        put("patch_json", m.patchJson ?: JSONObject.NULL)
        put("component_json", m.componentJson ?: JSONObject.NULL)
    }

    private fun decodeMessage(json: JSONObject): LocalMessageRecord {
        fun JSONObject.optStr(key: String): String? = if (!has(key) || isNull(key)) null else optString(key).ifEmpty { null }
        val attachments = buildList {
            val array = json.optJSONArray("attachments")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    add(
                        SupportApi.Attachment(
                            filename = item.optString("filename", "file"),
                            size = if (!item.has("size") || item.isNull("size")) null else item.optLong("size"),
                            url = item.optStr("url"),
                            localPath = item.optStr("local_path"),
                            timestampMs = if (!item.has("timestamp_ms") || item.isNull("timestamp_ms")) null else item.optLong("timestamp_ms"),
                        ),
                    )
                }
            }
        }
        return LocalMessageRecord(
            id = json.getLong("id"),
            kind = json.getString("kind"),
            text = json.optString("text", ""),
            createdAt = json.optLong("created_at", 0L),
            authorName = json.optStr("author_name"),
            isReport = json.optBoolean("is_report", false),
            attachments = attachments,
            noticeType = json.optStr("notice_type"),
            noticeSolved = if (!json.has("notice_solved") || json.isNull("notice_solved")) null else json.optBoolean("notice_solved"),
            noticeNote = json.optStr("notice_note"),
            noticeMessage = json.optStr("notice_message"),
            suggestionJson = json.optStr("suggestion_json"),
            filesRequestJson = json.optStr("files_request_json"),
            patchJson = json.optStr("patch_json"),
            componentJson = json.optStr("component_json"),
        )
    }

    companion object {
        private const val TAG = "LocalSupportStore"
    }
}

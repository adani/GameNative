package app.gamenative.ui.screen.support

import android.content.Context
import androidx.annotation.VisibleForTesting
import app.gamenative.BuildConfig
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiAgentTransport
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.HttpAiAgentTransport
import app.gamenative.api.LocalMockAiAgentTransport
import app.gamenative.api.SupportApi
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

object LocalSupportRepository {

    private const val HISTORY_LIMIT = 30

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var storeInstance: LocalSupportStore? = null

    private val httpTransport = HttpAiAgentTransport()
    private val mockTransport = LocalMockAiAgentTransport()

    @VisibleForTesting
    internal var transportOverride: AiAgentTransport? = null

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> get() = storeInstance?.revision ?: _revision

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (storeInstance == null) {
            synchronized(this) {
                if (storeInstance == null) {
                    storeInstance = LocalSupportStore(File(app.filesDir, "ai_help"))
                }
            }
        }
    }

    @VisibleForTesting
    internal fun installForTest(store: LocalSupportStore, transport: AiAgentTransport?) {
        storeInstance = store
        transportOverride = transport
    }

    @VisibleForTesting
    internal fun resetForTest() {
        storeInstance = null
        transportOverride = null
        appContext = null
    }

    fun store(): LocalSupportStore =
        storeInstance ?: error("LocalSupportRepository.init(context) must be called before use")

    private fun activeTransport(): AiAgentTransport =
        transportOverride ?: if (AiServerConfig.useBuiltInMock()) mockTransport else httpTransport

    private fun historyOf(record: LocalSupportStore.LocalConversationRecord): List<AiAgentModels.HistoryItem> =
        record.messages.takeLast(HISTORY_LIMIT).map { msg ->
            AiAgentModels.HistoryItem(
                id = msg.id,
                role = msg.kind,
                text = msg.text,
                createdAtIso = Instant.ofEpochMilli(msg.createdAt.coerceAtLeast(0L)).toString(),
                isReport = msg.isReport,
            )
        }

    private suspend fun buildRequest(
        record: LocalSupportStore.LocalConversationRecord,
        turnType: String,
        messageText: String? = null,
        report: JSONObject? = null,
        filesContext: AiAgentModels.FilesContext? = null,
        feedback: AiAgentModels.FeedbackPayload? = null,
    ): AiAgentModels.HandoffRequest = withContext(Dispatchers.IO) {
        val ctx = appContext
        AiAgentModels.HandoffRequest(
            conversationId = record.id,
            turnId = UUID.randomUUID().toString(),
            turnType = turnType,
            appVersion = BuildConfig.VERSION_NAME,
            features = SupportApi.FEATURES.split(',').filter { it.isNotBlank() },
            game = AiContextCollector.gameInfo(ctx, record.appId, record.game, report),
            device = AiContextCollector.deviceInfo(ctx),
            container = AiContextCollector.containerInfo(ctx, record.appId, report),
            messageText = messageText,
            report = report,
            history = historyOf(record),
            filesContext = filesContext,
            feedback = feedback,
        )
    }

    private suspend fun withGameFiles(
        attachments: AiAgentModels.DiagnosticAttachments,
        appId: String?,
        gameInfo: AiAgentModels.GameInfo,
    ): AiAgentModels.DiagnosticAttachments {
        if (AiAgentModels.DiagnosticAttachmentKind.GAME_FILES in attachments.existing()) return attachments
        val ctx = appContext ?: return attachments
        val gzFile = withContext(Dispatchers.IO) {
            runCatching { GameInventoryCollector.collectGzipFile(ctx, appId, gameInfo) }.getOrNull()
        } ?: return attachments
        return AiAgentModels.DiagnosticAttachments(
            attachments.files + (AiAgentModels.DiagnosticAttachmentKind.GAME_FILES to gzFile),
        )
    }

    private fun appendMessage(
        record: LocalSupportStore.LocalConversationRecord,
        kind: String,
        text: String,
        authorName: String? = null,
        isReport: Boolean = false,
        attachments: List<SupportApi.Attachment> = emptyList(),
        noticeType: String? = null,
        noticeSolved: Boolean? = null,
        noticeNote: String? = null,
        noticeMessage: String? = null,
        suggestionJson: String? = null,
        filesRequestJson: String? = null,
        patchJson: String? = null,
        componentJson: String? = null,
    ): Pair<LocalSupportStore.LocalConversationRecord, LocalSupportStore.LocalMessageRecord> {
        val now = System.currentTimeMillis()
        val msg = LocalSupportStore.LocalMessageRecord(
            id = record.nextMessageId,
            kind = kind,
            text = text,
            createdAt = now,
            authorName = authorName,
            isReport = isReport,
            attachments = attachments,
            noticeType = noticeType,
            noticeSolved = noticeSolved,
            noticeNote = noticeNote,
            noticeMessage = noticeMessage,
            suggestionJson = suggestionJson,
            filesRequestJson = filesRequestJson,
            patchJson = patchJson,
            componentJson = componentJson,
        )
        val updated = record.copy(
            nextMessageId = record.nextMessageId + 1L,
            lastMessageAt = now,
            messages = record.messages + msg,
        )
        return updated to msg
    }

    private fun applyReplies(
        record: LocalSupportStore.LocalConversationRecord,
        replies: List<AiAgentModels.ReplyEnvelope>,
    ): LocalSupportStore.LocalConversationRecord {
        var current = record
        for (reply in replies) {
            current = appendMessage(
                record = current,
                kind = SupportApi.KIND_AGENT,
                text = reply.text,
                authorName = reply.authorName,
                attachments = reply.attachments,
                suggestionJson = reply.suggestionJson,
                filesRequestJson = reply.filesRequestJson,
                patchJson = reply.patchJson,
                componentJson = reply.componentJson,
            ).first
        }
        return current.copy(
            state = SupportApi.STATE_ANSWERED,
            activeJobId = null,
            progressStage = SupportApi.STAGE_ANSWERED,
            progressPosition = null,
            progressEtaSeconds = null,
            progressUpdatedAt = System.currentTimeMillis(),
            progressDetail = null,
            lastError = null,
            lastFailedTurnType = null,
            lastFailedText = null,
        )
    }

    private fun applyFailure(
        record: LocalSupportStore.LocalConversationRecord,
        errorMessage: String,
        failedTurnType: String?,
        failedText: String?,
    ): LocalSupportStore.LocalConversationRecord {
        val now = System.currentTimeMillis()
        return record.copy(
            state = SupportApi.STATE_WAITING,
            activeJobId = null,
            progressStage = SupportApi.STAGE_FAILED,
            progressPosition = null,
            progressEtaSeconds = null,
            progressStartedAt = if (record.progressStartedAt > 0L) record.progressStartedAt else now,
            progressUpdatedAt = now,
            progressDetail = errorMessage,
            lastError = errorMessage,
            lastFailedTurnType = failedTurnType ?: record.lastFailedTurnType,
            lastFailedText = failedText ?: record.lastFailedText,
        )
    }

    private fun applyActiveJob(
        record: LocalSupportStore.LocalConversationRecord,
        jobId: String?,
        status: String,
        progress: SupportApi.Progress?,
        pollAfterMs: Long,
    ): LocalSupportStore.LocalConversationRecord {
        val now = System.currentTimeMillis()
        return record.copy(
            state = SupportApi.STATE_WAITING,
            activeJobId = jobId,
            pollAfterMs = pollAfterMs,
            progressStage = progress?.stage ?: status,
            progressPosition = progress?.position,
            progressEtaSeconds = progress?.etaSeconds,
            progressStartedAt = progress?.startedAt?.takeIf { it > 0L } ?: now,
            progressUpdatedAt = progress?.updatedAt?.takeIf { it > 0L } ?: now,
            progressDetail = progress?.detail,
            lastError = null,
        )
    }

    suspend fun testConnection(
        baseUrlOverride: String? = null,
        apiKeyOverride: String? = null,
        useBuiltInMock: Boolean? = null,
    ): ApiResult<AiAgentModels.HealthResponse> {
        val transport = when {
            transportOverride != null -> transportOverride!!
            useBuiltInMock == true && AiServerConfig.devOptionsAllowed() -> mockTransport
            useBuiltInMock == false -> httpTransport
            else -> activeTransport()
        }
        return transport.health(baseUrlOverride = baseUrlOverride, apiKeyOverride = apiKeyOverride)
    }

    suspend fun listConversations(): List<SupportApi.Conversation> {
        val configured = AiServerConfig.isConfigured()
        return store().listRecords().map { store().toSupportConversation(it, configured) }
    }

    suspend fun getConversation(id: String): SupportApi.Conversation? {
        val record = store().getRecord(id) ?: return null
        return store().toSupportConversation(record, AiServerConfig.isConfigured())
    }

    suspend fun getMessages(id: String): SupportApi.MessagePage? {
        val record = store().getRecord(id) ?: return null
        val messages = record.messages.map { store().toSupportMessage(it) }
        val conversation = store().toSupportConversation(record, AiServerConfig.isConfigured())
        return SupportApi.MessagePage(
            messages = messages,
            cursor = messages.lastOrNull()?.id ?: 0L,
            conversation = conversation,
        )
    }

    suspend fun getPollAfterMs(id: String): Long =
        store().getRecord(id)?.pollAfterMs ?: AiAgentModels.DEFAULT_POLL_AFTER_MS

    suspend fun getActiveJobId(id: String): String? =
        store().getRecord(id)?.activeJobId

    suspend fun createConversation(game: String, appId: String?): SupportApi.Conversation {
        val record = store().createRecord(game, appId)
        return store().toSupportConversation(record, AiServerConfig.isConfigured())
    }

    suspend fun bindConversationAppId(
        conversationId: String,
        appId: String,
        gameName: String,
    ): SupportApi.Conversation? {
        val cleanAppId = appId.trim()
        if (cleanAppId.isEmpty()) return null
        val cleanName = gameName.trim()
        val updated = store().updateRecord(conversationId) { record ->
            val replaceGame = (record.game.isBlank() || record.game == "AI Help") && cleanName.isNotEmpty()
            record.copy(
                appId = cleanAppId,
                game = if (replaceGame) cleanName else record.game,
            )
        } ?: return null
        return store().toSupportConversation(updated, AiServerConfig.isConfigured())
    }

    suspend fun submitReport(
        report: JSONObject,
        attachments: AiAgentModels.DiagnosticAttachments,
        existingConversationId: String? = null,
        textOverride: String? = null,
        userAttachments: List<SupportApi.Attachment> = emptyList(),
        onProgress: ((Float) -> Unit)? = null,
    ): ApiResult<SupportApi.Posted> {
        if (!AiServerConfig.isConfigured()) {
            return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        }
        val appId = report.optString("appId").ifBlank { null }
        val gameName = report.optString("gameName").ifBlank { appId ?: "Game" }
        val issueText = (textOverride ?: report.optString("issueText")).trim().take(SupportApi.TEXT_MAX)
        val baseRecord = if (existingConversationId != null) {
            store().getRecord(existingConversationId) ?: store().createRecord(gameName, appId)
        } else {
            store().createRecord(gameName, appId)
        }
        val turnType = if (existingConversationId != null && baseRecord.messages.isNotEmpty()) {
            AiAgentModels.TURN_LOGS
        } else {
            AiAgentModels.TURN_REPORT
        }

        val reportCopy = JSONObject(report.toString())

        val (withUser, userMsg) = appendMessage(
            record = baseRecord.copy(
                state = SupportApi.STATE_WAITING,
                outcome = null,
                progressStage = SupportApi.STAGE_QUEUED,
                progressStartedAt = System.currentTimeMillis(),
                progressUpdatedAt = System.currentTimeMillis(),
                progressDetail = null,
            ),
            kind = SupportApi.KIND_USER,
            text = issueText.ifBlank { "Debug report attached." },
            isReport = true,
            attachments = userAttachments,
        )
        store().saveRecord(withUser)

        val request = buildRequest(
            record = withUser,
            turnType = turnType,
            messageText = issueText.ifBlank { null },
            report = reportCopy,
        )
        val effectiveAttachments = withGameFiles(attachments, withUser.appId, request.game)
        val attached = effectiveAttachments.partNames()
        if (attached.isNotEmpty()) reportCopy.put("attached", JSONArray(attached))

        return executeHandoff(
            record = withUser,
            userMsg = userMsg,
            turnType = turnType,
            failedText = issueText.ifBlank { null },
            request = request,
            attachments = effectiveAttachments,
            onProgress = onProgress,
        )
    }

    suspend fun sendMessage(conversationId: String, text: String): ApiResult<SupportApi.Posted> {
        if (!AiServerConfig.isConfigured()) {
            return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        }
        val trimmed = text.trim().take(SupportApi.TEXT_MAX)
        if (trimmed.isEmpty()) return ApiResult.HttpError(400, "empty_message")
        val existing = store().getRecord(conversationId) ?: return ApiResult.HttpError(404, "not_found")
        val isFirstUserTurn = existing.messages.none { it.kind == SupportApi.KIND_USER }
        val (withUser, userMsg) = appendMessage(
            record = existing.copy(
                state = SupportApi.STATE_WAITING,
                progressStage = SupportApi.STAGE_QUEUED,
                progressStartedAt = System.currentTimeMillis(),
                progressUpdatedAt = System.currentTimeMillis(),
                progressDetail = null,
            ),
            kind = SupportApi.KIND_USER,
            text = trimmed,
        )
        store().saveRecord(withUser)
        val request = buildRequest(withUser, AiAgentModels.TURN_MESSAGE, messageText = trimmed)
        val attachments = if (isFirstUserTurn) {
            withGameFiles(AiAgentModels.DiagnosticAttachments.EMPTY, withUser.appId, request.game)
        } else {
            AiAgentModels.DiagnosticAttachments.EMPTY
        }
        return executeHandoff(withUser, userMsg, AiAgentModels.TURN_MESSAGE, trimmed, request, attachments)
    }

    suspend fun sendFolderListing(
        conversationId: String,
        requestId: String,
        path: String,
        entries: JSONArray,
        truncated: Boolean,
    ): ApiResult<SupportApi.Posted> {
        if (!AiServerConfig.isConfigured()) {
            return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        }
        val existing = store().getRecord(conversationId) ?: return ApiResult.HttpError(404, "not_found")
        val summaryText = "Sent folder listing for $path (${entries.length()} entries)"
        val (withUser, userMsg) = appendMessage(
            record = existing.copy(
                state = SupportApi.STATE_WAITING,
                progressStage = SupportApi.STAGE_QUEUED,
                progressStartedAt = System.currentTimeMillis(),
                progressUpdatedAt = System.currentTimeMillis(),
            ),
            kind = SupportApi.KIND_USER,
            text = summaryText,
        )
        store().saveRecord(withUser)
        val filesContext = AiAgentModels.FilesContext(
            requestId = requestId,
            listings = listOf(AiAgentModels.ListingPayload(path, entries, truncated)),
        )
        val request = buildRequest(withUser, AiAgentModels.TURN_LISTING, messageText = summaryText, filesContext = filesContext)
        return executeHandoff(withUser, userMsg, AiAgentModels.TURN_LISTING, summaryText, request)
    }

    suspend fun uploadRequestedFile(
        conversationId: String,
        requestId: String,
        path: String,
        file: File,
        size: Long,
        sha256: String,
        onProgress: ((Float) -> Unit)? = null,
    ): ApiResult<AiAgentModels.UploadedFileInfo> {
        if (!AiServerConfig.isConfigured()) {
            return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        }
        val transport = activeTransport()
        val slot = when (val begin = transport.beginFileUpload(conversationId, requestId, path, size, sha256)) {
            is ApiResult.Success -> begin.data
            is ApiResult.HttpError -> return begin
            is ApiResult.NetworkError -> return begin
        }
        return when (val put = transport.uploadFile(slot, file, size, sha256, onProgress)) {
            is ApiResult.Success -> ApiResult.Success(AiAgentModels.UploadedFileInfo(slot.fileId, path, size, sha256))
            is ApiResult.HttpError -> put
            is ApiResult.NetworkError -> put
        }
    }

    suspend fun completeFilesUpload(
        conversationId: String,
        requestId: String,
        uploaded: List<AiAgentModels.UploadedFileInfo>,
    ): ApiResult<SupportApi.Posted> {
        if (!AiServerConfig.isConfigured()) {
            return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        }
        val existing = store().getRecord(conversationId) ?: return ApiResult.HttpError(404, "not_found")
        val summaryText = "Uploaded ${uploaded.size} requested file(s): ${uploaded.joinToString(", ") { it.path }}"
        val (withUser, userMsg) = appendMessage(
            record = existing.copy(
                state = SupportApi.STATE_WAITING,
                progressStage = SupportApi.STAGE_QUEUED,
                progressStartedAt = System.currentTimeMillis(),
                progressUpdatedAt = System.currentTimeMillis(),
            ),
            kind = SupportApi.KIND_USER,
            text = summaryText,
        )
        store().saveRecord(withUser)
        val filesContext = AiAgentModels.FilesContext(requestId = requestId, uploadedFiles = uploaded)
        val request = buildRequest(withUser, AiAgentModels.TURN_FILES_UPLOADED, messageText = summaryText, filesContext = filesContext)
        return executeHandoff(withUser, userMsg, AiAgentModels.TURN_FILES_UPLOADED, summaryText, request)
    }

    suspend fun requestCustomFix(conversationId: String): SupportApi.FixRequestResult {
        if (!AiServerConfig.isConfigured()) {
            return SupportApi.FixRequestResult.Failed(SupportApi.REASON_NOT_CONFIGURED)
        }
        val existing = store().getRecord(conversationId) ?: return SupportApi.FixRequestResult.Failed("not_found")
        if (existing.activeJobId != null) return SupportApi.FixRequestResult.InProgress
        val isFirstUserTurn = existing.messages.none { it.kind == SupportApi.KIND_USER }
        val (withUser, _) = appendMessage(
            record = existing.copy(
                state = SupportApi.STATE_WAITING,
                progressStage = SupportApi.STAGE_BUILDING,
                progressStartedAt = System.currentTimeMillis(),
                progressUpdatedAt = System.currentTimeMillis(),
            ),
            kind = SupportApi.KIND_USER,
            text = "Requested a custom fix.",
        )
        store().saveRecord(withUser)
        val request = buildRequest(withUser, AiAgentModels.TURN_FIX_REQUEST, messageText = "Please prepare a custom fix.")
        val attachments = if (isFirstUserTurn) {
            withGameFiles(AiAgentModels.DiagnosticAttachments.EMPTY, withUser.appId, request.game)
        } else {
            AiAgentModels.DiagnosticAttachments.EMPTY
        }
        return when (val result = activeTransport().handoff(request, attachments)) {
            is ApiResult.Success -> {
                val resp = result.data
                val updated = when {
                    resp.status == AiAgentModels.STATUS_FAILED ->
                        applyFailure(withUser, resp.error?.message ?: "Fix request failed", AiAgentModels.TURN_FIX_REQUEST, null)
                    resp.isActive && resp.jobId != null ->
                        applyActiveJob(withUser, resp.jobId, resp.status, resp.progress, resp.pollAfterMs)
                    resp.replies.isNotEmpty() ->
                        applyReplies(withUser, resp.replies)
                    else -> withUser.copy(state = SupportApi.STATE_ANSWERED, progressStage = null)
                }
                store().saveRecord(updated)
                if (resp.status == AiAgentModels.STATUS_FAILED) {
                    SupportApi.FixRequestResult.Failed(resp.error?.message)
                } else {
                    SupportApi.FixRequestResult.Started(
                        fixes = store().toSupportConversation(updated).fixes,
                        prompted = resp.prompted || !resp.needsCpuRun,
                    )
                }
            }
            is ApiResult.HttpError -> {
                store().saveRecord(applyFailure(withUser, result.message, AiAgentModels.TURN_FIX_REQUEST, null))
                SupportApi.FixRequestResult.Failed(result.message)
            }
            is ApiResult.NetworkError -> {
                val errorMessage = result.exception.message ?: "Network error"
                store().saveRecord(applyFailure(withUser, errorMessage, AiAgentModels.TURN_FIX_REQUEST, null))
                SupportApi.FixRequestResult.Failed("network")
            }
        }
    }

    suspend fun setOutcome(conversationId: String, solved: Boolean, note: String? = null): ApiResult<SupportApi.Conversation> {
        val existing = store().getRecord(conversationId) ?: return ApiResult.HttpError(404, "not_found")
        val nextState = if (solved) SupportApi.STATE_SOLVED else SupportApi.STATE_ANSWERED
        val (updated, _) = appendMessage(
            record = existing.copy(state = nextState, outcome = solved),
            kind = SupportApi.KIND_NOTICE,
            text = "",
            noticeType = "outcome",
            noticeSolved = solved,
            noticeNote = note,
        )
        store().saveRecord(updated)
        if (AiServerConfig.isConfigured()) {
            val outcomeReport = if (solved) {
                withContext(Dispatchers.IO) {
                    AiContextCollector.liveConfigsReport(appContext, updated.appId, updated.game)
                }
            } else {
                null
            }
            val request = buildRequest(
                updated,
                AiAgentModels.TURN_OUTCOME,
                report = outcomeReport,
                feedback = AiAgentModels.FeedbackPayload(kind = "outcome", solved = solved, note = note),
            )
            runCatching { activeTransport().handoff(request) }
        }
        return ApiResult.Success(store().toSupportConversation(updated))
    }

    suspend fun reportPatchOutcome(conversationId: String, patchsetId: String, status: String, detail: String?) {
        if (!AiServerConfig.isConfigured()) return
        val record = store().getRecord(conversationId) ?: return
        val request = buildRequest(
            record,
            AiAgentModels.TURN_PATCH_OUTCOME,
            feedback = AiAgentModels.FeedbackPayload(
                kind = "patch_outcome",
                targetId = patchsetId,
                status = status,
                detail = detail?.take(500),
            ),
        )
        runCatching { activeTransport().handoff(request) }
    }

    suspend fun reportComponentOutcome(conversationId: String, componentId: String, status: String, detail: String?) {
        if (!AiServerConfig.isConfigured()) return
        val record = store().getRecord(conversationId) ?: return
        val request = buildRequest(
            record,
            AiAgentModels.TURN_COMPONENT_OUTCOME,
            feedback = AiAgentModels.FeedbackPayload(
                kind = "component_outcome",
                targetId = componentId,
                status = status,
                detail = detail?.take(500),
            ),
        )
        runCatching { activeTransport().handoff(request) }
    }

    suspend fun pollJobOnce(conversationId: String): ApiResult<SupportApi.Conversation> {
        val record = store().getRecord(conversationId) ?: return ApiResult.HttpError(404, "not_found")
        val jobId = record.activeJobId ?: return ApiResult.Success(store().toSupportConversation(record))
        if (!AiServerConfig.isConfigured()) {
            return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        }
        return when (val result = activeTransport().pollJob(jobId)) {
            is ApiResult.Success -> {
                val resp = result.data
                val updated = when {
                    resp.status == AiAgentModels.STATUS_COMPLETED -> applyReplies(record, resp.replies)
                    resp.status == AiAgentModels.STATUS_FAILED ->
                        applyFailure(record, resp.error?.message ?: "Analysis failed", record.lastFailedTurnType, record.lastFailedText)
                    else -> applyActiveJob(record, jobId, resp.status, resp.progress, resp.pollAfterMs)
                }
                store().saveRecord(updated)
                if (resp.status == AiAgentModels.STATUS_COMPLETED) {
                    val all = listConversations()
                    SupportReplyWatcher.observe(all)
                }
                ApiResult.Success(store().toSupportConversation(updated))
            }
            is ApiResult.HttpError -> {
                if (result.code == 404) {
                    val failed = applyFailure(record, "Job no longer exists on server", record.lastFailedTurnType, record.lastFailedText)
                    store().saveRecord(failed)
                }
                result
            }
            is ApiResult.NetworkError -> result
        }
    }

    suspend fun pollAllWaitingJobs(): Boolean {
        if (!AiServerConfig.isConfigured()) return false
        val records = store().listRecords().filter { it.activeJobId != null }
        var anyStillWaiting = false
        for (record in records) {
            when (val res = pollJobOnce(record.id)) {
                is ApiResult.Success -> if (res.data.awaitingReply) anyStillWaiting = true
                is ApiResult.NetworkError -> anyStillWaiting = true
                is ApiResult.HttpError -> Unit
            }
        }
        return anyStillWaiting
    }

    suspend fun retryLastFailed(conversationId: String): ApiResult<SupportApi.Posted> {
        if (!AiServerConfig.isConfigured()) {
            return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        }
        val record = store().getRecord(conversationId) ?: return ApiResult.HttpError(404, "not_found")
        val turnType = record.lastFailedTurnType ?: AiAgentModels.TURN_MESSAGE
        val text = record.lastFailedText ?: record.messages.lastOrNull { it.kind == SupportApi.KIND_USER }?.text ?: "Retry"
        val updated = record.copy(
            state = SupportApi.STATE_WAITING,
            progressStage = SupportApi.STAGE_QUEUED,
            progressStartedAt = System.currentTimeMillis(),
            progressUpdatedAt = System.currentTimeMillis(),
            progressDetail = null,
            lastError = null,
        )
        store().saveRecord(updated)
        val request = buildRequest(updated, turnType, messageText = text)
        return executeHandoff(updated, null, turnType, text, request)
    }

    suspend fun deleteConversation(conversationId: String) {
        val existing = store().getRecord(conversationId)
        val jobId = existing?.activeJobId
        if (jobId != null && AiServerConfig.isConfigured()) {
            runCatching { activeTransport().cancelJob(jobId) }
        }
        store().deleteRecord(conversationId)
        SupportReplyWatcher.remove(conversationId)
    }

    suspend fun clearAllConversations() {
        store().clearAll()
        SupportReplyWatcher.clearAll()
    }

    suspend fun downloadArtifact(
        url: String,
        destination: File,
        maxBytes: Long = Long.MAX_VALUE,
        onProgress: ((Float) -> Unit)? = null,
    ): ApiResult<String> = activeTransport().downloadArtifact(url, destination, maxBytes, onProgress)

    suspend fun downloadAttachment(url: String, destination: File): ApiResult<File> =
        when (val result = activeTransport().downloadArtifact(url, destination)) {
            is ApiResult.Success -> ApiResult.Success(destination)
            is ApiResult.HttpError -> result
            is ApiResult.NetworkError -> result
        }

    private suspend fun executeHandoff(
        record: LocalSupportStore.LocalConversationRecord,
        userMsg: LocalSupportStore.LocalMessageRecord?,
        turnType: String,
        failedText: String?,
        request: AiAgentModels.HandoffRequest,
        attachments: AiAgentModels.DiagnosticAttachments = AiAgentModels.DiagnosticAttachments.EMPTY,
        onProgress: ((Float) -> Unit)? = null,
    ): ApiResult<SupportApi.Posted> = when (
        val result = activeTransport().handoff(request, attachments, onProgress)
    ) {
        is ApiResult.Success -> {
            val resp = result.data
            val updated = when {
                resp.status == AiAgentModels.STATUS_FAILED ->
                    applyFailure(record, resp.error?.message ?: "Agent request failed", turnType, failedText)
                resp.isActive && resp.jobId != null ->
                    applyActiveJob(record, resp.jobId, resp.status, resp.progress, resp.pollAfterMs)
                resp.replies.isNotEmpty() ->
                    applyReplies(record, resp.replies)
                else -> record.copy(state = SupportApi.STATE_ANSWERED, activeJobId = null, progressStage = null)
            }
            store().saveRecord(updated)
            if (resp.status == AiAgentModels.STATUS_FAILED) {
                ApiResult.HttpError(502, resp.error?.message ?: "agent_error")
            } else {
                ApiResult.Success(
                    SupportApi.Posted(
                        message = userMsg?.let { store().toSupportMessage(it) },
                        conversation = store().toSupportConversation(updated),
                    ),
                )
            }
        }
        is ApiResult.HttpError -> {
            val failed = applyFailure(record, result.message.ifBlank { "HTTP ${result.code}" }, turnType, failedText)
            store().saveRecord(failed)
            result
        }
        is ApiResult.NetworkError -> {
            val failed = applyFailure(record, result.exception.message ?: "Network error", turnType, failedText)
            store().saveRecord(failed)
            result
        }
    }
}

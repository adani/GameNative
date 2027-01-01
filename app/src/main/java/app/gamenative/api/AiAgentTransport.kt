package app.gamenative.api

import android.os.SystemClock
import app.gamenative.utils.executeCancellable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber

interface AiAgentTransport {
    suspend fun health(
        baseUrlOverride: String? = null,
        apiKeyOverride: String? = null,
    ): ApiResult<AiAgentModels.HealthResponse>

    suspend fun handoff(
        payload: AiAgentModels.HandoffRequest,
        attachments: AiAgentModels.DiagnosticAttachments = AiAgentModels.DiagnosticAttachments.EMPTY,
        onProgress: ((Float) -> Unit)? = null,
    ): ApiResult<AiAgentModels.HandoffResponse>

    suspend fun pollJob(jobId: String): ApiResult<AiAgentModels.JobResponse>

    suspend fun cancelJob(jobId: String): ApiResult<Unit>

    suspend fun beginFileUpload(
        conversationId: String,
        requestId: String,
        path: String,
        size: Long,
        sha256: String,
    ): ApiResult<AiAgentModels.FileBeginResponse>

    suspend fun uploadFile(
        slot: AiAgentModels.FileBeginResponse,
        file: File,
        size: Long,
        sha256: String,
        onProgress: ((Float) -> Unit)? = null,
    ): ApiResult<Unit>

    suspend fun downloadArtifact(
        url: String,
        destination: File,
        maxBytes: Long = Long.MAX_VALUE,
        onProgress: ((Float) -> Unit)? = null,
    ): ApiResult<String>
}

class HttpAiAgentTransport(
    private val client: OkHttpClient = GameNativeApi.httpClient,
) : AiAgentTransport {

    private val transferClient by lazy {
        client.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .writeTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val octetType = "application/octet-stream".toMediaType()

    private fun configuredBaseUrl(override: String? = null): String? =
        if (override != null) AiServerConfig.normalizeBaseUrl(override) else AiServerConfig.effectiveBaseUrl()

    private fun Request.Builder.applyHeaders(
        resolvedUrl: String,
        baseUrl: String,
        apiKeyOverride: String? = null,
    ): Request.Builder {
        header(SupportApi.FEATURES_HEADER, SupportApi.FEATURES)
        val key = if (apiKeyOverride != null) {
            apiKeyOverride.trim().takeIf { it.isNotEmpty() }
        } else {
            AiServerConfig.apiKeyOrNull()
        }
        if (key != null && AiServerConfig.isSameOrigin(resolvedUrl, baseUrl)) {
            header("Authorization", "Bearer $key")
        }
        return this
    }

    private class ProgressBody(
        private val delegate: RequestBody,
        private val onProgress: (Float) -> Unit,
        private val expectedLength: Long = -1L,
    ) : RequestBody() {
        override fun contentType(): MediaType? = delegate.contentType()
        override fun contentLength(): Long = delegate.contentLength()

        override fun writeTo(sink: BufferedSink) {
            val total = contentLength().takeIf { it > 0 } ?: expectedLength
            var written = 0L
            val counting = object : ForwardingSink(sink) {
                override fun write(source: Buffer, byteCount: Long) {
                    super.write(source, byteCount)
                    written += byteCount
                    if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                }
            }
            val buffered = counting.buffer()
            delegate.writeTo(buffered)
            buffered.flush()
        }
    }

    private class FileStreamBody(
        private val file: File,
        private val length: Long,
        private val job: kotlinx.coroutines.Job,
        private val onProgress: ((Float) -> Unit)?,
    ) : RequestBody() {
        override fun contentType(): MediaType = "application/octet-stream".toMediaType()
        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) {
            file.inputStream().use { input ->
                val buffer = ByteArray(TRANSFER_BUFFER)
                var written = 0L
                while (written < length) {
                    if (!job.isActive) throw InterruptedIOException("cancelled")
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), length - written).toInt())
                    if (read < 0) break
                    sink.write(buffer, 0, read)
                    written += read
                    if (length > 0) onProgress?.invoke((written.toFloat() / length).coerceIn(0f, 1f))
                }
            }
        }
    }

    private suspend fun <T> executeJson(
        name: String,
        baseUrl: String?,
        request: Request,
        parser: (JSONObject) -> T,
    ): ApiResult<T> = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    val message = AiAgentModels.parseErrorMessage(body)
                    Timber.tag(TAG).w("$name HTTP ${response.code}: $message")
                    return@withContext ApiResult.HttpError(response.code, message)
                }
                val json = if (body.isBlank()) JSONObject() else JSONObject(body)
                ApiResult.Success(parser(json))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Timber.tag(TAG).e(e, "$name returned unreadable JSON")
            ApiResult.NetworkError(IOException("Unreadable server response", e))
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            Timber.tag(TAG).w(e, "$name failed (baseUrl=$baseUrl)")
            ApiResult.NetworkError(e)
        }
    }

    override suspend fun health(
        baseUrlOverride: String?,
        apiKeyOverride: String?,
    ): ApiResult<AiAgentModels.HealthResponse> {
        val baseUrl = configuredBaseUrl(baseUrlOverride)
            ?: return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        val url = "$baseUrl/v1/health"
        val request = Request.Builder()
            .url(url)
            .applyHeaders(url, baseUrl, apiKeyOverride)
            .get()
            .build()
        return executeJson("health", baseUrl, request) { AiAgentModels.parseHealth(it) }
    }

    override suspend fun handoff(
        payload: AiAgentModels.HandoffRequest,
        attachments: AiAgentModels.DiagnosticAttachments,
        onProgress: ((Float) -> Unit)?,
    ): ApiResult<AiAgentModels.HandoffResponse> {
        val baseUrl = configuredBaseUrl()
            ?: return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        val existingParts = attachments.existing()
        val effectivePayload = if (payload.report != null && existingParts.isNotEmpty()) {
            val reportCopy = JSONObject(payload.report.toString())
                .put("attached", JSONArray(existingParts.keys.map { it.partName }))
            payload.copy(report = reportCopy)
        } else {
            payload
        }
        val payloadJson = effectivePayload.toJson().toString()
        val body: RequestBody = if (existingParts.isNotEmpty()) {
            val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
            builder.addFormDataPart("payload", null, payloadJson.toRequestBody(jsonType))
            var expected = payloadJson.toByteArray().size.toLong()
            existingParts.forEach { (kind, file) ->
                builder.addFormDataPart(
                    kind.partName,
                    kind.filename,
                    file.asRequestBody(kind.mediaType.toMediaType()),
                )
                expected += file.length()
            }
            val multipart = builder.build()
            if (onProgress == null) multipart else ProgressBody(multipart, onProgress, expected)
        } else {
            payloadJson.toRequestBody(jsonType)
        }

        val url = "$baseUrl/v1/handoff"
        val request = Request.Builder()
            .url(url)
            .applyHeaders(url, baseUrl)
            .post(body)
            .build()
        return executeJson("handoff", baseUrl, request) { AiAgentModels.parseHandoffResponse(it, baseUrl) }
    }

    override suspend fun pollJob(jobId: String): ApiResult<AiAgentModels.JobResponse> {
        val baseUrl = configuredBaseUrl()
            ?: return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        val url = "$baseUrl/v1/jobs/$jobId"
        val request = Request.Builder()
            .url(url)
            .applyHeaders(url, baseUrl)
            .get()
            .build()
        return executeJson("jobs/poll", baseUrl, request) { AiAgentModels.parseJobResponse(it, baseUrl) }
    }

    override suspend fun cancelJob(jobId: String): ApiResult<Unit> {
        val baseUrl = configuredBaseUrl()
            ?: return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        val url = "$baseUrl/v1/jobs/$jobId/cancel"
        val request = Request.Builder()
            .url(url)
            .applyHeaders(url, baseUrl)
            .post("{}".toRequestBody(jsonType))
            .build()
        return executeJson("jobs/cancel", baseUrl, request) { }
    }

    override suspend fun beginFileUpload(
        conversationId: String,
        requestId: String,
        path: String,
        size: Long,
        sha256: String,
    ): ApiResult<AiAgentModels.FileBeginResponse> {
        val baseUrl = configuredBaseUrl()
            ?: return ApiResult.HttpError(400, SupportApi.REASON_NOT_CONFIGURED)
        val url = "$baseUrl/v1/files/begin"
        val json = JSONObject()
            .put("conversation_id", conversationId)
            .put("request_id", requestId)
            .put("path", path)
            .put("size", size)
            .put("sha256", sha256)
        val request = Request.Builder()
            .url(url)
            .applyHeaders(url, baseUrl)
            .post(json.toString().toRequestBody(jsonType))
            .build()
        return executeJson("files/begin", baseUrl, request) { AiAgentModels.parseFileBeginResponse(it, baseUrl) }
    }

    override suspend fun uploadFile(
        slot: AiAgentModels.FileBeginResponse,
        file: File,
        size: Long,
        sha256: String,
        onProgress: ((Float) -> Unit)?,
    ): ApiResult<Unit> = withContext(Dispatchers.IO) {
        val baseUrl = configuredBaseUrl()
        val resolved = if (AiServerConfig.isAllowedArtifactUrl(slot.putUrl, baseUrl)) {
            AiServerConfig.resolveEndpoint(slot.putUrl, baseUrl)
        } else {
            null
        } ?: return@withContext ApiResult.HttpError(400, "bad_url")
        try {
            val builder = Request.Builder()
                .url(resolved)
                .header("X-Sha256", sha256)
            slot.headers.forEach { (k, v) -> builder.header(k, v) }
            if (baseUrl != null && AiServerConfig.isSameOrigin(resolved, baseUrl)) {
                AiServerConfig.apiKeyOrNull()?.let { builder.header("Authorization", "Bearer $it") }
            }
            val body = FileStreamBody(file, size, coroutineContext.job, onProgress)
            val request = when (slot.method.uppercase()) {
                "POST" -> builder.post(body).build()
                else -> builder.put(body).build()
            }
            transferClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val message = AiAgentModels.parseErrorMessage(response.body.string())
                    Timber.tag(TAG).w("files/upload HTTP ${response.code}: $message")
                    return@withContext ApiResult.HttpError(response.code, message)
                }
            }
            ApiResult.Success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            Timber.tag(TAG).w(e, "files/upload failed")
            ApiResult.NetworkError(e)
        }
    }

    override suspend fun downloadArtifact(
        url: String,
        destination: File,
        maxBytes: Long,
        onProgress: ((Float) -> Unit)?,
    ): ApiResult<String> = withContext(Dispatchers.IO) {
        val baseUrl = configuredBaseUrl()
        val resolved = if (AiServerConfig.isAllowedArtifactUrl(url, baseUrl)) {
            AiServerConfig.resolveEndpoint(url, baseUrl)
        } else {
            null
        } ?: return@withContext ApiResult.HttpError(400, "bad_url")
        try {
            destination.parentFile?.mkdirs()
            val job = coroutineContext.job
            val builder = Request.Builder().url(resolved).get()
            if (baseUrl != null && AiServerConfig.isSameOrigin(resolved, baseUrl)) {
                AiServerConfig.apiKeyOrNull()?.let { builder.header("Authorization", "Bearer $it") }
            }
            val result: Pair<String?, Int> = transferClient.newCall(builder.build()).executeCancellable { response ->
                if (!response.isSuccessful) return@executeCancellable null to response.code
                val total = response.body.contentLength()
                if (total > maxBytes) throw IOException("download of $total bytes exceeds $maxBytes")
                val digest = MessageDigest.getInstance("SHA-256")
                response.body.byteStream().use { input ->
                    destination.outputStream().use { output ->
                        val buffer = ByteArray(TRANSFER_BUFFER)
                        var read = 0L
                        while (true) {
                            if (!job.isActive) throw InterruptedIOException("cancelled")
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            read += count
                            if (read > maxBytes) throw IOException("download exceeds $maxBytes bytes")
                            if (total > 0) onProgress?.invoke((read.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) } to response.code
            }
            val hash = result.first
            if (hash == null) {
                destination.delete()
                return@withContext ApiResult.HttpError(result.second, "")
            }
            ApiResult.Success(hash)
        } catch (e: CancellationException) {
            destination.delete()
            throw e
        } catch (e: Exception) {
            destination.delete()
            coroutineContext.ensureActive()
            Timber.tag(TAG).w(e, "artifact download failed")
            ApiResult.NetworkError(e)
        }
    }

    companion object {
        private const val TAG = "HttpAiAgentTransport"
        private const val TRANSFER_BUFFER = 256 * 1024
    }
}

class LocalMockAiAgentTransport(
    private val stageDelayMs: Long = 1_200L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val elapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
) : AiAgentTransport {

    private data class MockJob(
        val jobId: String,
        val startedWallMs: Long,
        val startedElapsedMs: Long,
        val stages: List<String>,
        val detail: String,
        val replyJson: JSONObject? = null,
        val errorJson: JSONObject? = null,
        @Volatile var cancelled: Boolean = false,
    )

    private val jobs = ConcurrentHashMap<String, MockJob>()
    private val artifacts = ConcurrentHashMap<String, ByteArray>()

    private fun buildComponentZip(versionName: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            val meta = JSONObject()
                .put("schemaVersion", 1)
                .put("name", versionName)
                .put("description", "Built-in mock Turnip driver")
                .put("libraryName", "libvulkan_freedreno_mock.so")
                .toString(2)
            zos.putNextEntry(ZipEntry("meta.json"))
            zos.write(meta.toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("libvulkan_freedreno_mock.so"))
            zos.write("MOCK-ADRENOTOOLS-DRIVER-PLACEHOLDER".toByteArray())
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    override suspend fun health(
        baseUrlOverride: String?,
        apiKeyOverride: String?,
    ): ApiResult<AiAgentModels.HealthResponse> = ApiResult.Success(
        AiAgentModels.HealthResponse(
            ok = true,
            service = "gamenative-builtin-mock",
            version = "1.0.0",
            agent = "Built-in mock agent",
            capabilities = listOf("handoff", "async_jobs", "files_upload", "patches", "components", "listings", "registry"),
        ),
    )

    override suspend fun handoff(
        payload: AiAgentModels.HandoffRequest,
        attachments: AiAgentModels.DiagnosticAttachments,
        onProgress: ((Float) -> Unit)?,
    ): ApiResult<AiAgentModels.HandoffResponse> {
        onProgress?.invoke(1f)
        when (payload.turnType) {
            AiAgentModels.TURN_OUTCOME,
            AiAgentModels.TURN_PATCH_OUTCOME,
            AiAgentModels.TURN_COMPONENT_OUTCOME,
            -> return ApiResult.Success(
                AiAgentModels.parseHandoffResponse(JSONObject().put("status", AiAgentModels.STATUS_ACKNOWLEDGED)),
            )
        }

        val gameName = payload.game.name.ifBlank { "your game" }
        val text = payload.messageText.orEmpty()
        val lower = text.lowercase()
        val jobId = "mock-${UUID.randomUUID().toString().take(10)}"
        val nowWall = clockMs()
        val nowElapsed = elapsedMs()
        val attachedNames = attachments.partNames()
        val intent = payload.report?.optString("intent")?.takeIf { it.isNotBlank() } ?: AiAgentModels.INTENT_FIX

        val (replyJson, errorJson, stages, detail) = buildMockOutcome(
            turnType = payload.turnType,
            gameName = gameName,
            gpu = payload.device.gpu,
            container = payload.container,
            intent = intent,
            text = text,
            lower = lower,
            historySize = payload.history.size,
            filesContext = payload.filesContext,
            attachedNames = attachedNames,
        )

        val job = MockJob(
            jobId = jobId,
            startedWallMs = nowWall,
            startedElapsedMs = nowElapsed,
            stages = stages,
            detail = detail,
            replyJson = replyJson,
            errorJson = errorJson,
        )
        jobs[jobId] = job
        val responseJson = snapshotJson(job, nowWall, nowElapsed)
            .put("prompted", payload.turnType == AiAgentModels.TURN_FIX_REQUEST)
        return ApiResult.Success(AiAgentModels.parseHandoffResponse(responseJson, MOCK_BASE_URL))
    }

    override suspend fun pollJob(jobId: String): ApiResult<AiAgentModels.JobResponse> {
        val job = jobs[jobId] ?: return ApiResult.HttpError(404, "job_not_found")
        val responseJson = snapshotJson(job, clockMs(), elapsedMs())
        return ApiResult.Success(AiAgentModels.parseJobResponse(responseJson, MOCK_BASE_URL))
    }

    override suspend fun cancelJob(jobId: String): ApiResult<Unit> {
        jobs[jobId]?.cancelled = true
        return ApiResult.Success(Unit)
    }

    override suspend fun beginFileUpload(
        conversationId: String,
        requestId: String,
        path: String,
        size: Long,
        sha256: String,
    ): ApiResult<AiAgentModels.FileBeginResponse> {
        val fileId = "mock-file-${UUID.randomUUID().toString().take(8)}"
        return ApiResult.Success(
            AiAgentModels.FileBeginResponse(
                fileId = fileId,
                putUrl = "$MOCK_BASE_URL/v1/files/blob/$fileId",
                method = "PUT",
                headers = emptyMap(),
                expiresAt = clockMs() + 15 * 60_000L,
            ),
        )
    }

    override suspend fun uploadFile(
        slot: AiAgentModels.FileBeginResponse,
        file: File,
        size: Long,
        sha256: String,
        onProgress: ((Float) -> Unit)?,
    ): ApiResult<Unit> {
        onProgress?.invoke(1f)
        return ApiResult.Success(Unit)
    }

    override suspend fun downloadArtifact(
        url: String,
        destination: File,
        maxBytes: Long,
        onProgress: ((Float) -> Unit)?,
    ): ApiResult<String> = withContext(Dispatchers.IO) {
        val id = url.substringAfterLast('/')
        val bytes = artifacts[id] ?: return@withContext ApiResult.HttpError(404, "artifact_not_found")
        if (bytes.size.toLong() > maxBytes) return@withContext ApiResult.HttpError(413, "too_large")
        destination.parentFile?.mkdirs()
        destination.writeBytes(bytes)
        onProgress?.invoke(1f)
        ApiResult.Success(sha256(bytes))
    }

    private fun snapshotJson(job: MockJob, nowWall: Long, nowElapsed: Long): JSONObject {
        val startedIso = Instant.ofEpochMilli(job.startedWallMs).toString()
        val updatedIso = Instant.ofEpochMilli(nowWall).toString()
        if (job.cancelled) {
            return JSONObject()
                .put("job_id", job.jobId)
                .put("status", AiAgentModels.STATUS_FAILED)
                .put(
                    "progress",
                    JSONObject()
                        .put("stage", SupportApi.STAGE_FAILED)
                        .put("started_at", startedIso)
                        .put("updated_at", updatedIso)
                        .put("detail", "Cancelled"),
                )
                .put("error", JSONObject().put("code", "cancelled").put("message", "Cancelled by user").put("retryable", true))
        }
        val elapsed = (nowElapsed - job.startedElapsedMs).coerceAtLeast(0L)
        val stageIndex = if (stageDelayMs <= 0L) job.stages.size else (elapsed / stageDelayMs).toInt()
        if (stageIndex < job.stages.size) {
            val stage = job.stages[stageIndex]
            return JSONObject()
                .put("job_id", job.jobId)
                .put("status", stage)
                .put("poll_after_ms", AiAgentModels.MIN_POLL_AFTER_MS)
                .put(
                    "progress",
                    JSONObject()
                        .put("stage", stage)
                        .put("position", if (stage == SupportApi.STAGE_QUEUED) 0 else JSONObject.NULL)
                        .put("eta_seconds", ((job.stages.size * stageDelayMs - elapsed).coerceAtLeast(0L) + 999L) / 1000L)
                        .put("started_at", startedIso)
                        .put("updated_at", updatedIso)
                        .put("detail", job.detail),
                )
        }
        if (job.errorJson != null) {
            return JSONObject()
                .put("job_id", job.jobId)
                .put("status", AiAgentModels.STATUS_FAILED)
                .put(
                    "progress",
                    JSONObject()
                        .put("stage", SupportApi.STAGE_FAILED)
                        .put("started_at", startedIso)
                        .put("updated_at", updatedIso)
                        .put("detail", job.errorJson.optString("message")),
                )
                .put("error", job.errorJson)
        }
        return JSONObject()
            .put("job_id", job.jobId)
            .put("status", AiAgentModels.STATUS_COMPLETED)
            .put(
                "progress",
                JSONObject()
                    .put("stage", SupportApi.STAGE_ANSWERED)
                    .put("started_at", startedIso)
                    .put("updated_at", updatedIso)
                    .put("detail", "Analysis complete"),
            )
            .put("reply", job.replyJson)
    }

    private data class MockPlan(
        val replyJson: JSONObject?,
        val errorJson: JSONObject?,
        val stages: List<String>,
        val detail: String,
    )

    private fun buildMockOutcome(
        turnType: String,
        gameName: String,
        gpu: String,
        container: AiAgentModels.ContainerInfo?,
        intent: String,
        text: String,
        lower: String,
        historySize: Int,
        filesContext: AiAgentModels.FilesContext?,
        attachedNames: List<String>,
    ): MockPlan {
        if ("error" in lower || "fail" in lower) {
            return MockPlan(
                replyJson = null,
                errorJson = JSONObject()
                    .put("code", "mock_agent_error")
                    .put("message", "Simulated mock agent failure triggered for testing.")
                    .put("retryable", true),
                stages = listOf(SupportApi.STAGE_QUEUED, SupportApi.STAGE_ANALYSING),
                detail = "Simulating failure",
            )
        }
        if (turnType == AiAgentModels.TURN_FIX_REQUEST) {
            return MockPlan(
                replyJson = mockPatchReply(gameName, "Mock custom fix registry tweak"),
                errorJson = null,
                stages = listOf(SupportApi.STAGE_QUEUED, SupportApi.STAGE_ANALYSING, SupportApi.STAGE_BUILDING),
                detail = "Building a mock custom fix",
            )
        }
        if (turnType == AiAgentModels.TURN_LISTING) {
            val count = filesContext?.listings?.sumOf { it.entries.length() } ?: 0
            return MockPlan(
                replyJson = JSONObject()
                    .put(
                        "text",
                        "Received folder listing (**$count** entries) for **$gameName**. " +
                            "Reply with `patch` or `component` to test other actions.",
                    )
                    .put("author_name", "Built-in Mock Agent"),
                errorJson = null,
                stages = listOf(SupportApi.STAGE_ANALYSING),
                detail = "Inspecting folder listing",
            )
        }
        if (turnType == AiAgentModels.TURN_FILES_UPLOADED) {
            val count = filesContext?.uploadedFiles?.size ?: 0
            return MockPlan(
                replyJson = JSONObject()
                    .put("text", "Received $count uploaded file(s) for **$gameName** (simulated offline upload).")
                    .put("author_name", "Built-in Mock Agent"),
                errorJson = null,
                stages = listOf(SupportApi.STAGE_ANALYSING),
                detail = "Inspecting uploaded files",
            )
        }
        if ("files" in lower || "list" in lower) {
            val reqId = "req-${UUID.randomUUID().toString().take(12)}"
            return MockPlan(
                replyJson = JSONObject()
                    .put("text", "Please send the install folder listing for **$gameName** so I can inspect it.")
                    .put("author_name", "Built-in Mock Agent")
                    .put(
                        "files_request",
                        JSONObject()
                            .put("v", 1)
                            .put("requestId", reqId)
                            .put("note", "Built-in mock file request.")
                            .put(
                                "files",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("path", ".")
                                            .put("list", true)
                                            .put("depth", 1)
                                            .put("why", "Inspect top-level files"),
                                    ),
                            ),
                    ),
                errorJson = null,
                stages = listOf(SupportApi.STAGE_ANALYSING),
                detail = "Preparing file request",
            )
        }
        if ("patch" in lower || "registry" in lower) {
            return MockPlan(
                replyJson = mockPatchReply(gameName, "Write safe mock diagnostic values to HKCU\\Software\\GameNativeMock"),
                errorJson = null,
                stages = listOf(SupportApi.STAGE_ANALYSING),
                detail = "Drafting mock registry patch",
            )
        }
        if ("component" in lower) {
            val version = "turnip-mock-1.0.0"
            val artifactId = "$version.zip"
            val zipBytes = buildComponentZip(version)
            artifacts[artifactId] = zipBytes
            val hash = sha256(zipBytes)
            val compId = "comp-${UUID.randomUUID().toString().take(12)}"
            return MockPlan(
                replyJson = JSONObject()
                    .put("text", "Generated an offline mock **Turnip** component (`$version`) with verified SHA-256.")
                    .put("author_name", "Built-in Mock Agent")
                    .put(
                        "component",
                        JSONObject()
                            .put("v", 1)
                            .put("componentId", compId)
                            .put("summary", "Built-in mock Turnip driver package")
                            .put(
                                "component",
                                JSONObject()
                                    .put("type", "turnip")
                                    .put("packageFormat", "adrenotools-zip")
                                    .put("versionName", version)
                                    .put("artifactKey", "artifacts/$artifactId")
                                    .put("artifactUrl", "$MOCK_BASE_URL/v1/artifacts/$artifactId")
                                    .put("sha256", hash)
                                    .put("size", zipBytes.size.toLong())
                                    .put("source", JSONObject().put("repo", "GameNative/mesa-turnip-mock").put("ref", "main")),
                            )
                            .put("apply", JSONObject().put("key", "graphicsDriverConfig.version").put("value", version))
                            .put("rerun", true),
                    ),
                errorJson = null,
                stages = listOf(SupportApi.STAGE_QUEUED, SupportApi.STAGE_BUILDING),
                detail = "Packaging mock component",
            )
        }
        if (turnType == AiAgentModels.TURN_REPORT || turnType == AiAgentModels.TURN_LOGS) {
            val attachedSummary = if (attachedNames.isEmpty()) "none" else attachedNames.joinToString(", ")
            val runtimeSummary = container?.takeUnless { it.isEmpty }?.let { c ->
                listOfNotNull(
                    c.wineVersion?.let { "Wine `$it`" },
                    c.emulator?.let { e -> listOfNotNull(e, c.emulatorVersion).joinToString(" ") },
                    c.graphicsDriver?.let { d -> listOfNotNull(d, c.graphicsDriverVersion).joinToString(" ") },
                    c.dxWrapper?.let { dx -> listOfNotNull(dx, c.dxWrapperVersion).joinToString(" ") },
                ).joinToString(", ")
            }?.takeIf { it.isNotEmpty() } ?: "not provided"
            val artifactId = "mock-analysis-${UUID.randomUUID().toString().take(8)}.txt"
            val bytes = (
                "Built-in mock analysis for $gameName " +
                    "(intent: $intent, GPU: $gpu, runtime: $runtimeSummary, attached: $attachedSummary)\n"
                ).toByteArray()
            artifacts[artifactId] = bytes
            val isOptimize = intent == AiAgentModels.INTENT_OPTIMIZE
            val suggestion = if (isOptimize) {
                JSONObject()
                    .put("v", 1)
                    .put(
                        "changes",
                        JSONArray().put(
                            JSONObject()
                                .put("key", "envVars")
                                .put("name", "DXVK_HUD")
                                .put("op", "set")
                                .put("to", "fps,frametimes")
                                .put("why", "Measure frame pacing and FPS during the optimization rerun"),
                        ),
                    )
                    .put("rerun", true)
                    .put(
                        "run",
                        JSONObject()
                            .put("attach", JSONArray().put("perf").put("container_log"))
                            .put("minSeconds", 60)
                            .put("instruction", "Play through a demanding scene for 60 seconds to compare FPS and frame pacing."),
                    )
            } else {
                JSONObject()
                    .put("v", 1)
                    .put(
                        "changes",
                        JSONArray().put(
                            JSONObject()
                                .put("key", "envVars")
                                .put("name", "DXVK_HUD")
                                .put("op", "set")
                                .put("to", "fps")
                                .put("why", "Show live FPS during the mock diagnostic run"),
                        ),
                    )
                    .put("rerun", true)
                    .put("run", JSONObject().put("minSeconds", 30).put("instruction", "Run for 30 seconds."))
            }
            val leadLine = if (isOptimize) {
                "Here is an optimization-focused baseline suggestion (`DXVK_HUD=fps,frametimes`) with a 60s verification run."
            } else {
                "Here is a safe diagnostic suggestion (`DXVK_HUD=fps`)."
            }
            return MockPlan(
                replyJson = JSONObject()
                    .put(
                        "text",
                        "### Built-in mock analysis for **$gameName**\n\n" +
                            "- Intent: `$intent`\n" +
                            "- GPU: `$gpu`\n" +
                            "- Runtime: $runtimeSummary\n" +
                            "- Attached: `$attachedSummary`\n\n" +
                            "$leadLine " +
                            "Reply with `files`, `patch`, `component`, or `error` to test other flows.",
                    )
                    .put("author_name", "Built-in Mock Agent")
                    .put(
                        "attachments",
                        JSONArray().put(
                            JSONObject()
                                .put("filename", "mock_analysis.txt")
                                .put("size", bytes.size.toLong())
                                .put("url", "$MOCK_BASE_URL/v1/artifacts/$artifactId"),
                        ),
                    )
                    .put("suggestion", suggestion),
                errorJson = null,
                stages = listOf(SupportApi.STAGE_QUEUED, SupportApi.STAGE_ANALYSING),
                detail = if (isOptimize) "Profiling mock performance data" else "Reading mock diagnostic logs",
            )
        }
        return MockPlan(
            replyJson = JSONObject()
                .put(
                    "text",
                    "Built-in mock agent received your message for **$gameName** (history: $historySize).\n\n" +
                        "You wrote: _${text.ifBlank { "(empty)" }}_\n\n" +
                        "Try keywords: `files`, `patch`, `component`, or `error`.",
                )
                .put("author_name", "Built-in Mock Agent"),
            errorJson = null,
            stages = listOf(SupportApi.STAGE_ANALYSING),
            detail = "Thinking",
        )
    }

    private fun mockPatchReply(gameName: String, summary: String): JSONObject {
        val patchId = "patch-${UUID.randomUUID().toString().take(12)}"
        return JSONObject()
            .put("text", "Generated a safe mock **registry patch** for **$gameName** under `HKCU\\Software\\GameNativeMock`.")
            .put("author_name", "Built-in Mock Agent")
            .put(
                "patch",
                JSONObject()
                    .put("v", 1)
                    .put("patchsetId", patchId)
                    .put("summary", summary)
                    .put("rerun", true)
                    .put(
                        "ops",
                        JSONArray().put(
                            JSONObject()
                                .put("op", "regmerge")
                                .put("hive", "HKCU")
                                .put("key", "Software\\GameNativeMock")
                                .put(
                                    "values",
                                    JSONArray()
                                        .put(JSONObject().put("name", "DiagnosticsEnabled").put("type", "dword").put("data", "1"))
                                        .put(JSONObject().put("name", "Mode").put("type", "string").put("data", "mock-safe")),
                                ),
                        ),
                    ),
            )
    }

    companion object {
        const val MOCK_BASE_URL = "https://mock.local"
    }
}

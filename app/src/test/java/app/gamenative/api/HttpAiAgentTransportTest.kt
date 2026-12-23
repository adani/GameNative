package app.gamenative.api

import android.app.Application
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HttpAiAgentTransportTest {

    private lateinit var server: MockWebServer
    private lateinit var transport: HttpAiAgentTransport

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        AiServerConfig.resetTestOverrides()
        AiServerConfig.testUseMockOverride = false
        AiServerConfig.testBaseUrlOverride = server.url("").toString().trimEnd('/')
        transport = HttpAiAgentTransport(OkHttpClient())
    }

    @After
    fun tearDown() {
        AiServerConfig.resetTestOverrides()
        server.shutdown()
    }

    private fun sampleRequest(turnType: String = AiAgentModels.TURN_MESSAGE, text: String = "hello"): AiAgentModels.HandoffRequest =
        AiAgentModels.HandoffRequest(
            conversationId = "conv-1",
            turnId = "turn-1",
            turnType = turnType,
            appVersion = "1.4.2",
            features = SupportApi.FEATURES.split(','),
            gameAppId = "STEAM_123",
            gameName = "Test Game",
            device = AiAgentModels.DeviceInfo("Dev", "Model", "Mfg", "SoC", "GPU", "15"),
            messageText = text,
            report = if (turnType == AiAgentModels.TURN_REPORT) JSONObject().put("gameName", "Test Game") else null,
        )

    @Test
    fun healthSendsOptionalBearerAndParsesCapabilities() = runBlocking {
        AiServerConfig.testApiKeyOverride = "dev-key"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok":true,"service":"mock","version":"1.0","agent":"test-agent","capabilities":["handoff","patches"]}"""),
        )
        val result = transport.health()
        assertTrue(result is ApiResult.Success)
        val data = (result as ApiResult.Success).data
        assertTrue(data.ok)
        assertEquals("test-agent", data.agent)
        val recorded = server.takeRequest()
        assertEquals("/v1/health", recorded.path)
        assertEquals("Bearer dev-key", recorded.getHeader("Authorization"))
        assertEquals(SupportApi.FEATURES, recorded.getHeader(SupportApi.FEATURES_HEADER))
    }

    @Test
    fun multipartAsyncHandoffAndPollingResolveSuggestionAndAttachment() = runBlocking {
        val logFile = File.createTempFile("gn-log-", ".gz").apply {
            writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 0x08))
            deleteOnExit()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(
                    """
                    {
                      "job_id": "job-42",
                      "status": "queued",
                      "poll_after_ms": 1500,
                      "progress": {"stage": "queued", "position": 0, "eta_seconds": 10}
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "job_id": "job-42",
                      "status": "completed",
                      "reply": {
                        "text": "Found a fix",
                        "attachments": [{"filename": "notes.txt", "size": 5, "url": "/v1/artifacts/notes.txt"}],
                        "suggestion": {
                          "v": 1,
                          "changes": [{"key": "envVars", "name": "DXVK_HUD", "op": "set", "to": "fps"}],
                          "rerun": true
                        }
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val handoff = transport.handoff(sampleRequest(AiAgentModels.TURN_REPORT), logFile = logFile)
        assertTrue(handoff is ApiResult.Success)
        val accepted = (handoff as ApiResult.Success).data
        assertEquals("job-42", accepted.jobId)
        assertTrue(accepted.isActive)
        val sent = server.takeRequest()
        assertTrue(sent.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        assertTrue(sent.body.readUtf8().contains("name=\"log\""))

        val polled = transport.pollJob("job-42")
        assertTrue(polled is ApiResult.Success)
        val done = (polled as ApiResult.Success).data
        assertEquals(AiAgentModels.STATUS_COMPLETED, done.status)
        val reply = done.replies.single()
        assertEquals("Found a fix", reply.text)
        assertNotNull(reply.suggestionJson)
        assertTrue(reply.attachments.single().url!!.endsWith("/v1/artifacts/notes.txt"))
    }

    @Test
    fun syncJsonHandoffAndFileUploadAndDownloadWork() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"job_id":"j1","status":"completed","reply":{"text":"Sync reply"}}"""),
        )
        val syncRes = transport.handoff(sampleRequest(AiAgentModels.TURN_MESSAGE, "hi"))
        assertTrue(syncRes is ApiResult.Success)
        assertEquals("Sync reply", (syncRes as ApiResult.Success).data.replies.single().text)
        val syncReq = server.takeRequest()
        assertTrue(syncReq.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        assertNull(syncReq.getHeader("Authorization"))

        val content = "artifact-bytes".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
        val tmp = File.createTempFile("gn-up-", ".bin").apply {
            writeBytes(content)
            deleteOnExit()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"file_id":"f1","put_url":"/v1/files/blob/f1","method":"PUT"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"file_id":"f1"}"""))
        val begin = transport.beginFileUpload("conv-1", "req-1", "crash.dmp", content.size.toLong(), sha)
        assertTrue(begin is ApiResult.Success)
        server.takeRequest()
        val upload = transport.uploadFile((begin as ApiResult.Success).data, tmp, content.size.toLong(), sha)
        assertTrue(upload is ApiResult.Success)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/v1/files/blob/f1", putReq.path)
        assertEquals(sha, putReq.getHeader("X-Sha256"))

        val dest = File.createTempFile("gn-dl-", ".bin").apply { deleteOnExit() }
        server.enqueue(MockResponse().setResponseCode(200).setBody("artifact-bytes"))
        val dl = transport.downloadArtifact("/v1/artifacts/f1", dest)
        assertTrue(dl is ApiResult.Success)
        assertEquals(sha, (dl as ApiResult.Success).data)
        assertEquals("artifact-bytes", dest.readText())
    }

    @Test
    fun unconfiguredReturnsNotConfiguredError() = runBlocking {
        AiServerConfig.testBaseUrlOverride = ""
        val result = transport.health()
        assertTrue(result is ApiResult.HttpError)
        assertEquals(SupportApi.REASON_NOT_CONFIGURED, (result as ApiResult.HttpError).message)
    }

    @Test
    fun httpErrorExtractsEnvelopeMessage() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody("""{"error":{"code":"boom","message":"Backend crashed"}}"""),
        )
        val result = transport.pollJob("missing")
        assertTrue(result is ApiResult.HttpError)
        val err = result as ApiResult.HttpError
        assertEquals(500, err.code)
        assertEquals("Backend crashed", err.message)
    }
}

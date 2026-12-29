package app.gamenative.ui.screen.support

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiAgentTransport
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.LocalMockAiAgentTransport
import app.gamenative.optimize.Metrics
import app.gamenative.optimize.PostGameMetricsSummary
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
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
class PostGameAiHandoffTest {

    private lateinit var tempDir: File
    private lateinit var store: LocalSupportStore
    private lateinit var mockTransport: LocalMockAiAgentTransport

    @Before
    fun setUp() {
        app.gamenative.PrefManager.init(ApplicationProvider.getApplicationContext())
        tempDir = Files.createTempDirectory("gn-postgame-handoff-test").toFile()
        store = LocalSupportStore(tempDir)
        mockTransport = LocalMockAiAgentTransport(stageDelayMs = 0L)
        AiServerConfig.resetTestOverrides()
        AiServerConfig.testUseMockOverride = true
        LocalSupportRepository.installForTest(store, mockTransport)
    }

    @After
    fun tearDown() {
        LocalSupportRepository.resetForTest()
        AiServerConfig.resetTestOverrides()
        tempDir.deleteRecursively()
    }

    @Test
    fun returnsNotConfiguredWhenByoServerIsUnset() = runBlocking {
        AiServerConfig.testUseMockOverride = false
        AiServerConfig.testBaseUrlOverride = ""
        val app = ApplicationProvider.getApplicationContext<Application>()
        val outcome = PostGameAiHandoff.invoke(
            context = app,
            appId = "STEAM_10",
            gameName = "Cyberpunk 2077",
            summary = null,
            mode = PostGameAiHandoff.Mode.OPTIMIZE_CONFIG,
        )
        assertEquals(PostGameAiHandoff.Outcome.NotConfigured, outcome)
    }

    @Test
    fun optimizeHandoffPackagesMetricsIntoPromptAndStructuredReport() = runBlocking {
        val captured = mutableListOf<AiAgentModels.HandoffRequest>()
        val recordingTransport = object : AiAgentTransport by mockTransport {
            override suspend fun handoff(
                payload: AiAgentModels.HandoffRequest,
                attachments: AiAgentModels.DiagnosticAttachments,
                onProgress: ((Float) -> Unit)?,
            ): ApiResult<AiAgentModels.HandoffResponse> {
                captured += payload
                return mockTransport.handoff(payload, attachments, onProgress)
            }
        }
        LocalSupportRepository.installForTest(store, recordingTransport)

        val summary = PostGameMetricsSummary.fromMetrics(
            Metrics(
                gameplaySec = 600,
                steadyFps = 34.0,
                fpsP5 = 16.0,
                stutterShare = 0.05,
                fpsCap = 60,
                batteryTempStartC = 34,
                batteryTempC = 44,
                cpuTempMax = 85,
                throttleOnsetSec = 360,
                cls = "thermal_gpu",
            ),
        )
        val app = ApplicationProvider.getApplicationContext<Application>()
        val outcome = PostGameAiHandoff.invoke(
            context = app,
            appId = "STEAM_1091500",
            gameName = "Cyberpunk 2077",
            summary = summary,
            mode = PostGameAiHandoff.Mode.OPTIMIZE_CONFIG,
            diagnosisClass = "thermal_gpu",
        )
        assertTrue(outcome is PostGameAiHandoff.Outcome.Started)
        val started = outcome as PostGameAiHandoff.Outcome.Started
        assertNull(started.handoffError)

        val req = captured.single()
        assertEquals(AiAgentModels.TURN_REPORT, req.turnType)
        assertEquals("STEAM_1091500", req.game.appId)
        assertEquals("Cyberpunk 2077", req.game.name)
        assertEquals(AiAgentModels.INTENT_OPTIMIZE, req.report!!.getString("intent"))
        val sessionMetrics = req.report!!.getJSONObject("session_metrics")
        assertEquals(34, sessionMetrics.getInt("avg_fps"))
        assertEquals(60, sessionMetrics.getInt("target_fps"))
        assertEquals(16, sessionMetrics.getInt("fps_p5"))
        assertEquals(44, sessionMetrics.getInt("battery_temp_c"))
        assertTrue(req.messageText!!.contains("avg 34 / 60 fps"))
        assertTrue(req.messageText!!.contains("5% low 16 fps"))
        assertTrue(req.messageText!!.contains("battery 44°C"))

        LocalSupportRepository.pollJobOnce(started.conversationId)
        val page = LocalSupportRepository.getMessages(started.conversationId)!!
        assertEquals(2, page.messages.size)
        assertNotNull(page.messages.last().suggestion)
    }

    @Test
    fun crashHandoffSetsFixIntentCrashSymptomsAndFingerprint() {
        val summary = PostGameMetricsSummary.fromMetrics(
            Metrics(
                gameplaySec = 420,
                sessionLengthSec = 420,
                steadyFps = 48.0,
                fpsP5 = 29.0,
                fpsCap = 60,
                exitReason = "guest_terminated",
                crashKind = "exception",
                crashCode = "c0000005",
            ),
            trigger = PostGameMetricsSummary.TRIGGER_SUDDEN_CRASH,
        )
        val spec = PostGameAiHandoff.buildRequestSpec(
            gameName = "Elden Ring",
            summary = summary,
            mode = PostGameAiHandoff.Mode.FIX_CRASH,
        )
        assertEquals(AiAgentModels.INTENT_FIX, spec.intent)
        assertTrue("stability" in spec.goals)
        assertTrue("crash_ingame" in spec.symptoms)
        assertTrue(spec.promptText.contains("Elden Ring"))
        assertTrue(spec.promptText.contains("exception: c0000005"))
        assertTrue(spec.promptText.contains("avg 48 / 60 fps"))
    }

    @Test
    fun httpTransportSendsRealHandoffAndParsesSuggestionReply() = runBlocking {
        val liveUrl = (System.getProperty("gamenative.liveMockUrl") ?: System.getenv("GAMENATIVE_LIVE_MOCK_URL"))
            ?.takeIf { it.isNotBlank() }
        var mockServer: okhttp3.mockwebserver.MockWebServer? = null
        val baseUrl = if (liveUrl != null) {
            liveUrl
        } else {
            val server = okhttp3.mockwebserver.MockWebServer()
            server.enqueue(
                okhttp3.mockwebserver.MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """
                        {
                          "api_version": 1,
                          "status": "completed",
                          "replies": [
                            {
                              "text": "Lower resolution and cap FPS to 45 to cool battery.",
                              "author_name": "BYO Test Agent",
                              "suggestion": {
                                "v": 1,
                                "changes": [{"key": "screenSize", "to": "1280x720"}],
                                "rerun": true
                              }
                            }
                          ]
                        }
                        """.trimIndent(),
                    ),
            )
            server.start()
            mockServer = server
            server.url("").toString().trimEnd('/')
        }
        try {
            AiServerConfig.testUseMockOverride = false
            AiServerConfig.testBaseUrlOverride = baseUrl
            LocalSupportRepository.installForTest(store, null)

            val summary = PostGameMetricsSummary.fromMetrics(
                Metrics(
                    gameplaySec = 600,
                    steadyFps = 32.0,
                    fpsP5 = 15.0,
                    fpsCap = 60,
                    batteryTempC = 44,
                    cpuTempMax = 84,
                    cls = "thermal_gpu",
                ),
            )
            val app = ApplicationProvider.getApplicationContext<Application>()
            val outcome = PostGameAiHandoff.invoke(
                context = app,
                appId = "STEAM_292030",
                gameName = "The Witcher 3",
                summary = summary,
                mode = PostGameAiHandoff.Mode.OPTIMIZE_CONFIG,
                diagnosisClass = "thermal_gpu",
            )
            assertTrue(outcome is PostGameAiHandoff.Outcome.Started)
            val started = outcome as PostGameAiHandoff.Outcome.Started
            assertNull("Expected clean HTTP handoff, got error: ${started.handoffError}", started.handoffError)
            val page = LocalSupportRepository.getMessages(started.conversationId)!!
            assertTrue("Expected agent reply in conversation", page.messages.size >= 2)
            assertNotNull("Expected actionable suggestion card from BYO server", page.messages.last().suggestion)
            if (mockServer != null) {
                val recorded = mockServer.takeRequest()
                assertEquals("/v1/handoff", recorded.path)
                val payload = org.json.JSONObject(recorded.body.readUtf8())
                val metrics = payload.getJSONObject("report").getJSONObject("session_metrics")
                assertEquals(32, metrics.getInt("avg_fps"))
                assertEquals(60, metrics.getInt("target_fps"))
                assertEquals(15, metrics.getInt("fps_p5"))
                assertEquals(44, metrics.getInt("battery_temp_c"))
            }
        } finally {
            mockServer?.shutdown()
        }
    }
}

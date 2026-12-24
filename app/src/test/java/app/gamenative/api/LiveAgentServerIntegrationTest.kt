package app.gamenative.api

import android.app.Application
import app.gamenative.ui.screen.support.LocalSupportRepository
import app.gamenative.ui.screen.support.LocalSupportStore
import app.gamenative.utils.DebugReportUtils
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LiveAgentServerIntegrationTest {

    private lateinit var tempDir: File
    private lateinit var store: LocalSupportStore
    private lateinit var serverUrl: String
    private var apiKey: String? = null
    private var serverDataDir: File? = null
    private var serverKnowledgeDir: File? = null

    @Before
    fun setUp() {
        val url = System.getProperty("gamenative.liveServerUrl")
            ?: System.getenv("GAMENATIVE_LIVE_SERVER_URL")
        assumeTrue("Set GAMENATIVE_LIVE_SERVER_URL to run live server integration tests", !url.isNullOrBlank())
        serverUrl = url!!.trimEnd('/')
        apiKey = (System.getProperty("gamenative.liveServerApiKey") ?: System.getenv("GAMENATIVE_LIVE_SERVER_API_KEY"))
            ?.takeIf { it.isNotBlank() }
        serverDataDir = (System.getProperty("gamenative.liveServerDataDir") ?: System.getenv("GAMENATIVE_LIVE_SERVER_DATA_DIR"))
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        serverKnowledgeDir = (System.getProperty("gamenative.liveServerKnowledgeDir") ?: System.getenv("GAMENATIVE_LIVE_SERVER_KNOWLEDGE_DIR"))
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)

        tempDir = Files.createTempDirectory("gn-live-server-test").toFile()
        store = LocalSupportStore(tempDir)
        AiServerConfig.resetTestOverrides()
        AiServerConfig.testUseMockOverride = false
        AiServerConfig.testBaseUrlOverride = serverUrl
        AiServerConfig.testApiKeyOverride = apiKey
        LocalSupportRepository.installForTest(store, HttpAiAgentTransport())
    }

    @After
    fun tearDown() {
        LocalSupportRepository.resetForTest()
        AiServerConfig.resetTestOverrides()
        if (::tempDir.isInitialized) tempDir.deleteRecursively()
    }

    private fun gzipFile(name: String, content: String): File = File(tempDir, name).also { dest ->
        GZIPOutputStream(dest.outputStream().buffered()).use { it.write(content.toByteArray()) }
    }

    private fun perfJsonFile(name: String, fps: Double, frameP50: Double, frameP99: Double): File =
        File(tempDir, name).also { dest ->
            val perf = JSONObject()
                .put("schema", 1)
                .put("runLengthSec", 65)
                .put("refreshRateHz", 120.0)
                .put("frameTimeHistogramMs", JSONObject().put(frameP50.toInt().toString(), 900).put(frameP99.toInt().toString(), 100))
                .put("vsync", JSONObject().put("totalFrames", 1000).put("multipleFrames", 40))
                .put("thermalTransitions", JSONArray())
                .put(
                    "samples",
                    JSONArray().apply {
                        repeat(10) { idx ->
                            put(
                                JSONObject()
                                    .put("t", idx * 6)
                                    .put("fps", fps)
                                    .put("ft", JSONArray().put(frameP50).put(frameP99).put(frameP99 + 4.0))
                                    .put("th", 1)
                                    .put("hr", 0.35)
                                    .put("pc", 0),
                            )
                        }
                    },
                )
            dest.writeText(perf.toString())
        }

    private fun sampleConfigs(): JSONObject = JSONObject()
        .put("executablePath", "Bin/Game.exe")
        .put("execArgs", "-dx11")
        .put("language", "english")
        .put("wineVersion", "proton-9.0-arm64ec")
        .put("emulator", "FEXCore")
        .put("fexcoreVersion", "2412")
        .put("fexcorePreset", "performance")
        .put("graphicsDriver", "turnip")
        .put("graphicsDriverVersion", "turnip-25.0.0")
        .put("graphicsDriverConfig", "version=turnip-25.0.0,presentMode=mailbox")
        .put("dxwrapper", "dxvk")
        .put("dxwrapperConfig", "version=dxvk-2.4.1,vkd3dVersion=vkd3d-proton-2.13,async=1")
        .put("wincomponents", "direct3d=1,directsound=1,vcrun2022=0")
        .put("envVars", "WINEESYNC=1 DXVK_STATE_CACHE=1")
        .put("audioDriver", "pulseaudio")
        .put("screenSize", "1280x720")

    private suspend fun awaitCompletion(conversationId: String): SupportApi.MessagePage {
        repeat(40) {
            val activeJob = LocalSupportRepository.getActiveJobId(conversationId)
            if (activeJob == null) {
                return LocalSupportRepository.getMessages(conversationId)!!
            }
            val polled = LocalSupportRepository.pollJobOnce(conversationId)
            assertTrue("pollJobOnce failed: $polled", polled is ApiResult.Success)
            if (!(polled as ApiResult.Success).data.awaitingReply) {
                return LocalSupportRepository.getMessages(conversationId)!!
            }
            delay(150)
        }
        error("Timed out waiting for job completion on conversation $conversationId")
    }

    @Test
    fun fullFixOptimizeLogsFilesAndOutcomeWorkflowAgainstLiveGoServer() = runBlocking {
        val health = LocalSupportRepository.testConnection()
        assertTrue("health failed: $health", health is ApiResult.Success)
        val healthData = (health as ApiResult.Success).data
        assertTrue(healthData.ok)
        assertTrue("handoff" in healthData.capabilities)

        val dxvkRaw1 = File(tempDir, "game_d3d11.log").apply { writeText("info:  Game: Game.exe\ninfo:  DXVK: v2.4.1\n") }
        val dxvkRaw2 = File(tempDir, "game_dxgi.log").apply { writeText("info:  DXGI adapter: Adreno 750\n") }
        val dxvkTarGz = File(tempDir, "dxvk_log.gz")
        assertTrue(
            DebugReportUtils.packageLogsToGzipOrTarGz(
                listOf("game_d3d11.log" to dxvkRaw1, "game_dxgi.log" to dxvkRaw2),
                dxvkTarGz,
            ),
        )

        val wineLogGz = gzipFile("log.gz", "0024:err:module:import_dll Library VCRUNTIME140_1.dll not found\n")
        val containerLogGz = gzipFile("container_log.gz", "fexcore 2412 boot ok\nturnip-25.0.0 loaded\n")
        val gameLogGz = gzipFile("game_log.gz", "Unity Player.log: fatal startup exception\n")
        val perfBaseline = perfJsonFile("perf_base.json", fps = 32.0, frameP50 = 31.0, frameP99 = 58.0)

        val fixReport = JSONObject()
            .put("gameName", "Example Action RPG")
            .put("appId", "STEAM_1145350")
            .put("configs", sampleConfigs())
            .put("issueText", "Game crashes on startup with missing VCRUNTIME140_1.dll")
            .put("intent", AiAgentModels.INTENT_FIX)
            .put("goals", JSONArray().put("stability"))
            .put("symptoms", JSONArray().put("crash_on_start"))

        val fixAttachments = AiAgentModels.DiagnosticAttachments.of(
            AiAgentModels.DiagnosticAttachmentKind.LOG to wineLogGz,
            AiAgentModels.DiagnosticAttachmentKind.CONTAINER_LOG to containerLogGz,
            AiAgentModels.DiagnosticAttachmentKind.DXVK_LOG to dxvkTarGz,
            AiAgentModels.DiagnosticAttachmentKind.GAME_LOG to gameLogGz,
            AiAgentModels.DiagnosticAttachmentKind.PERF to perfBaseline,
        )

        val fixSubmit = LocalSupportRepository.submitReport(fixReport, fixAttachments)
        assertTrue("fix submit failed: $fixSubmit", fixSubmit is ApiResult.Success)
        val fixConvId = (fixSubmit as ApiResult.Success).data.conversation!!.id
        val fixJobId = LocalSupportRepository.getActiveJobId(fixConvId)
        val fixPage = awaitCompletion(fixConvId)
        val fixReply = fixPage.messages.last()
        assertEquals(SupportApi.KIND_AGENT, fixReply.kind)
        assertNotNull("Expected validated suggestion card from live Go server", fixReply.suggestion)
        assertTrue("Suggestion card must be applicable", fixReply.suggestion!!.applicable)

        if (serverDataDir != null && fixJobId != null) {
            val jobInput = File(serverDataDir, "jobs/$fixJobId/input")
            assertTrue("context.json missing", File(jobInput, "context.json").isFile)
            val ctxJson = JSONObject(File(jobInput, "context.json").readText())
            assertEquals("fix", ctxJson.getString("intent"))
            assertEquals("steam", ctxJson.getJSONObject("game").getString("store"))
            assertEquals("1145350", ctxJson.getJSONObject("game").getString("store_app_id"))
            assertEquals("proton-9.0-arm64ec", ctxJson.getJSONObject("container").getString("wine_version"))
            assertEquals("FEXCore", ctxJson.getJSONObject("container").getString("emulator"))
            assertEquals("2412", ctxJson.getJSONObject("container").getString("emulator_version"))
            assertEquals("turnip-25.0.0", ctxJson.getJSONObject("container").getString("graphics_driver_version"))
            assertEquals("dxvk-2.4.1", ctxJson.getJSONObject("container").getString("dx_wrapper_version"))
            assertEquals("vkd3d-proton-2.13", ctxJson.getJSONObject("container").getString("vkd3d_version"))
            assertTrue("wine.log not extracted", File(jobInput, "logs/wine.log").isFile)
            assertTrue("container.log not extracted", File(jobInput, "logs/container.log").isFile)
            assertTrue("perf_summary.json not computed", File(jobInput, "logs/perf_summary.json").isFile)
            assertTrue("dxvk tar entry 1 not extracted", File(jobInput, "logs/dxvk/game_d3d11.log").isFile)
            assertTrue("dxvk tar entry 2 not extracted", File(jobInput, "logs/dxvk/game_dxgi.log").isFile)
            assertTrue("game.log not extracted", File(jobInput, "logs/game/game.log").isFile)
        }

        val optReport = JSONObject()
            .put("gameName", "Example Action RPG")
            .put("appId", "STEAM_1145350")
            .put("configs", sampleConfigs())
            .put("issueText", "Low FPS and stuttering during combat")
            .put("intent", AiAgentModels.INTENT_OPTIMIZE)
            .put("goals", JSONArray().put("performance").put("frame_pacing"))
            .put("symptoms", JSONArray().put("low_fps").put("stutter"))

        val optSubmit = LocalSupportRepository.submitReport(
            optReport,
            AiAgentModels.DiagnosticAttachments.of(
                AiAgentModels.DiagnosticAttachmentKind.PERF to perfBaseline,
                AiAgentModels.DiagnosticAttachmentKind.CONTAINER_LOG to containerLogGz,
            ),
        )
        assertTrue("optimize submit failed: $optSubmit", optSubmit is ApiResult.Success)
        val optConvId = (optSubmit as ApiResult.Success).data.conversation!!.id
        val optPage = awaitCompletion(optConvId)
        assertNotNull("Expected optimize suggestion card", optPage.messages.last().suggestion)

        val perfImproved = perfJsonFile("perf_improved.json", fps = 59.0, frameP50 = 16.8, frameP99 = 21.0)
        val rerunSubmit = LocalSupportRepository.submitReport(
            optReport,
            AiAgentModels.DiagnosticAttachments.of(
                AiAgentModels.DiagnosticAttachmentKind.PERF to perfImproved,
                AiAgentModels.DiagnosticAttachmentKind.CONTAINER_LOG to containerLogGz,
            ),
            existingConversationId = optConvId,
            textOverride = "Applied suggestion and re-ran for 65 seconds.",
        )
        assertTrue("rerun logs submit failed: $rerunSubmit", rerunSubmit is ApiResult.Success)
        val rerunJobId = LocalSupportRepository.getActiveJobId(optConvId)
        awaitCompletion(optConvId)

        if (serverDataDir != null && rerunJobId != null) {
            val summaryFile = File(serverDataDir, "jobs/$rerunJobId/input/logs/perf_summary.json")
            assertTrue("rerun perf_summary.json missing", summaryFile.isFile)
            val summary = JSONObject(summaryFile.readText())
            val cmp = summary.optJSONObject("comparison")
            assertNotNull("Expected before/after perf comparison from live server", cmp)
            assertTrue("Expected positive delta_avg_fps", cmp!!.getDouble("delta_avg_fps") > 20.0)
        }

        val crashFile = File(tempDir, "crash.dmp").apply { writeText("MINIDUMP-TEST-PAYLOAD") }
        val sha = MessageDigest.getInstance("SHA-256").digest(crashFile.readBytes()).joinToString("") { "%02x".format(it) }
        val uploaded = LocalSupportRepository.uploadRequestedFile(
            conversationId = fixConvId,
            requestId = "req-live-1",
            path = "crash.dmp",
            file = crashFile,
            size = crashFile.length(),
            sha256 = sha,
        )
        assertTrue("file upload failed: $uploaded", uploaded is ApiResult.Success)
        val completeUpload = LocalSupportRepository.completeFilesUpload(
            conversationId = fixConvId,
            requestId = "req-live-1",
            uploaded = listOf((uploaded as ApiResult.Success).data),
        )
        assertTrue("files_uploaded handoff failed: $completeUpload", completeUpload is ApiResult.Success)
        val uploadJobId = LocalSupportRepository.getActiveJobId(fixConvId)
        awaitCompletion(fixConvId)
        if (serverDataDir != null && uploadJobId != null) {
            assertTrue("uploaded file not staged in workspace", File(serverDataDir, "jobs/$uploadJobId/input/files/crash.dmp").isFile)
        }

        val outcome = LocalSupportRepository.setOutcome(optConvId, solved = true, note = "Locked 59 FPS after tuning")
        assertTrue("setOutcome failed: $outcome", outcome is ApiResult.Success)
        assertEquals(SupportApi.STATE_SOLVED, (outcome as ApiResult.Success).data.state)

        if (serverKnowledgeDir != null) {
            val knownGood = File(serverKnowledgeDir, "known_good.jsonl")
            assertTrue("known_good.jsonl was not written by live server", knownGood.isFile)
            val lines = knownGood.readLines().filter { it.isNotBlank() }
            assertTrue("known_good.jsonl is empty", lines.isNotEmpty())
            val lastRecord = JSONObject(lines.last())
            assertEquals("STEAM_1145350", lastRecord.getJSONObject("game").getString("app_id"))
            assertEquals("steam", lastRecord.getJSONObject("game").getString("store"))
            assertEquals("proton-9.0-arm64ec", lastRecord.getJSONObject("container").getString("wine_version"))
        }
    }
}

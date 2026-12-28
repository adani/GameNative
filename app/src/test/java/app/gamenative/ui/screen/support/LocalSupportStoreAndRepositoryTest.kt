package app.gamenative.ui.screen.support

import android.app.Application
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiAgentTransport
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.LocalMockAiAgentTransport
import app.gamenative.api.SupportApi
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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
class LocalSupportStoreAndRepositoryTest {

    private lateinit var tempDir: File
    private lateinit var store: LocalSupportStore
    private lateinit var mockTransport: LocalMockAiAgentTransport

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("gn-local-support-test").toFile()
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
    fun persistsConversationAndParsesAllCardTypesOnReload() = runBlocking {
        val conv = store.createRecord("Test Game", "STEAM_99")
        val logFile = File(tempDir, "log.gz").apply { writeBytes(byteArrayOf(0x1f, 0x8b.toByte())) }
        val report = JSONObject()
            .put("gameName", "Test Game")
            .put("appId", "STEAM_99")
            .put("issueText", "Game crashes on startup")

        val attachments = AiAgentModels.DiagnosticAttachments.of(
            AiAgentModels.DiagnosticAttachmentKind.LOG to logFile,
        )
        val submit = LocalSupportRepository.submitReport(report, attachments)
        assertTrue(submit is ApiResult.Success)
        val createdId = (submit as ApiResult.Success).data.conversation!!.id
        LocalSupportRepository.pollJobOnce(createdId)

        var page = LocalSupportRepository.getMessages(createdId)!!
        assertEquals(2, page.messages.size)
        assertNotNull(page.messages.last().suggestion)
        assertTrue(page.messages.last().attachments.isNotEmpty())

        // Trigger files_request
        assertTrue(LocalSupportRepository.sendMessage(createdId, "please check files") is ApiResult.Success)
        LocalSupportRepository.pollJobOnce(createdId)
        page = LocalSupportRepository.getMessages(createdId)!!
        val filesReq = page.messages.last().filesRequest
        assertNotNull(filesReq)

        // Send listing reply
        val entries = JSONArray().put(JSONObject().put("name", "game.exe").put("size", 1024).put("dir", false).put("mtime", 1L))
        assertTrue(LocalSupportRepository.sendFolderListing(createdId, filesReq!!.requestId, ".", entries, false) is ApiResult.Success)
        LocalSupportRepository.pollJobOnce(createdId)
        page = LocalSupportRepository.getMessages(createdId)!!
        assertTrue(page.messages.last().text.contains("1"))

        // Trigger patch card via fix_request
        val fix = LocalSupportRepository.requestCustomFix(createdId)
        assertTrue(fix is SupportApi.FixRequestResult.Started)
        LocalSupportRepository.pollJobOnce(createdId)
        page = LocalSupportRepository.getMessages(createdId)!!
        assertNotNull(page.messages.last().patch)

        // Trigger component card and verify artifact download matches SHA-256
        assertTrue(LocalSupportRepository.sendMessage(createdId, "send component") is ApiResult.Success)
        LocalSupportRepository.pollJobOnce(createdId)
        page = LocalSupportRepository.getMessages(createdId)!!
        val component = page.messages.last().component
        assertNotNull(component)
        val dlDest = File(tempDir, "comp.zip")
        val dl = LocalSupportRepository.downloadArtifact(component!!.artifactUrl, dlDest)
        assertTrue(dl is ApiResult.Success)
        assertEquals(component.sha256, (dl as ApiResult.Success).data)

        // Reload fresh store instance from disk to verify persistence round-trip
        val reloaded = LocalSupportStore(tempDir)
        val reloadedRecord = reloaded.getRecord(createdId)
        assertNotNull(reloadedRecord)
        val reloadedMessages = reloadedRecord!!.messages.map { reloaded.toSupportMessage(it, LocalMockAiAgentTransport.MOCK_BASE_URL) }
        assertTrue(reloadedMessages.any { it.suggestion != null })
        assertTrue(reloadedMessages.any { it.filesRequest != null })
        assertTrue(reloadedMessages.any { it.patch != null })
        assertTrue(reloadedMessages.any { it.component != null })

        // Mark outcome solved and delete
        val outcome = LocalSupportRepository.setOutcome(createdId, true, "Fixed!")
        assertTrue(outcome is ApiResult.Success)
        assertEquals(SupportApi.STATE_SOLVED, (outcome as ApiResult.Success).data.state)

        LocalSupportRepository.deleteConversation(createdId)
        assertNull(reloaded.getRecord(createdId))
        // Clean up unused initial empty conversation created directly in store
        LocalSupportRepository.deleteConversation(conv.id)
        assertTrue(LocalSupportRepository.listConversations().isEmpty())
    }

    @Test
    fun submitReportAttachesContainerAndReportAttachedAndOutcomeIncludesContext() = runBlocking {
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

        val logFile = File(tempDir, "log.gz").apply { writeBytes(byteArrayOf(0x1f, 0x8b.toByte())) }
        val containerLog = File(tempDir, "container_log.gz").apply { writeBytes(byteArrayOf(0x1f, 0x8b.toByte())) }
        val configs = JSONObject()
            .put("wineVersion", "proton-9.0-arm64ec")
            .put("emulator", "FEXCore")
            .put("fexcoreVersion", "2412")
            .put("graphicsDriver", "turnip")
            .put("graphicsDriverConfig", "version=turnip-25.0.0")
            .put("dxwrapper", "dxvk")
            .put("dxwrapperConfig", "version=dxvk-2.4.1,vkd3dVersion=vkd3d-proton-2.13")
            .put("screenSize", "1280x720")
            .put("executablePath", "Bin/Game.exe")
            .put("execArgs", "-dx11")
        val report = JSONObject()
            .put("gameName", "RPG")
            .put("appId", "STEAM_42")
            .put("issueText", "Low FPS in town")
            .put("intent", AiAgentModels.INTENT_OPTIMIZE)
            .put("configs", configs)
        val attachments = AiAgentModels.DiagnosticAttachments.of(
            AiAgentModels.DiagnosticAttachmentKind.LOG to logFile,
            AiAgentModels.DiagnosticAttachmentKind.CONTAINER_LOG to containerLog,
        )

        val res = LocalSupportRepository.submitReport(report, attachments)
        assertTrue(res is ApiResult.Success)
        val convId = (res as ApiResult.Success).data.conversation!!.id
        val reportReq = captured.single()
        assertEquals("steam", reportReq.game.store)
        assertEquals("42", reportReq.game.storeAppId)
        assertEquals("Bin/Game.exe", reportReq.game.executable)
        assertEquals("-dx11", reportReq.game.launchArgs)
        assertEquals("2412", reportReq.container?.emulatorVersion)
        assertEquals("dxvk-2.4.1", reportReq.container?.dxWrapperVersion)
        assertEquals("vkd3d-proton-2.13", reportReq.container?.vkd3dVersion)
        assertEquals(listOf("log", "container_log"), reportReq.report!!.getJSONArray("attached").let { arr ->
            List(arr.length()) { arr.getString(it) }
        })
        assertEquals(false, report.has("attached"))

        // Verify mock reply reflects optimize intent and container
        LocalSupportRepository.pollJobOnce(convId)
        val replyMsg = LocalSupportRepository.getMessages(convId)!!.messages.last()
        assertTrue(replyMsg.text.contains("optimize"))
        assertTrue(replyMsg.text.contains("proton-9.0-arm64ec"))
        assertTrue(replyMsg.text.contains("container_log"))
        assertEquals(60, replyMsg.suggestion?.run?.minSeconds)

        // Outcome turn must carry game and device context
        LocalSupportRepository.setOutcome(convId, true, "Smooth now")
        val outcomeReq = captured.last()
        assertEquals(AiAgentModels.TURN_OUTCOME, outcomeReq.turnType)
        assertEquals("STEAM_42", outcomeReq.game.appId)
        assertEquals("steam", outcomeReq.game.store)
        assertNotNull(outcomeReq.device)
    }

    @Test
    fun persistsLocalAttachmentMetadataSupportsNoLogSubmitAndBindsAppId() = runBlocking {
        val capturedTurnTypes = mutableListOf<String>()
        val recordingTransport = object : AiAgentTransport by mockTransport {
            override suspend fun handoff(
                payload: AiAgentModels.HandoffRequest,
                attachments: AiAgentModels.DiagnosticAttachments,
                onProgress: ((Float) -> Unit)?,
            ): ApiResult<AiAgentModels.HandoffResponse> {
                capturedTurnTypes += payload.turnType
                return mockTransport.handoff(payload, attachments, onProgress)
            }
        }
        LocalSupportRepository.installForTest(store, recordingTransport)

        val localFile = File(tempDir, "wine_debug.log").apply { writeText("sample wine log") }
        val attachment = SupportApi.Attachment(
            filename = "wine_debug.log",
            size = localFile.length(),
            url = null,
            localPath = localFile.absolutePath,
            timestampMs = 1_700_000_000_000L,
        )
        val created = LocalSupportRepository.createConversation("AI Help", null)
        assertNull(created.appId)

        val bound = LocalSupportRepository.bindConversationAppId(created.id, "STEAM_77", "Half-Life 2")
        assertNotNull(bound)
        assertEquals("STEAM_77", bound!!.appId)
        assertEquals("Half-Life 2", bound.game)

        val report = JSONObject()
            .put("gameName", "Half-Life 2")
            .put("appId", "STEAM_77")
            .put("issueText", "Low framerate")

        val submit = LocalSupportRepository.submitReport(
            report = report,
            attachments = AiAgentModels.DiagnosticAttachments.EMPTY,
            existingConversationId = created.id,
            textOverride = "Low framerate",
            userAttachments = listOf(attachment),
        )
        assertTrue(submit is ApiResult.Success)
        assertEquals(listOf(AiAgentModels.TURN_REPORT), capturedTurnTypes)

        val followUp = LocalSupportRepository.submitReport(
            report = report,
            attachments = AiAgentModels.DiagnosticAttachments.of(
                AiAgentModels.DiagnosticAttachmentKind.LOG to localFile,
            ),
            existingConversationId = created.id,
            textOverride = "Follow-up logs",
            userAttachments = listOf(attachment),
        )
        assertTrue(followUp is ApiResult.Success)
        assertEquals(listOf(AiAgentModels.TURN_REPORT, AiAgentModels.TURN_LOGS), capturedTurnTypes)

        val reloaded = LocalSupportStore(tempDir)
        val reloadedMsg = reloaded.getRecord(created.id)!!.messages.first()
        assertEquals(1, reloadedMsg.attachments.size)
        val persisted = reloadedMsg.attachments.single()
        assertEquals("wine_debug.log", persisted.filename)
        assertEquals(localFile.length(), persisted.size)
        assertNull(persisted.url)
        assertEquals(localFile.absolutePath, persisted.localPath)
        assertEquals(1_700_000_000_000L, persisted.timestampMs)
    }
}

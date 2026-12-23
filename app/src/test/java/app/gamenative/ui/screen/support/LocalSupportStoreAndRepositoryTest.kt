package app.gamenative.ui.screen.support

import android.app.Application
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

        val submit = LocalSupportRepository.submitReport(report, logFile, null, null)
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
}

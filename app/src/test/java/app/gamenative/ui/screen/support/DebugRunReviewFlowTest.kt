package app.gamenative.ui.screen.support

import android.app.Application
import androidx.compose.runtime.saveable.SaverScope
import androidx.test.core.app.ApplicationProvider
import app.gamenative.R
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiAgentTransport
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.LocalMockAiAgentTransport
import app.gamenative.api.SupportApi
import app.gamenative.ui.component.dialog.state.DebugReportDialogState
import app.gamenative.ui.component.dialog.state.DebugReportOutcome
import app.gamenative.utils.DebugReportUtils
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class DebugRunReviewFlowTest {

    private lateinit var tempDir: File
    private lateinit var store: LocalSupportStore
    private lateinit var mockTransport: LocalMockAiAgentTransport
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("gn-debug-review-test").toFile()
        store = LocalSupportStore(tempDir)
        mockTransport = LocalMockAiAgentTransport(stageDelayMs = 0L)
        AiServerConfig.resetTestOverrides()
        AiServerConfig.testUseMockOverride = true
        LocalSupportRepository.installForTest(store, mockTransport)
        SupportRunFollowUp.resetForTest()
        SupportSession.clearRun("STEAM_42")
    }

    @After
    fun tearDown() {
        SupportRunFollowUp.resetForTest()
        SupportSession.clearRun("STEAM_42")
        LocalSupportRepository.resetForTest()
        AiServerConfig.resetTestOverrides()
        tempDir.deleteRecursively()
    }

    private fun createReportDir(appId: String, timestampMs: Long): File {
        val dir = File(tempDir, "${appId}_$timestampMs").apply { mkdirs() }
        val header = JSONObject()
            .put("appId", appId)
            .put("gameName", "Portal 2")
            .put("intent", AiAgentModels.INTENT_FIX)
            .put("goals", JSONArray().put("stability"))
            .put("symptoms", JSONArray().put("crash_on_start"))
        DebugReportUtils.headerFile(dir).writeText(header.toString())
        DebugReportUtils.logFile(dir).writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00))
        return dir
    }

    @Test
    fun buildSubmissionTextHandlesOutcomeWhitespaceAndLengthCap() {
        assertEquals(
            "",
            SupportReportSubmitter.buildSubmissionText("", DebugReportOutcome.NONE, "It worked", "Still broken"),
        )
        assertEquals(
            "Audio crackles",
            SupportReportSubmitter.buildSubmissionText("  Audio crackles  ", DebugReportOutcome.NONE, "It worked", "Still broken"),
        )
        assertEquals(
            "It worked",
            SupportReportSubmitter.buildSubmissionText("   ", DebugReportOutcome.WORKED, "It worked", "Still broken"),
        )
        assertEquals(
            "Still broken\nCrashes after intro",
            SupportReportSubmitter.buildSubmissionText("  Crashes after intro \n", DebugReportOutcome.BROKEN, "It worked", "Still broken"),
        )

        val oversized = "x".repeat(SupportApi.TEXT_MAX + 50)
        val cappedNone = SupportReportSubmitter.buildSubmissionText(oversized, DebugReportOutcome.NONE, "It worked", "Still broken")
        assertEquals(SupportApi.TEXT_MAX, cappedNone.length)

        val cappedWorked = SupportReportSubmitter.buildSubmissionText(oversized, DebugReportOutcome.WORKED, "It worked", "Still broken")
        assertEquals(SupportApi.TEXT_MAX, cappedWorked.length)
        assertTrue(cappedWorked.startsWith("It worked\n"))
    }

    @Test
    fun submitFollowUpWritesMetadataSendsTurnLogsAttachesFileAndClearsSessionOnlyOnSuccess() = runBlocking {
        val existing = LocalSupportRepository.createConversation("Portal 2", "STEAM_42")
        val initialReport = JSONObject().put("appId", "STEAM_42").put("gameName", "Portal 2").put("issueText", "Crash on boot")
        val initialLog = File(tempDir, "initial.gz").apply { writeBytes(byteArrayOf(0x1f, 0x8b.toByte())) }
        assertTrue(
            LocalSupportRepository.submitReport(
                report = initialReport,
                attachments = AiAgentModels.DiagnosticAttachments.of(AiAgentModels.DiagnosticAttachmentKind.LOG to initialLog),
                existingConversationId = existing.id,
            ) is ApiResult.Success,
        )

        var failNext = true
        val captured = mutableListOf<AiAgentModels.HandoffRequest>()
        val flakyTransport = object : AiAgentTransport by mockTransport {
            override suspend fun handoff(
                payload: AiAgentModels.HandoffRequest,
                attachments: AiAgentModels.DiagnosticAttachments,
                onProgress: ((Float) -> Unit)?,
            ): ApiResult<AiAgentModels.HandoffResponse> {
                captured += payload
                if (failNext) {
                    failNext = false
                    return ApiResult.NetworkError(RuntimeException("offline"))
                }
                return mockTransport.handoff(payload, attachments, onProgress)
            }
        }
        LocalSupportRepository.installForTest(store, flakyTransport)

        val timestampMs = 1_700_000_000_123L
        val reportDir = createReportDir("STEAM_42", timestampMs)
        val expectedLog = DebugReportUtils.logFile(reportDir)
        SupportSession.startedRunFrom("STEAM_42", existing.id)

        val state = DebugReportDialogState(
            visible = true,
            appId = "STEAM_42",
            reportDir = reportDir.absolutePath,
            gameName = "Portal 2",
            issueText = "  Runs smoothly now  ",
            conversationId = existing.id,
            outcome = DebugReportOutcome.WORKED,
        )

        val firstOutcome = SupportReportSubmitter.submit(app, state.copy(conversationId = ""))
        assertEquals(SupportReportSubmitter.Outcome.Failed("network"), firstOutcome)
        assertEquals(existing.id, captured.single().conversationId)
        assertEquals(existing.id, SupportSession.conversationForRun("STEAM_42"))

        val retryOutcome = SupportReportSubmitter.submit(app, state)
        assertEquals(SupportReportSubmitter.Outcome.Sent(existing.id), retryOutcome)
        assertNull(SupportSession.conversationForRun("STEAM_42"))

        assertEquals(listOf(existing.id), LocalSupportRepository.listConversations().map { it.id })
        val lastRequest = captured.last()
        assertEquals(AiAgentModels.TURN_LOGS, lastRequest.turnType)
        assertEquals(existing.id, lastRequest.conversationId)
        val expectedText = "${app.getString(R.string.support_outcome_worked)}\nRuns smoothly now"
        assertEquals(expectedText, lastRequest.messageText)

        val savedHeader = DebugReportUtils.readHeader(reportDir)!!
        assertEquals(expectedText, savedHeader.getString("issueText"))
        assertFalse(savedHeader.has("intent"))
        assertFalse(savedHeader.has("goals"))
        assertFalse(savedHeader.has("symptoms"))

        val messages = LocalSupportRepository.getMessages(existing.id)!!.messages
        val latestUserReport = messages.last { it.kind == SupportApi.KIND_USER && it.isReport }
        assertEquals(1, latestUserReport.attachments.size)
        val attached = latestUserReport.attachments.single()
        assertEquals(expectedLog.name, attached.filename)
        assertEquals(expectedLog.length(), attached.size)
        assertEquals(expectedLog.absolutePath, attached.localPath)
        assertNull(attached.url)
        assertEquals(timestampMs, attached.timestampMs)
    }

    @Test
    fun submitWhenNotConfiguredReturnsNotConfiguredWithoutTransportCalls() = runBlocking {
        AiServerConfig.testUseMockOverride = false
        AiServerConfig.testBaseUrlOverride = ""
        var transportCalls = 0
        val countingTransport = object : AiAgentTransport by mockTransport {
            override suspend fun handoff(
                payload: AiAgentModels.HandoffRequest,
                attachments: AiAgentModels.DiagnosticAttachments,
                onProgress: ((Float) -> Unit)?,
            ): ApiResult<AiAgentModels.HandoffResponse> {
                transportCalls++
                return mockTransport.handoff(payload, attachments, onProgress)
            }
        }
        LocalSupportRepository.installForTest(store, countingTransport)

        val reportDir = createReportDir("STEAM_42", 1_700_000_000_200L)
        val state = DebugReportDialogState(
            visible = true,
            appId = "STEAM_42",
            reportDir = reportDir.absolutePath,
            gameName = "Portal 2",
            issueText = "Stutters",
        )

        val outcome = SupportReportSubmitter.submit(app, state)
        assertEquals(SupportReportSubmitter.Outcome.NotConfigured, outcome)
        assertEquals(0, transportCalls)
    }

    @Test
    fun followUpTrackerSuppressesOffersDuringReviewAndSkipsDismissedReports() {
        val appId = "STEAM_42"
        val olderDirName = "${appId}_1000"
        val newerDirName = "${appId}_2000"

        assertTrue(SupportRunFollowUp.isOfferEligible(appId, olderDirName, lastUploadAt = 500L))
        assertFalse(SupportRunFollowUp.isOfferEligible(appId, olderDirName, lastUploadAt = 1000L))
        assertFalse(SupportRunFollowUp.isOfferEligible(appId, "invalid_dir", lastUploadAt = 0L))

        SupportRunFollowUp.offer.value = SupportRunFollowUp.Offer(appId, "conv-1", "/tmp/$olderDirName")
        SupportRunFollowUp.beginReview(appId)
        assertNull(SupportRunFollowUp.offer.value)
        assertFalse(SupportRunFollowUp.isOfferEligible(appId, olderDirName, lastUploadAt = 500L))
        assertFalse(SupportRunFollowUp.isOfferEligible(appId, newerDirName, lastUploadAt = 500L))

        SupportRunFollowUp.endReview(appId, skipReportDir = "/tmp/$olderDirName")
        assertFalse(SupportRunFollowUp.isOfferEligible(appId, olderDirName, lastUploadAt = 500L))
        assertTrue(SupportRunFollowUp.isOfferEligible(appId, newerDirName, lastUploadAt = 500L))

        SupportRunFollowUp.offer.value = SupportRunFollowUp.Offer(appId, "conv-1", "/tmp/$newerDirName")
        SupportRunFollowUp.dismiss("conv-other")
        assertNotNull(SupportRunFollowUp.offer.value)

        SupportRunFollowUp.dismiss("conv-1")
        assertNull(SupportRunFollowUp.offer.value)
        assertFalse(SupportRunFollowUp.isOfferEligible(appId, newerDirName, lastUploadAt = 500L))
    }

    @Test
    fun dialogStateSaverPreservesFollowUpFieldsAndFallsBackSafely() {
        val original = DebugReportDialogState(
            visible = true,
            appId = "STEAM_42",
            reportDir = "/tmp/STEAM_42_1000",
            gameName = "Portal 2",
            deviceName = "Pixel",
            issueText = "Works great",
            phase = DebugReportDialogState.PHASE_COMPOSE,
            conversationId = "conv-42",
            outcome = DebugReportOutcome.BROKEN,
        )
        val saver = DebugReportDialogState.Saver
        val saved = with(saver) { SaverScope { true }.save(original) }
        assertNotNull(saved)
        val restored = saver.restore(saved!!)
        assertNotNull(restored)
        assertEquals("conv-42", restored!!.conversationId)
        assertEquals(DebugReportOutcome.BROKEN, restored.outcome)
        assertTrue(restored.isFollowUp)

        val savedList = saved as List<*>
        val mutated = buildList<Any?> {
            var i = 0
            while (i + 1 < savedList.size) {
                val key = savedList[i]
                val value = savedList[i + 1]
                when (key) {
                    "conversationId" -> Unit
                    "outcome" -> {
                        add(key)
                        add("UNKNOWN_VALUE")
                    }
                    else -> {
                        add(key)
                        add(value)
                    }
                }
                i += 2
            }
        }
        val fallback = saver.restore(mutated)
        assertNotNull(fallback)
        assertEquals("", fallback!!.conversationId)
        assertEquals(DebugReportOutcome.NONE, fallback.outcome)
        assertFalse(fallback.isFollowUp)
    }
}

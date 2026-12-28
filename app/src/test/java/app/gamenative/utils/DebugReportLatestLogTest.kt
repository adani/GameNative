package app.gamenative.utils

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DebugReportLatestLogTest {

    private lateinit var tempDir: File
    private lateinit var context: Context

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("gn-latest-log-test").toFile()
        val base = RuntimeEnvironment.getApplication()
        context = object : ContextWrapper(base) {
            override fun getExternalFilesDir(type: String?): File =
                if (type == null) tempDir else File(tempDir, type).apply { mkdirs() }
        }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun findLatestRunLogResolvesSourcesAndRespectsTimestampAndOwnership() = runBlocking {
        val appId = "STEAM_101"
        val otherAppId = "STEAM_202"

        // Unattributed wine_debug.log acts as fallback when no DEBUG_SESSION exists.
        val wineDebug = DebugReportUtils.wineDebugLogFile(context).apply {
            parentFile?.mkdirs()
            writeText("wine debug fallback line\n")
            setLastModified(1_000L)
        }
        val fallback = DebugReportUtils.findLatestRunLog(context, appId)
        assertNotNull(fallback)
        assertEquals(DebugReportUtils.RunLogSource.WINE_DEBUG_LOG, fallback!!.source)
        assertEquals("wine_debug.log", fallback.displayName)
        assertNull(fallback.reportDir)

        // Attributing wine_debug.log to another app excludes it for appId.
        DebugReportUtils.recordWineDebugLogOwner(context, otherAppId)
        assertEquals(otherAppId, DebugReportUtils.readWineDebugLogOwner(context))
        assertNull(DebugReportUtils.findLatestRunLog(context, appId))
        assertEquals(
            DebugReportUtils.RunLogSource.WINE_DEBUG_LOG,
            DebugReportUtils.findLatestRunLog(context, otherAppId)!!.source,
        )

        // Older DEBUG_SESSION loses to newer attributed wine_debug.log.
        val debugDir = createDebugSessionReport(appId, timestampMs = 2_000L, content = "debug session log\n")
        DebugReportUtils.recordWineDebugLogOwner(context, appId)
        wineDebug.setLastModified(5_000L)
        val wineNewer = DebugReportUtils.findLatestRunLog(context, appId)
        assertEquals(DebugReportUtils.RunLogSource.WINE_DEBUG_LOG, wineNewer!!.source)
        assertEquals(5_000L, wineNewer.timestampMs)

        // Newer DEBUG_SESSION wins over older attributed wine_debug.log.
        val newerDebugDir = createDebugSessionReport(appId, timestampMs = 8_000L, content = "newer debug log\n")
        val debugNewer = DebugReportUtils.findLatestRunLog(context, appId)
        assertEquals(DebugReportUtils.RunLogSource.DEBUG_SESSION, debugNewer!!.source)
        assertEquals(newerDebugDir.absolutePath, debugNewer.reportDir!!.absolutePath)
        assertEquals(8_000L, debugNewer.timestampMs)

        // Newer DIAGNOSTICS_LOG wins over older DEBUG_SESSION.
        val diagFile = DiagnosticsLog.file(context, appId).apply {
            parentFile?.mkdirs()
            writeText("wrapper diag line\n")
            setLastModified(12_000L)
        }
        val diagNewer = DebugReportUtils.findLatestRunLog(context, appId)
        assertEquals(DebugReportUtils.RunLogSource.DIAGNOSTICS_LOG, diagNewer!!.source)
        assertEquals(diagFile.name, diagNewer.displayName)
        assertEquals(12_000L, diagNewer.timestampMs)
        assertTrue(debugDir.isDirectory)
    }

    @Test
    fun findLatestRunLogAwaitsRegisteredPendingReport() = runBlocking {
        val appId = "STEAM_303"
        val pending = CompletableDeferred<File?>()
        DebugReportUtils.registerPendingReport(appId, pending)
        val created = createDebugSessionReport(appId, timestampMs = 9_000L, content = "pending finished\n")
        pending.complete(created)

        val resolved = DebugReportUtils.findLatestRunLog(context, appId)
        assertNotNull(resolved)
        assertEquals(DebugReportUtils.RunLogSource.DEBUG_SESSION, resolved!!.source)
        assertEquals(9_000L, resolved.timestampMs)
    }

    @Test
    fun readLogTextForViewerAndCopyLogTextToStreamSupportPlainAndGzipWithTruncation() {
        val missing = File(tempDir, "does_not_exist.log")
        assertEquals("File not found: does_not_exist.log", DebugReportUtils.readLogTextForViewer(missing))

        val lines = (1..20).joinToString("\n") { "line-$it-${"x".repeat(20)}" } + "\nEND_MARKER"
        val plain = File(tempDir, "plain.log").apply { writeText(lines) }
        val plainText = DebugReportUtils.readLogTextForViewer(plain, maxBytes = 128L)
        assertTrue("expected truncation notice in: $plainText", plainText.startsWith("[... "))
        assertTrue("expected END_MARKER in: $plainText", plainText.endsWith("END_MARKER"))
        assertFalse("expected partial first line dropped", plainText.contains("line-1-"))

        val gz = File(tempDir, "sample.log.gz")
        GZIPOutputStream(gz.outputStream()).use { it.write(lines.toByteArray(StandardCharsets.UTF_8)) }
        val gzText = DebugReportUtils.readLogTextForViewer(gz, maxBytes = 128L)
        assertTrue("expected truncation notice in: $gzText", gzText.startsWith("[... "))
        assertTrue("expected END_MARKER in: $gzText", gzText.endsWith("END_MARKER"))

        val fullGzText = DebugReportUtils.readLogTextForViewer(gz, maxBytes = 64L * 1024L)
        assertEquals(lines, fullGzText)

        val copiedGz = ByteArrayOutputStream()
        DebugReportUtils.copyLogTextToStream(gz, copiedGz)
        assertEquals(lines, copiedGz.toString(StandardCharsets.UTF_8.name()))

        val copiedPlain = ByteArrayOutputStream()
        DebugReportUtils.copyLogTextToStream(plain, copiedPlain)
        assertEquals(lines, copiedPlain.toString(StandardCharsets.UTF_8.name()))
    }

    @Test
    fun prepareReportForSubmissionHandlesExistingFallbackAndNoLogCases() = runBlocking {
        val appId = "STEAM_404"

        // Case 3: no log still builds context header with empty attachments.
        val noLogPrepared = DebugReportUtils.prepareReportForSubmission(
            context = context,
            appId = appId,
            latestLog = null,
            issueText = "Stutters in menu",
        )
        assertEquals(appId, noLogPrepared.header.getString("appId"))
        assertEquals("Stutters in menu", noLogPrepared.header.getString("issueText"))
        assertFalse(noLogPrepared.attachments.hasAny())
        assertNull(noLogPrepared.latestLog)

        // Case 2: wine_debug.log gets packaged without deleting original source file.
        val wineDebug = DebugReportUtils.wineDebugLogFile(context).apply {
            parentFile?.mkdirs()
            writeText("err:module:import_dll missing foo.dll\n")
            setLastModified(4_000L)
        }
        DebugReportUtils.recordWineDebugLogOwner(context, appId)
        val wineLatest = DebugReportUtils.findLatestRunLog(context, appId)!!
        val winePrepared = DebugReportUtils.prepareReportForSubmission(
            context = context,
            appId = appId,
            latestLog = wineLatest,
            issueText = "Crash on launch",
        )
        assertTrue(wineDebug.isFile)
        assertTrue(winePrepared.attachments.hasAny())
        assertEquals("Crash on launch", winePrepared.header.getString("issueText"))
        assertNotNull(winePrepared.latestLog?.reportDir)
        assertTrue(winePrepared.latestLog!!.reportDir!!.name == "${appId}_4000")
        assertTrue(DebugReportUtils.logFile(winePrepared.latestLog!!.reportDir!!).isFile)
        assertTrue(DebugReportUtils.containerLogFile(winePrepared.latestLog!!.reportDir!!).isFile)

        // Case 1: existing DEBUG_SESSION updates header metadata and returns report attachments.
        val sessionDir = createDebugSessionReport(appId, timestampMs = 9_000L, content = "session output\n")
        val sessionLatest = DebugReportUtils.findLatestRunLog(context, appId)!!
        val sessionPrepared = DebugReportUtils.prepareReportForSubmission(
            context = context,
            appId = appId,
            latestLog = sessionLatest,
            issueText = "Black screen after intro",
        )
        assertEquals(sessionDir.absolutePath, sessionPrepared.latestLog!!.reportDir!!.absolutePath)
        assertEquals("Black screen after intro", DebugReportUtils.readHeader(sessionDir)!!.getString("issueText"))
        assertTrue(sessionPrepared.attachments.hasAny())
    }

    @Test
    fun pruneOldReportsKeepsOnlyNewestDirsForApp() {
        val appId = "STEAM_505"
        val otherAppId = "STEAM_606"
        val d1 = createDebugSessionReport(appId, timestampMs = 1_000L, content = "1")
        val d2 = createDebugSessionReport(appId, timestampMs = 2_000L, content = "2")
        val d3 = createDebugSessionReport(appId, timestampMs = 3_000L, content = "3")
        val other = createDebugSessionReport(otherAppId, timestampMs = 1_000L, content = "other")

        DebugReportUtils.pruneOldReports(context, appId, keep = 2)

        assertFalse(d1.exists())
        assertTrue(d2.exists())
        assertTrue(d3.exists())
        assertTrue(other.exists())
    }

    private fun createDebugSessionReport(appId: String, timestampMs: Long, content: String): File {
        val dir = File(DebugReportUtils.reportsDir(context), "${appId}_$timestampMs").apply { mkdirs() }
        val logGz = DebugReportUtils.logFile(dir)
        GZIPOutputStream(logGz.outputStream()).use { it.write(content.toByteArray(StandardCharsets.UTF_8)) }
        DebugReportUtils.headerFile(dir).writeText(
            JSONObject()
                .put("appId", appId)
                .put("gameName", "Game $appId")
                .toString(),
        )
        return dir
    }
}

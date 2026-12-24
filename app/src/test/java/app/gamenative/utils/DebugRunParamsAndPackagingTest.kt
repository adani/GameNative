package app.gamenative.utils

import android.app.Application
import app.gamenative.ui.screen.support.AiContextCollector
import com.winlator.core.envvars.EnvVars
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.GZIPInputStream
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
class DebugRunParamsAndPackagingTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("gn-debug-packaging-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun fromJsonAcceptsAllServerAttachValuesAndIgnoresUnknownOnes() {
        val allNine = listOf(
            "log",
            "container_log",
            "game_log",
            "dxvk_log",
            "cpu_profile",
            "cpu",
            "perf",
            "logcat",
            "wrapper_diag",
        )
        val parsed = DebugRunParams.fromJson(
            JSONObject().put("attach", JSONArray(allNine + "future_unknown_part")),
        )
        assertNotNull(parsed)
        assertEquals(allNine.toSet(), parsed!!.attach)
        assertTrue(parsed.requestsCpuProfile)
        assertTrue(parsed.requestsDxvkLog)

        val perfOnly = DebugRunParams.fromJson(JSONObject().put("attach", JSONArray(listOf("perf"))))
        assertNotNull(perfOnly)
        assertEquals(setOf("perf"), perfOnly!!.attach)
        assertFalse(perfOnly.requestsCpuProfile)
        assertFalse(perfOnly.requestsDxvkLog)

        val dxvkOnly = DebugRunParams.fromJson(JSONObject().put("attach", JSONArray(listOf("dxvk_log"))))
        assertNotNull(dxvkOnly)
        assertTrue(dxvkOnly!!.requestsDxvkLog)
        val env = EnvVars()
        DebugRunParams.applyToDebugEnv(env, "STEAM_1", dxvkOnly)
        assertEquals("info", env.get("DXVK_LOG_LEVEL"))
        assertEquals("warn", env.get("VKD3D_DEBUG"))

        val cpuProfileOnly = DebugRunParams.fromJson(JSONObject().put("attach", JSONArray(listOf("cpu_profile"))))
        assertTrue(cpuProfileOnly!!.requestsCpuProfile)

        val unknownOnly = DebugRunParams.fromJson(JSONObject().put("attach", JSONArray(listOf("future_only"))))
        assertNull(unknownOnly)
    }

    @Test
    fun packageLogsProducesGzipForSingleFileAndPreservesTail() {
        val content = "HEAD-" + "a".repeat(600) + "-TAIL_MARKER"
        val src = File(tempDir, "single.log").apply { writeText(content) }
        val dst = File(tempDir, "single.log.gz")

        assertTrue(DebugReportUtils.packageLogsToGzipOrTarGz(listOf("single.log" to src), dst, maxUncompressedBytes = 256))
        val unpacked = GZIPInputStream(dst.inputStream()).use { it.readBytes().toString(StandardCharsets.UTF_8) }
        assertTrue(unpacked.length <= 256)
        assertTrue("expected tail marker in: $unpacked", unpacked.endsWith("-TAIL_MARKER"))
    }

    @Test
    fun packageLogsProducesValidUstarTarGzForMultipleFilesWithTailPreservation() {
        val small = File(tempDir, "small.log").apply { writeText("small-content") }
        val big = File(tempDir, "big.log").apply { writeText("x".repeat(400) + "BIG_TAIL") }
        val dst = File(tempDir, "multi.tar.gz")

        assertTrue(
            DebugReportUtils.packageLogsToGzipOrTarGz(
                listOf("../unsafe/dir\\small.log" to small, "logs/big.log" to big),
                dst,
                maxUncompressedBytes = 200,
            ),
        )
        val tarBytes = GZIPInputStream(dst.inputStream()).use { it.readBytes() }
        assertTrue(tarBytes.size >= 512 * 4)
        assertEquals("ustar", String(tarBytes, 257, 5, StandardCharsets.US_ASCII))
        assertEquals("00", String(tarBytes, 263, 2, StandardCharsets.US_ASCII))

        val entries = parseUstar(tarBytes)
        assertEquals(2, entries.size)
        val first = entries[0]
        val second = entries[1]
        assertEquals("unsafe/dir/small.log", first.first)
        assertEquals("small-content", first.second)
        assertEquals("logs/big.log", second.first)
        assertTrue("expected BIG_TAIL in: ${second.second}", second.second.endsWith("BIG_TAIL"))
        assertTrue(first.second.toByteArray().size + second.second.toByteArray().size <= 200)
    }

    @Test
    fun containerInfoFromConfigsExtractsActiveEmulatorAndSubKeys() {
        val fexConfigs = JSONObject()
            .put("wineVersion", "proton-9.0-arm64ec")
            .put("emulator", "FEXCore")
            .put("fexcoreVersion", "2412")
            .put("box64Version", "0.3.1")
            .put("graphicsDriver", "turnip")
            .put("graphicsDriverVersion", "fallback-driver")
            .put("graphicsDriverConfig", "version=turnip-25.0.0,presentMode=mailbox")
            .put("dxwrapper", "dxvk")
            .put("dxwrapperConfig", "version=dxvk-2.4.1,vkd3dVersion=vkd3d-proton-2.13")
            .put("screenSize", "1280x720")

        val fexInfo = AiContextCollector.containerInfoFromConfigs("STEAM_1", fexConfigs)!!
        assertEquals("2412", fexInfo.emulatorVersion)
        assertEquals("turnip-25.0.0", fexInfo.graphicsDriverVersion)
        assertEquals("dxvk-2.4.1", fexInfo.dxWrapperVersion)
        assertEquals("vkd3d-proton-2.13", fexInfo.vkd3dVersion)
        assertEquals("1280x720", fexInfo.screenSize)

        val boxConfigs = JSONObject()
            .put("emulator", "Box64")
            .put("fexcoreVersion", "2412")
            .put("box64Version", "0.3.1")
            .put("graphicsDriverVersion", "fallback-driver")
        val boxInfo = AiContextCollector.containerInfoFromConfigs("STEAM_2", boxConfigs)!!
        assertEquals("0.3.1", boxInfo.emulatorVersion)
        assertEquals("fallback-driver", boxInfo.graphicsDriverVersion)
        assertNull(boxInfo.dxWrapperVersion)
    }

    private fun parseUstar(tarBytes: ByteArray): List<Pair<String, String>> {
        val input = ByteArrayInputStream(tarBytes)
        val result = mutableListOf<Pair<String, String>>()
        val header = ByteArray(512)
        while (input.read(header) == 512) {
            if (header.all { it == 0.toByte() }) break
            assertEquals("ustar", String(header, 257, 5, StandardCharsets.US_ASCII))
            val name = String(header, 0, 100, StandardCharsets.UTF_8).substringBefore('\u0000')
            val sizeOctal = String(header, 124, 12, StandardCharsets.US_ASCII).trim('\u0000', ' ')
            val size = sizeOctal.toInt(8)
            val data = ByteArray(size)
            assertEquals(size, input.read(data))
            val pad = (512 - (size % 512)) % 512
            if (pad > 0) input.skip(pad.toLong())
            result += name to String(data, StandardCharsets.UTF_8)
        }
        return result
    }
}

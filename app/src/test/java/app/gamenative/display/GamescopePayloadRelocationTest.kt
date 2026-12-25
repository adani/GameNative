package app.gamenative.display

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import app.gamenative.utils.AssetUtils
import com.winlator.core.TarCompressorUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class GamescopePayloadRelocationTest {

    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        tempDirs.forEach { AssetUtils.deleteTree(it) }
        tempDirs.clear()
    }

    @Test
    fun installRelocatesHardcodedGamenativePathsInBinaries() {
        val baseDir = newShortTempDir()
        val filesDir = File(baseDir, "f").apply { mkdirs() }
        val expectedPrefix = GamescopePayload.directory(filesDir).absolutePath
        assertTrue(
            "test target prefix must fit inside upstream prefix slot: $expectedPrefix",
            expectedPrefix.toByteArray(Charsets.UTF_8).size <= UPSTREAM_PREFIX.length,
        )

        val xwaylandInput = buildFakeBinary(XWAYLAND_PATHS)
        val xkbcompInput = buildFakeBinary(XKBCOMP_PATHS)
        val untouchedInput = buildFakeBinary(listOf("/data/data/com.termux/files/usr/lib"))

        val archive = buildPayloadArchive(
            baseDir,
            mapOf(
                "bin/Xwayland" to xwaylandInput,
                "bin/xkbcomp" to xkbcompInput,
                "bin/gamescope" to untouchedInput,
            ),
        )

        val installed = GamescopePayload.install(archive, filesDir)

        val xwayland = File(installed, "bin/Xwayland")
        val xkbcomp = File(installed, "bin/xkbcomp")
        val gamescope = File(installed, "bin/gamescope")

        val xwaylandBytes = xwayland.readBytes()
        val xkbcompBytes = xkbcomp.readBytes()
        val gamescopeBytes = gamescope.readBytes()

        assertEquals(xwaylandInput.size, xwaylandBytes.size)
        assertEquals(xkbcompInput.size, xkbcompBytes.size)
        assertTrue(untouchedInput.contentEquals(gamescopeBytes))

        assertTrue(xwayland.canExecute())
        assertTrue(xkbcomp.canExecute())

        assertFalse(
            "Xwayland still contains hardcoded app.gamenative prefix",
            containsAscii(xwaylandBytes, "app.gamenative"),
        )
        assertFalse(
            "xkbcomp still contains hardcoded app.gamenative prefix",
            containsAscii(xkbcompBytes, "app.gamenative"),
        )

        val xwaylandStrings = extractCStringSlots(xwaylandBytes, xwaylandInput)
        assertEquals(
            XWAYLAND_PATHS.map { it.replace(UPSTREAM_PREFIX, expectedPrefix) },
            xwaylandStrings,
        )
        assertTrue(containsAscii(xwaylandBytes, SENTINEL_BEFORE))
        assertTrue(containsAscii(xwaylandBytes, SENTINEL_AFTER))

        val xkbcompStrings = extractCStringSlots(xkbcompBytes, xkbcompInput)
        assertEquals(
            XKBCOMP_PATHS.map { it.replace(UPSTREAM_PREFIX, expectedPrefix) },
            xkbcompStrings,
        )
        assertTrue(GamescopePayload.isReady(filesDir))
    }

    @Test
    fun ensureRelocatesExistingInstalledPayloadWithoutRedownloading() {
        val baseDir = newShortTempDir()
        val filesDir = File(baseDir, "f").apply { mkdirs() }
        val payloadDir = GamescopePayload.directory(filesDir)
        val binDir = File(payloadDir, "bin").apply { mkdirs() }

        val xwaylandInput = buildFakeBinary(XWAYLAND_PATHS)
        val xwayland = File(binDir, "Xwayland").apply {
            writeBytes(xwaylandInput)
            setExecutable(true, false)
        }
        val xkbcompInput = buildFakeBinary(XKBCOMP_PATHS)
        val xkbcomp = File(binDir, "xkbcomp").apply {
            writeBytes(xkbcompInput)
            setExecutable(true, false)
        }
        File(payloadDir, ".payload.version").writeText(GamescopePayload.VERSION)

        val context = contextWithFilesDir(filesDir)
        val progress = mutableListOf<Float>()
        val installed = runBlocking { GamescopePayload.ensure(context) { progress.add(it) } }

        assertEquals(payloadDir, installed)
        assertTrue("ready payload must not download again", progress.isEmpty())
        assertEquals(xwaylandInput.size, xwayland.length().toInt())
        assertEquals(xkbcompInput.size, xkbcomp.length().toInt())
        assertTrue(xwayland.canExecute())
        assertTrue(xkbcomp.canExecute())
        assertFalse(containsAscii(xwayland.readBytes(), "app.gamenative"))
        assertFalse(containsAscii(xkbcomp.readBytes(), "app.gamenative"))
        assertTrue(containsAscii(xwayland.readBytes(), "${payloadDir.absolutePath}/bin\u0000"))
        assertTrue(containsAscii(xkbcomp.readBytes(), "${payloadDir.absolutePath}/share/X11/xkb\u0000"))

        val patchedXwayland = xwayland.readBytes()
        val second = runBlocking { GamescopePayload.ensure(context) { progress.add(it) } }
        assertEquals(payloadDir, second)
        assertTrue(progress.isEmpty())
        assertTrue(patchedXwayland.contentEquals(xwayland.readBytes()))
    }

    @Test
    fun installLeavesBinariesIntactWhenTargetPathExceedsUpstreamSlot() {
        val baseDir = newShortTempDir()
        val longFilesDir = File(
            baseDir,
            "very_long_directory_name_exceeding_forty_three_bytes/files",
        ).apply { mkdirs() }
        assertTrue(
            GamescopePayload.directory(longFilesDir).absolutePath.length > UPSTREAM_PREFIX.length,
        )

        val xwaylandInput = buildFakeBinary(XWAYLAND_PATHS)
        val archive = buildPayloadArchive(baseDir, mapOf("bin/Xwayland" to xwaylandInput))

        val installed = GamescopePayload.install(archive, longFilesDir)
        assertTrue(xwaylandInput.contentEquals(File(installed, "bin/Xwayland").readBytes()))
        assertTrue(GamescopePayload.isReady(longFilesDir))
    }

    @Test
    fun replacementPrefixHandlesVibeGnGoldAliasAndUpstream() {
        assertEquals(
            "/data/user/0/app.vibegn/files/gamescope",
            GamescopePayload.replacementPrefix("/data/user/0/app.vibegn/files/gamescope"),
        )
        assertEquals(
            "/data/data/app.vibegn.gold/files/gamescope",
            GamescopePayload.replacementPrefix("/data/user/0/app.vibegn.gold/files/gamescope"),
        )
        assertEquals(
            null,
            GamescopePayload.replacementPrefix(UPSTREAM_PREFIX),
        )
        assertEquals(
            null,
            GamescopePayload.replacementPrefix("/data/user/0/com.example.extremely.long.package/files/gamescope"),
        )
    }

    private fun newShortTempDir(): File {
        val root = File("/tmp")
        val dir = if (root.isDirectory && root.canWrite()) {
            Files.createTempDirectory(root.toPath(), "vgn").toFile()
        } else {
            Files.createTempDirectory("vgn").toFile()
        }
        tempDirs.add(dir)
        return dir
    }

    private fun buildPayloadArchive(workDir: File, files: Map<String, ByteArray>): File {
        val stage = File(workDir, "stage").apply { mkdirs() }
        files.forEach { (rel, content) ->
            val out = File(stage, rel)
            out.parentFile?.mkdirs()
            out.writeBytes(content)
            if (rel.startsWith("bin/")) out.setExecutable(true, false)
        }
        val archive = File(workDir, GamescopePayload.ARCHIVE)
        TarCompressorUtils.compress(
            TarCompressorUtils.Type.ZSTD,
            stage.listFiles() ?: emptyArray(),
            archive,
            1,
        )
        AssetUtils.deleteTree(stage)
        return archive
    }

    private fun buildFakeBinary(paths: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0))
        paths.forEachIndexed { idx, path ->
            out.write("$SENTINEL_BEFORE-$idx".toByteArray(Charsets.US_ASCII))
            out.write(0)
            out.write(path.toByteArray(Charsets.US_ASCII))
            out.write(0)
            out.write("$SENTINEL_AFTER-$idx".toByteArray(Charsets.US_ASCII))
            out.write(0)
        }
        return out.toByteArray()
    }

    private fun extractCStringSlots(patched: ByteArray, original: ByteArray): List<String> {
        val prefix = UPSTREAM_PREFIX.toByteArray(Charsets.US_ASCII)
        val result = mutableListOf<String>()
        var idx = 0
        while (idx <= original.size - prefix.size) {
            val pos = indexOf(original, prefix, idx)
            if (pos < 0) break
            var end = pos
            while (end < patched.size && patched[end] != 0.toByte()) end++
            result.add(String(patched, pos, end - pos, Charsets.UTF_8))
            var origEnd = pos + prefix.size
            while (origEnd < original.size && original[origEnd] != 0.toByte()) origEnd++
            // Every trailing byte up to origEnd must be NUL-padded.
            for (pad in end until origEnd) {
                assertEquals("non-NUL padding byte at $pad", 0.toByte(), patched[pad])
            }
            idx = origEnd + 1
        }
        return result
    }

    private fun containsAscii(haystack: ByteArray, needle: String): Boolean =
        indexOf(haystack, needle.toByteArray(Charsets.US_ASCII), 0) >= 0

    private fun indexOf(haystack: ByteArray, needle: ByteArray, fromIndex: Int): Int {
        outer@ for (i in fromIndex..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun contextWithFilesDir(filesDir: File): Context =
        object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getFilesDir(): File = filesDir
        }

    private companion object {
        const val UPSTREAM_PREFIX = "/data/user/0/app.gamenative/files/gamescope"
        const val SENTINEL_BEFORE = "SENTINEL_BEFORE"
        const val SENTINEL_AFTER = "SENTINEL_AFTER"
        val XWAYLAND_PATHS = listOf(
            "$UPSTREAM_PREFIX/share/X11/xkb",
            "$UPSTREAM_PREFIX/adm/X%smsgs",
            "$UPSTREAM_PREFIX/etc/X%s.hosts",
            "$UPSTREAM_PREFIX/tmp/xkb/",
            "$UPSTREAM_PREFIX/bin",
            "$UPSTREAM_PREFIX/tmp/",
            "$UPSTREAM_PREFIX/tmp",
            "$UPSTREAM_PREFIX/share/fonts",
        )
        val XKBCOMP_PATHS = listOf(
            "$UPSTREAM_PREFIX/share/X11/xkb",
        )
    }
}

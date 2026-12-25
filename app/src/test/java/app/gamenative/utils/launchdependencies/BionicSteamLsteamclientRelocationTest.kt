package app.gamenative.utils.launchdependencies

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import app.gamenative.utils.AssetUtils
import com.winlator.container.Container
import com.winlator.core.TarCompressorUtils
import com.winlator.xenvironment.ImageFs
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
class BionicSteamLsteamclientRelocationTest {

    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        unmockkStatic(ImageFs::class)
        tempDirs.forEach { AssetUtils.deleteTree(it) }
        tempDirs.clear()
    }

    @Test
    fun extractLsteamclientIntoPrefixRelocatesBundledProtonUnixLib() {
        val baseDir = newShortTempDir()
        val filesDir = File(baseDir, "f").apply { mkdirs() }
        val imageFsRoot = File(filesDir, "imagefs").apply { mkdirs() }
        val expectedLibPath = File(imageFsRoot, "usr/lib/libsteamclient.so").absolutePath
        assertTrue(
            "test target path must fit inside upstream slot: $expectedLibPath",
            expectedLibPath.toByteArray(Charsets.UTF_8).size < AARCH64_SIMD_COPY_BYTES,
        )

        val wineLibDir = File(imageFsRoot, "opt/wine/lib/wine")
        val unixSo = File(wineLibDir, "aarch64-unix/lsteamclient.so")
        val inputBytes = buildFakeBinary(listOf(UPSTREAM_LIBSTEAMCLIENT_PATH))
        unixSo.parentFile?.mkdirs()
        unixSo.writeBytes(inputBytes)
        unixSo.setExecutable(true, false)

        writeBytes(File(wineLibDir, "aarch64-windows/lsteamclient.dll"), "pe64".toByteArray())
        writeBytes(File(wineLibDir, "i386-windows/lsteamclient.dll"), "pe32".toByteArray())

        val containerDir = File(baseDir, "container").apply { mkdirs() }
        val container = Container("STEAM_4422320").apply {
            rootDir = containerDir
            setWineVersion("proton-11.0-3-arm64ec-2")
        }
        val context = contextWithImageFs(filesDir, imageFsRoot)

        BionicSteamAssetsDependency.extractLsteamclientIntoPrefix(context, container)

        val patchedBytes = unixSo.readBytes()
        assertEquals(inputBytes.size, patchedBytes.size)
        assertTrue(unixSo.canExecute())
        assertFalse(
            "lsteamclient.so still contains hardcoded app.gamenative path",
            containsAscii(patchedBytes, "app.gamenative"),
        )
        assertEquals(
            listOf(expectedLibPath),
            extractCStringSlots(patchedBytes, inputBytes),
        )
        assertTrue(containsAscii(patchedBytes, SENTINEL_BEFORE))
        assertTrue(containsAscii(patchedBytes, SENTINEL_AFTER))
        assertEquals("pe64", File(containerDir, ".wine/drive_c/windows/system32/lsteamclient.dll").readText())
        assertEquals("pe32", File(containerDir, ".wine/drive_c/windows/syswow64/lsteamclient.dll").readText())

        BionicSteamAssetsDependency.extractLsteamclientIntoPrefix(context, container)
        assertTrue(patchedBytes.contentEquals(unixSo.readBytes()))
    }

    @Test
    fun extractLsteamclientIntoPrefixRelocatesExtractedArchiveUnixLib() {
        val baseDir = newShortTempDir()
        val filesDir = File(baseDir, "f").apply { mkdirs() }
        val imageFsRoot = File(filesDir, "imagefs").apply { mkdirs() }
        val expectedLibPath = File(imageFsRoot, "usr/lib/libsteamclient.so").absolutePath
        assertTrue(
            "test target path must fit inside upstream slot: $expectedLibPath",
            expectedLibPath.toByteArray(Charsets.UTF_8).size < AARCH64_SIMD_COPY_BYTES,
        )

        val inputBytes = buildFakeBinary(listOf(UPSTREAM_LIBSTEAMCLIENT_PATH))
        buildLsteamclientArchive(
            workDir = baseDir,
            destArchive = File(filesDir, "lsteamclient-x86_64-proton10.tzst"),
            files = mapOf(
                "x86_64-unix/lsteamclient.so" to inputBytes,
                "x86_64-windows/lsteamclient.dll" to "pe64".toByteArray(),
                "i386-windows/lsteamclient.dll" to "pe32".toByteArray(),
            ),
        )

        val containerDir = File(baseDir, "container").apply { mkdirs() }
        val container = Container("STEAM_1").apply {
            rootDir = containerDir
            setWineVersion("proton-10.0-4-x86_64-1")
        }
        val context = contextWithImageFs(filesDir, imageFsRoot)

        BionicSteamAssetsDependency.extractLsteamclientIntoPrefix(context, container)

        val unixSo = File(imageFsRoot, "opt/wine/lib/wine/x86_64-unix/lsteamclient.so")
        val patchedBytes = unixSo.readBytes()
        assertEquals(inputBytes.size, patchedBytes.size)
        assertFalse(containsAscii(patchedBytes, "app.gamenative"))
        assertEquals(listOf(expectedLibPath), extractCStringSlots(patchedBytes, inputBytes))
        assertEquals("pe64", File(containerDir, ".wine/drive_c/windows/system32/lsteamclient.dll").readText())
        assertEquals("pe32", File(containerDir, ".wine/drive_c/windows/syswow64/lsteamclient.dll").readText())
    }

    @Test
    fun extractLsteamclientIntoPrefixFallsBackToSonameWhenTargetPathExceedsSlot() {
        val baseDir = newShortTempDir()
        val filesDir = File(baseDir, "very_long_sandbox_directory_exceeding_upstream_slot/files").apply { mkdirs() }
        val imageFsRoot = File(filesDir, "imagefs").apply { mkdirs() }
        val targetPath = File(imageFsRoot, "usr/lib/libsteamclient.so").absolutePath
        assertTrue(targetPath.toByteArray(Charsets.UTF_8).size > UPSTREAM_LIBSTEAMCLIENT_PATH.length)

        val wineLibDir = File(imageFsRoot, "opt/wine/lib/wine")
        val unixSo = File(wineLibDir, "aarch64-unix/lsteamclient.so")
        val inputBytes = buildFakeBinary(listOf(UPSTREAM_LIBSTEAMCLIENT_PATH))
        unixSo.parentFile?.mkdirs()
        unixSo.writeBytes(inputBytes)
        unixSo.setExecutable(true, false)

        writeBytes(File(wineLibDir, "aarch64-windows/lsteamclient.dll"), "pe64".toByteArray())
        writeBytes(File(wineLibDir, "i386-windows/lsteamclient.dll"), "pe32".toByteArray())

        val containerDir = File(baseDir, "container").apply { mkdirs() }
        val container = Container("STEAM_4422320").apply {
            rootDir = containerDir
            setWineVersion("proton-11.0-3-arm64ec-2")
        }
        val context = contextWithImageFs(filesDir, imageFsRoot)

        BionicSteamAssetsDependency.extractLsteamclientIntoPrefix(context, container)

        val patchedBytes = unixSo.readBytes()
        assertEquals(inputBytes.size, patchedBytes.size)
        assertFalse(containsAscii(patchedBytes, "app.gamenative"))
        assertEquals(listOf("libsteamclient.so"), extractCStringSlots(patchedBytes, inputBytes))
    }

    @Test
    fun replacementLibsteamclientPathHandlesVibeGnGoldUpstreamAndAarch64Boundary() {
        assertEquals(
            "/data/data/app.vibegn/files/imagefs/usr/lib/libsteamclient.so",
            BionicSteamAssetsDependency.replacementLibsteamclientPath(
                "/data/user/0/app.vibegn/files/imagefs/usr/lib/libsteamclient.so",
            ),
        )
        assertEquals(
            null,
            BionicSteamAssetsDependency.replacementLibsteamclientPath(UPSTREAM_LIBSTEAMCLIENT_PATH),
        )
        assertEquals(
            null,
            BionicSteamAssetsDependency.replacementLibsteamclientPath(
                "/data/user/0/app.gamenative/files/imagefs/usr/lib/libsteamclient.so",
            ),
        )

        val sixtySixByteGoldPath = "/data/user/0/app.vibegn.gold/files/imagefs/usr/lib/libsteamclient.so"
        assertEquals(66, sixtySixByteGoldPath.replaceFirst("/data/user/0/", "/data/data/").length)
        assertEquals("libsteamclient.so", BionicSteamAssetsDependency.replacementLibsteamclientPath(sixtySixByteGoldPath))

        val sixtyFourByteBoundaryPath = "/data/data/app.123456789/files/imagefs/usr/lib/libsteamclient.so"
        assertEquals(64, sixtyFourByteBoundaryPath.length)
        assertEquals("libsteamclient.so", BionicSteamAssetsDependency.replacementLibsteamclientPath(sixtyFourByteBoundaryPath))

        val sixtyFiveByteExactSlotPath = "/data/data/app.1234567890/files/imagefs/usr/lib/libsteamclient.so"
        assertEquals(65, sixtyFiveByteExactSlotPath.length)
        assertEquals(sixtyFiveByteExactSlotPath, BionicSteamAssetsDependency.replacementLibsteamclientPath(sixtyFiveByteExactSlotPath))
    }

    private fun contextWithImageFs(filesDir: File, imageFsRoot: File): Context {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getFilesDir(): File = filesDir
        }
        val imageFs = ImageFs.find(imageFsRoot)
        mockkStatic(ImageFs::class)
        every { ImageFs.find(any<Context>()) } returns imageFs
        return context
    }

    private fun newShortTempDir(): File {
        val root = File("/tmp")
        val parent = if (root.isDirectory && root.canWrite()) root else File(System.getProperty("java.io.tmpdir") ?: "/tmp")
        val dir = File(parent, "l${(System.nanoTime() and 0xfffffL).toString(36)}").apply { mkdirs() }
        tempDirs.add(dir)
        return dir
    }

    private fun writeBytes(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    private fun buildLsteamclientArchive(workDir: File, destArchive: File, files: Map<String, ByteArray>) {
        val stage = File(workDir, "stage").apply { mkdirs() }
        files.forEach { (rel, content) ->
            val out = File(stage, rel)
            out.parentFile?.mkdirs()
            out.writeBytes(content)
            if (rel.endsWith(".so")) out.setExecutable(true, false)
        }
        TarCompressorUtils.compress(
            TarCompressorUtils.Type.ZSTD,
            stage.listFiles() ?: emptyArray(),
            destArchive,
            1,
        )
        AssetUtils.deleteTree(stage)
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
        val needle = UPSTREAM_LIBSTEAMCLIENT_PATH.toByteArray(Charsets.US_ASCII)
        val result = mutableListOf<String>()
        var idx = 0
        while (idx <= original.size - needle.size) {
            val pos = indexOf(original, needle, idx)
            if (pos < 0) break
            var end = pos
            while (end < patched.size && patched[end] != 0.toByte()) end++
            result.add(String(patched, pos, end - pos, Charsets.UTF_8))
            var origEnd = pos + needle.size
            while (origEnd < original.size && original[origEnd] != 0.toByte()) origEnd++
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

    private companion object {
        const val UPSTREAM_LIBSTEAMCLIENT_PATH = "/data/data/app.gamenative/files/imagefs/usr/lib/libsteamclient.so"
        const val AARCH64_SIMD_COPY_BYTES = 64
        const val SENTINEL_BEFORE = "SENTINEL_BEFORE"
        const val SENTINEL_AFTER = "SENTINEL_AFTER"
    }
}

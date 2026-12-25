package com.winlator.core

import app.gamenative.utils.AssetUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class PackagePathRelocatorTest {

    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        tempDirs.forEach { AssetUtils.deleteTree(it) }
        tempDirs.clear()
    }

    @Test
    fun relocateRedirectLibsPatchesRealBundledRedirectLibraries() {
        val baseDir = newShortTempDir()
        val rootDir = File(baseDir, "files/imagefs").apply { mkdirs() }
        val redirectAsset = locateRepoFile("app/src/main/assets/redirect.tzst")
        assertTrue("Failed to extract redirect.tzst", TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, redirectAsset, rootDir))

        val libredirect = File(rootDir, "usr/lib/libredirect.so")
        val libredirectBionic = File(rootDir, "usr/lib/libredirect-bionic.so")
        assertTrue(libredirect.isFile)
        assertTrue(libredirectBionic.isFile)
        libredirect.setExecutable(true, false)
        libredirectBionic.setExecutable(true, false)

        val origRedirectSize = libredirect.length()
        val origBionicSize = libredirectBionic.length()
        assertTrue(containsAscii(libredirect.readBytes(), "app.gamenative"))
        assertTrue(containsAscii(libredirectBionic.readBytes(), "app.gamenative"))

        PackagePathRelocator.relocateRedirectLibs(rootDir, "app.vibegn")

        val patchedRedirect = libredirect.readBytes()
        val patchedBionic = libredirectBionic.readBytes()
        assertEquals(origRedirectSize, patchedRedirect.size.toLong())
        assertEquals(origBionicSize, patchedBionic.size.toLong())
        assertTrue(libredirect.canExecute())
        assertTrue(libredirectBionic.canExecute())

        assertFalse("libredirect.so still references app.gamenative", containsAscii(patchedRedirect, "app.gamenative"))
        assertFalse("libredirect-bionic.so still references app.gamenative", containsAscii(patchedBionic, "app.gamenative"))

        assertTrue(containsAscii(patchedBionic, "\u0000app.vibegn\u0000"))
        assertTrue(containsAscii(patchedBionic, "${baseDir.absolutePath}/cache/ffp_stats.%d\u0000"))

        assertTrue(containsAscii(patchedRedirect, "\u0000app.vibegn\u0000"))
        assertTrue(containsAscii(patchedRedirect, "\u0000app.vibegn/files/imagefs\u0000"))
        assertTrue(containsAscii(patchedRedirect, "${rootDir.absolutePath}/usr/tmp\u0000"))
        assertTrue(containsAscii(patchedRedirect, "${rootDir.absolutePath}/preload_loaded.txt\u0000"))
        assertTrue(containsAscii(patchedRedirect, "LD_PRELOAD=${rootDir.absolutePath}/libpluviagoldberg.so\u0000"))
        assertTrue(containsAscii(patchedRedirect, "${baseDir.absolutePath}/cache/ffp_stats.%d\u0000"))

        // Second call is idempotent.
        PackagePathRelocator.relocateRedirectLibs(rootDir, "app.vibegn")
        assertTrue(patchedRedirect.contentEquals(libredirect.readBytes()))
        assertTrue(patchedBionic.contentEquals(libredirectBionic.readBytes()))
    }

    @Test
    fun relocateGlibcBox64PatchesRealBundledBox64PtInterp() {
        val baseDir = newShortTempDir()
        val rootDir = File(baseDir, "files/imagefs").apply { mkdirs() }
        val box64Asset = locateRepoFile("app/src/main/assets/box86_64/box64-0.3.8.tzst")
        assertTrue("Failed to extract box64-0.3.8.tzst", TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, box64Asset, rootDir))

        val box64 = File(rootDir, "usr/local/bin/box64")
        assertTrue(box64.isFile)
        box64.setExecutable(true, false)
        val origSize = box64.length()
        assertTrue(containsAscii(box64.readBytes(), PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX))

        PackagePathRelocator.relocateGlibcBox64(rootDir)

        val patched = box64.readBytes()
        assertEquals(origSize, patched.size.toLong())
        assertTrue(box64.canExecute())
        assertFalse("box64 still references app.gamenative", containsAscii(patched, "app.gamenative"))
        assertTrue(containsAscii(patched, "${rootDir.absolutePath}/usr/lib/ld-linux-aarch64.so.1\u0000"))
    }

    @Test
    fun relocateGlibcImageFsHandlesNonZeroPrecededPtInterpMultiPathCStringsScriptsAndHomeExclusion() {
        val baseDir = newShortTempDir()
        val rootDir = File(baseDir, "files/imagefs").apply { mkdirs() }

        // 1. ELF64 binary whose PT_INTERP is immediately preceded by a non-zero byte (like usr/bin/makedb).
        val elf64Interp = "${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/usr/lib/ld-linux-aarch64.so.1"
        val elf64Bytes = buildMinimalElf64WithPtInterp(
            interp = elf64Interp,
            precedingByte = 's'.code.toByte(),
            extraCStrings = listOf(
                "${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/usr/bin:${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/usr/bin:/system/bin",
                "This program interpreter self-identifies as: $elf64Interp",
            ),
        )
        val elf64File = File(rootDir, "usr/bin/makedb").apply {
            parentFile?.mkdirs()
            writeBytes(elf64Bytes)
            setExecutable(true, false)
        }

        // 2. ELF32 binary whose PT_INTERP is preceded by a non-zero byte (like usr/bin/getconf32).
        val elf32Interp = "${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/usr/lib32/ld-linux-armhf.so.3"
        val elf32Bytes = buildMinimalElf32WithPtInterp(elf32Interp, precedingByte = '^'.code.toByte())
        val elf32File = File(rootDir, "usr/bin/getconf32").apply {
            writeBytes(elf32Bytes)
            setExecutable(true, false)
        }

        // 3. Text linker script and shell script.
        val linkerScript = File(rootDir, "usr/lib/libc.so").apply {
            parentFile?.mkdirs()
            writeText(
                "GROUP ( ${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/usr/lib/libc.so.6 " +
                    "AS_NEEDED ( ${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/usr/lib/ld-linux-aarch64.so.1 ) )\n",
            )
        }
        val shellScript = File(rootDir, "usr/bin/ldd").apply {
            val prefix = PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX
            writeText("#!$prefix/usr/bin/bash\nRTLD=$prefix/usr/lib/ld-linux-aarch64.so.1\n")
            setExecutable(true, false)
        }

        // 4. fonts.conf with legacy com.winlator prefix.
        val fontsConf = File(rootDir, "usr/etc/fonts/fonts.conf").apply {
            parentFile?.mkdirs()
            writeText("<fontconfig><dir>/data/data/com.winlator/files/imagefs/usr/share/fonts</dir></fontconfig>\n")
        }

        // 5. File inside home/ must NEVER be touched.
        val homeFile = File(rootDir, "home/xuser/user_note.txt").apply {
            parentFile?.mkdirs()
            writeText("${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/untouched\n")
        }

        PackagePathRelocator.ensureGlibcImageFsRelocated(rootDir, "app.vibegn")

        val patched64 = elf64File.readBytes()
        assertEquals(elf64Bytes.size, patched64.size)
        assertTrue(elf64File.canExecute())
        assertFalse(containsAscii(patched64, "app.gamenative"))
        assertTrue(containsAscii(patched64, "${rootDir.absolutePath}/usr/lib/ld-linux-aarch64.so.1\u0000"))
        assertTrue(
            containsAscii(
                patched64,
                "${rootDir.absolutePath}/usr/bin:${rootDir.absolutePath}/usr/bin:/system/bin\u0000",
            ),
        )
        assertTrue(
            containsAscii(
                patched64,
                "This program interpreter self-identifies as: ${rootDir.absolutePath}/usr/lib/ld-linux-aarch64.so.1\u0000",
            ),
        )

        val patched32 = elf32File.readBytes()
        assertEquals(elf32Bytes.size, patched32.size)
        assertFalse(containsAscii(patched32, "app.gamenative"))
        assertTrue(containsAscii(patched32, "${rootDir.absolutePath}/usr/lib32/ld-linux-armhf.so.3\u0000"))

        assertEquals(
            "GROUP ( ${rootDir.absolutePath}/usr/lib/libc.so.6 " +
                "AS_NEEDED ( ${rootDir.absolutePath}/usr/lib/ld-linux-aarch64.so.1 ) )\n",
            linkerScript.readText(),
        )
        assertTrue(shellScript.readText().startsWith("#!${rootDir.absolutePath}/usr/bin/bash\n"))
        assertTrue(shellScript.canExecute())
        assertEquals(
            "<fontconfig><dir>${rootDir.absolutePath}/usr/share/fonts</dir></fontconfig>\n",
            fontsConf.readText(),
        )
        assertEquals("${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/untouched\n", homeFile.readText())

        // Subsequent ensure call hits the O(1) stamp and preserves bytes identically.
        PackagePathRelocator.ensureGlibcImageFsRelocated(rootDir, "app.vibegn")
        assertTrue(patched64.contentEquals(elf64File.readBytes()))
    }

    @Test
    fun replacementHelpersRespectUpstreamAndSlotBounds() {
        assertEquals(
            "/data/data/app.vibegn/files/imagefs",
            PackagePathRelocator.replacementImageFsPrefix(File("/data/user/0/app.vibegn/files/imagefs")),
        )
        assertNull(PackagePathRelocator.replacementImageFsPrefix(File("/data/data/app.gamenative/files/imagefs")))
        assertNull(PackagePathRelocator.replacementImageFsPrefix(File("/data/user/0/app.gamenative/files/imagefs")))
        assertNull(PackagePathRelocator.replacementImageFsPrefix(File("/data/user/0/app.vibegn.gold/files/imagefs")))

        assertEquals(
            "/data/data/app.vibegn",
            PackagePathRelocator.replacementDataPrefix(File("/data/user/0/app.vibegn/files/imagefs"), "app.vibegn"),
        )
        assertEquals(
            "/data/user/10/app.vibegn",
            PackagePathRelocator.replacementDataPrefix(File("/data/user/10/app.vibegn/files/imagefs"), "app.vibegn"),
        )
        assertNull(
            PackagePathRelocator.replacementDataPrefix(File("/data/user/0/app.gamenative/files/imagefs"), "app.gamenative"),
        )
        assertNull(
            PackagePathRelocator.replacementDataPrefix(File("/data/user/0/app.vibegn.gold/files/imagefs"), "app.vibegn.gold"),
        )

        assertEquals("app.vibegn", PackagePathRelocator.replacementPackageName("app.vibegn"))
        assertNull(PackagePathRelocator.replacementPackageName("app.gamenative"))
        assertNull(PackagePathRelocator.replacementPackageName("app.vibegn.gold"))
    }

    @Test
    fun relocateGraphicsDriverFilesPatchesRealBundledWrapperTurnipAndVortekArchives() {
        val baseDir = newShortTempDir()
        val rootDir = File(baseDir, "files/imagefs").apply { mkdirs() }

        val wrapperAsset = locateRepoFile("app/src/legacy/assets/graphics_driver/wrapper-gamenative.tzst")
        assertTrue(TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, wrapperAsset, rootDir))
        val wrapperSo = File(rootDir, "usr/lib/libvulkan_wrapper.so")
        assertTrue(wrapperSo.isFile)
        val origWrapperSize = wrapperSo.length()
        assertTrue(containsAscii(wrapperSo.readBytes(), "app.gamenative"))

        val vortekAsset = locateRepoFile("app/src/legacy/assets/graphics_driver/vortek-2.1.tzst")
        assertTrue(TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, vortekAsset, rootDir))
        val vortekSo = File(rootDir, "usr/lib/libvulkan_vortek.so")
        val vortekIcd = File(rootDir, "usr/share/vulkan/icd.d/vortek_icd.aarch64.json")
        assertTrue(vortekSo.isFile && vortekIcd.isFile)
        val origVortekSize = vortekSo.length()
        assertTrue(containsAscii(vortekSo.readBytes(), "app.gamenative"))
        assertTrue(vortekIcd.readText().contains("app.gamenative"))

        val turnip253Asset = locateRepoFile("app/src/legacy/assets/graphics_driver/turnip-25.3.0.tzst")
        assertTrue(TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, turnip253Asset, rootDir))
        val freedrenoIcd = File(rootDir, "usr/share/vulkan/icd.d/freedreno_icd.aarch64.json")
        assertTrue(freedrenoIcd.readText().contains("app.gamenative"))

        val wrapperIcd = File(rootDir, "usr/share/vulkan/icd.d/wrapper_icd.aarch64.json").apply {
            writeText(
                """{"ICD":{"library_path":"/data/data/com.winlator.cmod/files/imagefs/usr/lib/libvulkan_wrapper.so"}}""",
            )
        }

        PackagePathRelocator.relocateGraphicsDriverFiles(rootDir)

        val patchedWrapper = wrapperSo.readBytes()
        assertEquals(origWrapperSize, patchedWrapper.size.toLong())
        assertFalse("libvulkan_wrapper.so still references app.gamenative", containsAscii(patchedWrapper, "app.gamenative"))
        assertTrue(containsAscii(patchedWrapper, "${rootDir.absolutePath}/usr/cache\u0000"))
        assertTrue(containsAscii(patchedWrapper, "${rootDir.absolutePath}/usr/cache/bcn_pipelines_%s_%08x.bin\u0000"))
        assertTrue(containsAscii(patchedWrapper, "${rootDir.absolutePath}/usr/tmp/wrapper_diag_%s.txt\u0000"))

        val patchedVortek = vortekSo.readBytes()
        assertEquals(origVortekSize, patchedVortek.size.toLong())
        assertFalse("libvulkan_vortek.so still references app.gamenative", containsAscii(patchedVortek, "app.gamenative"))
        assertTrue(containsAscii(patchedVortek, "${rootDir.absolutePath}/usr/lib\u0000"))

        assertFalse(vortekIcd.readText().contains("app.gamenative"))
        assertTrue(vortekIcd.readText().contains("${rootDir.absolutePath}/usr/lib/libvulkan_vortek.so"))
        assertFalse(freedrenoIcd.readText().contains("app.gamenative"))
        assertTrue(freedrenoIcd.readText().contains("${rootDir.absolutePath}/usr/lib/libvulkan_freedreno.so"))
        assertFalse(wrapperIcd.readText().contains("com.winlator.cmod"))
        assertTrue(wrapperIcd.readText().contains("${rootDir.absolutePath}/usr/lib/libvulkan_wrapper.so"))

        // Older Turnip ICD JSONs embed /data/data/com.winlator/files/imagefs.
        val turnip251Asset = locateRepoFile("app/src/legacy/assets/graphics_driver/turnip-25.1.0.tzst")
        assertTrue(TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, turnip251Asset, rootDir))
        assertTrue(freedrenoIcd.readText().contains("com.winlator"))
        PackagePathRelocator.relocateGraphicsDriverFiles(rootDir)
        assertFalse(freedrenoIcd.readText().contains("com.winlator"))
        assertTrue(freedrenoIcd.readText().contains("${rootDir.absolutePath}/usr/lib/libvulkan_freedreno.so"))
    }

    @Test
    fun relocateProtonUnixLibsPatchesAarch64AndX64NtdllThroughSymlink() {
        val baseDir = newShortTempDir()
        val rootDir = File(baseDir, "files/imagefs").apply { mkdirs() }
        val sharedProton = File(baseDir, "files/imagefs_shared/proton/proton-11.0-3-arm64ec-9").apply { mkdirs() }
        val optProtonLink = File(rootDir, "opt/proton-11.0-3-arm64ec-9")
        optProtonLink.parentFile?.mkdirs()
        java.nio.file.Files.createSymbolicLink(optProtonLink.toPath(), sharedProton.toPath())

        val ntdllPathString = "${PackagePathRelocator.UPSTREAM_IMAGEFS_PREFIX}/"
        val aarch64NtdllBytes = buildMinimalElf64WithPtInterp(
            interp = "/system/bin/linker64",
            precedingByte = 0,
            extraCStrings = listOf(ntdllPathString, "dosdevices/z:"),
        )
        val x64NtdllBytes = buildMinimalElf64WithPtInterp(
            interp = "/system/bin/linker64",
            precedingByte = 0,
            extraCStrings = listOf(ntdllPathString),
        )
        val aarch64Ntdll = File(sharedProton, "lib/wine/aarch64-unix/ntdll.so").apply {
            parentFile?.mkdirs()
            writeBytes(aarch64NtdllBytes)
            setExecutable(true, false)
        }
        val x64Ntdll = File(sharedProton, "lib/wine/x86_64-unix/ntdll.so").apply {
            parentFile?.mkdirs()
            writeBytes(x64NtdllBytes)
        }

        PackagePathRelocator.relocateProtonUnixLibs(optProtonLink, rootDir)

        val patchedArm = aarch64Ntdll.readBytes()
        val patchedX64 = x64Ntdll.readBytes()
        assertEquals(aarch64NtdllBytes.size, patchedArm.size)
        assertEquals(x64NtdllBytes.size, patchedX64.size)
        assertTrue(aarch64Ntdll.canExecute())
        assertFalse(containsAscii(patchedArm, "app.gamenative"))
        assertFalse(containsAscii(patchedX64, "app.gamenative"))
        assertTrue(containsAscii(patchedArm, "${rootDir.absolutePath}/\u0000"))
        assertTrue(containsAscii(patchedX64, "${rootDir.absolutePath}/\u0000"))
        assertTrue(containsAscii(patchedArm, "dosdevices/z:\u0000"))

        val stamp = File(sharedProton, ".vibegn_proton_relocated")
        assertTrue("Expected relocation stamp in shared Proton dir", stamp.isFile)
        val stampMtime = stamp.lastModified()
        PackagePathRelocator.relocateProtonUnixLibs(optProtonLink, rootDir)
        assertEquals(stampMtime, stamp.lastModified())
    }

    @Test
    fun prepareSteamBootstrapBinaryPatchesRealJniLibWithoutTouchingAdjacentCode() {
        val baseDir = newShortTempDir()
        val filesDir = File(baseDir, "files").apply { mkdirs() }
        val sourceBin = locateRepoFile("app/src/main/jniLibs/arm64-v8a/libsteambootstrap.so")
        val origBytes = sourceBin.readBytes()

        // Upstream package returns original binary directly without copying.
        assertEquals(sourceBin, PackagePathRelocator.prepareSteamBootstrapBinary(sourceBin, filesDir, "app.gamenative"))

        // 12+ byte package cannot terminate before immediate "ve" at stack offset 12, so falls back cleanly.
        assertEquals(sourceBin, PackagePathRelocator.prepareSteamBootstrapBinary(sourceBin, filesDir, "app.vibegn.gold"))

        // Relocate for app.vibegn (10 bytes <= 11-byte split-literal limit).
        val relocated = PackagePathRelocator.prepareSteamBootstrapBinary(sourceBin, filesDir, "app.vibegn")
        assertTrue(relocated != sourceBin)
        assertTrue(relocated.isFile)
        assertTrue(relocated.canExecute())

        val patched = relocated.readBytes()
        assertEquals(origBytes.size, patched.size)

        // Verify exact split-literal offsets 0x11c0 ("app.vibe") and 0x11d0 ("gn\0\0").
        assertEquals("app.vibe", patched.copyOfRange(0x11c0, 0x11c8).toString(Charsets.US_ASCII))
        assertTrue(
            "Expected gn\\0\\0 at 0x11d0",
            byteArrayOf('g'.code.toByte(), 'n'.code.toByte(), 0, 0).contentEquals(patched.copyOfRange(0x11d0, 0x11d4)),
        )
        // Bytes 0x11c8..0x11cf are live ARM64 instructions (mov w0, #0x10; ret) and MUST be preserved identically.
        assertTrue(
            "Live ARM64 instructions between split literal slots were altered",
            origBytes.copyOfRange(0x11c8, 0x11d0).contentEquals(patched.copyOfRange(0x11c8, 0x11d0)),
        )
        // Every byte outside the two patched slots (0x11c0..0x11c7 and 0x11d0..0x11d3) must be identical.
        for (i in origBytes.indices) {
            if (i in 0x11c0 until 0x11c8 || i in 0x11d0 until 0x11d4) continue
            assertEquals("Unexpected byte mutation at offset 0x${i.toString(16)}", origBytes[i], patched[i])
        }

        // Cached copy is reused on second call without rewriting.
        val cachedMtime = relocated.lastModified()
        val second = PackagePathRelocator.prepareSteamBootstrapBinary(sourceBin, filesDir, "app.vibegn")
        assertEquals(relocated, second)
        assertEquals(cachedMtime, second.lastModified())
    }

    private fun buildMinimalElf64WithPtInterp(
        interp: String,
        precedingByte: Byte,
        extraCStrings: List<String>,
    ): ByteArray {
        val phOff = 64
        val phEntSize = 56
        val interpOffset = phOff + phEntSize + 1 // +1 so precedingByte sits directly before PT_INTERP
        val interpBytes = (interp + "\u0000").toByteArray(Charsets.US_ASCII)

        val tail = ByteArrayOutputStream()
        tail.write(0)
        for (s in extraCStrings) {
            tail.write(s.toByteArray(Charsets.US_ASCII))
            tail.write(0)
        }
        val tailBytes = tail.toByteArray()

        val totalSize = interpOffset + interpBytes.size + tailBytes.size
        val bytes = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bytes[0] = 0x7f
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2 // ELFCLASS64
        bytes[5] = 1 // ELFDATA2LSB
        buf.putLong(32, phOff.toLong())
        buf.putShort(54, phEntSize.toShort())
        buf.putShort(56, 1.toShort())

        // Program header: PT_INTERP (3)
        buf.putInt(phOff, 3)
        buf.putLong(phOff + 8, interpOffset.toLong())
        buf.putLong(phOff + 32, interpBytes.size.toLong())

        bytes[interpOffset - 1] = precedingByte
        System.arraycopy(interpBytes, 0, bytes, interpOffset, interpBytes.size)
        System.arraycopy(tailBytes, 0, bytes, interpOffset + interpBytes.size, tailBytes.size)
        return bytes
    }

    private fun buildMinimalElf32WithPtInterp(interp: String, precedingByte: Byte): ByteArray {
        val phOff = 52
        val phEntSize = 32
        val interpOffset = phOff + phEntSize + 1
        val interpBytes = (interp + "\u0000").toByteArray(Charsets.US_ASCII)
        val bytes = ByteArray(interpOffset + interpBytes.size + 4)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bytes[0] = 0x7f
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 1 // ELFCLASS32
        bytes[5] = 1 // ELFDATA2LSB
        buf.putInt(28, phOff)
        buf.putShort(42, phEntSize.toShort())
        buf.putShort(44, 1.toShort())

        buf.putInt(phOff, 3) // PT_INTERP
        buf.putInt(phOff + 4, interpOffset)
        buf.putInt(phOff + 16, interpBytes.size)

        bytes[interpOffset - 1] = precedingByte
        System.arraycopy(interpBytes, 0, bytes, interpOffset, interpBytes.size)
        return bytes
    }

    private fun locateRepoFile(relPath: String): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            File(cwd, relPath),
            File(cwd.parentFile, relPath),
            File(cwd, relPath.removePrefix("app/")),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate repo file $relPath from ${cwd.absolutePath}")
    }

    private fun newShortTempDir(): File {
        val root = File("/tmp")
        val parent = if (root.isDirectory && root.canWrite()) {
            root
        } else {
            File(System.getProperty("java.io.tmpdir") ?: ".")
        }
        repeat(100) { attempt ->
            val candidate = File(parent, "vgn${(System.nanoTime() + attempt).toULong().toString(36).takeLast(5)}")
            if (candidate.mkdir()) {
                tempDirs.add(candidate)
                return candidate
            }
        }
        error("Failed to allocate short temp dir under ${parent.absolutePath}")
    }

    private fun containsAscii(bytes: ByteArray, needle: String): Boolean {
        val target = needle.toByteArray(Charsets.UTF_8)
        return PackagePathRelocator.indexOf(bytes, target, 0) >= 0
    }
}

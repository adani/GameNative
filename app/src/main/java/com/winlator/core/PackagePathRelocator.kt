package com.winlator.core

import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * Relocates hardcoded upstream `app.gamenative` (and legacy `com.winlator*`) sandbox paths inside
 * extracted runtime binaries and text configs when running under a different package ID such as
 * `app.vibegn`.
 */
object PackagePathRelocator {
    const val UPSTREAM_PACKAGE = "app.gamenative"
    const val UPSTREAM_DATA_PREFIX = "/data/data/$UPSTREAM_PACKAGE"
    const val UPSTREAM_USER0_PREFIX = "/data/user/0/$UPSTREAM_PACKAGE"
    const val UPSTREAM_IMAGEFS_PREFIX = "$UPSTREAM_DATA_PREFIX/files/imagefs"
    const val UPSTREAM_IMAGEFS_REL = "$UPSTREAM_PACKAGE/files/imagefs"

    private const val GLIBC_STAMP_REL_PATH = ".winlator/.vibegn_glibc_relocated"
    private const val BOX64_STAMP_REL_PATH = ".winlator/.vibegn_box64_relocated"
    private const val ELF_PT_INTERP = 3
    private const val ELF_CLASS_32: Byte = 1
    private const val ELF_CLASS_64: Byte = 2
    private const val ELF_DATA_LSB: Byte = 1

    private val UPSTREAM_PACKAGE_BYTES = UPSTREAM_PACKAGE.toByteArray(Charsets.US_ASCII)
    private val UPSTREAM_IMAGEFS_REL_BYTES = UPSTREAM_IMAGEFS_REL.toByteArray(Charsets.US_ASCII)
    private val UPSTREAM_DATA_PREFIX_BYTES = UPSTREAM_DATA_PREFIX.toByteArray(Charsets.US_ASCII)
    private val UPSTREAM_IMAGEFS_PREFIX_BYTES = UPSTREAM_IMAGEFS_PREFIX.toByteArray(Charsets.US_ASCII)

    private val LEGACY_TEXT_IMAGEFS_PREFIXES = listOf(
        "/data/data/app.gamenative/files/imagefs",
        "/data/user/0/app.gamenative/files/imagefs",
        "/data/data/com.winlator.cmod/files/imagefs",
        "/data/user/0/com.winlator.cmod/files/imagefs",
        "/data/data/com.winlator/files/imagefs",
        "/data/user/0/com.winlator/files/imagefs",
    )

    private val GLIBC_SUBDIRS = listOf(
        "usr/bin",
        "usr/local/bin",
        "usr/sbin",
        "usr/libexec",
        "usr/lib",
        "usr/lib32",
    )

    private val REDIRECT_LIB_REL_PATHS = listOf(
        "usr/lib/libredirect.so",
        "usr/lib/libredirect-bionic.so",
    )

    private val GLIBC_BOX64_REL_PATHS = listOf(
        "usr/local/bin/box64",
        "usr/bin/box64",
    )

    private val GRAPHICS_DRIVER_ELF_REL_PATHS = listOf(
        "usr/lib/libvulkan_wrapper.so",
        "usr/lib/libvulkan_vortek.so",
        "lib/libvulkan_vortek.so",
        "usr/lib/arm-linux-gnueabihf/libvulkan_vortek.so",
    )

    private const val PROTON_STAMP_REL_PATH = ".vibegn_proton_relocated"
    private val PROTON_NTDLL_REL_PATHS = listOf(
        "lib/wine/aarch64-unix/ntdll.so",
        "lib/wine/x86_64-unix/ntdll.so",
        "lib/aarch64-unix/ntdll.so",
        "lib/x86_64-unix/ntdll.so",
    )

    private const val STEAM_BOOTSTRAP_DIR = "steambootstrap"
    private const val STEAM_BOOTSTRAP_BIN = "libsteambootstrap.so"
    private const val STEAM_BOOTSTRAP_STAMP = ".reloc_stamp"
    private const val STEAM_BOOTSTRAP_SPLIT_MAX_LEN = 11
    private val STEAM_BOOTSTRAP_PART1 = "app.game".toByteArray(Charsets.US_ASCII)
    private val STEAM_BOOTSTRAP_PART2 = byteArrayOf(
        'n'.code.toByte(),
        'a'.code.toByte(),
        't'.code.toByte(),
        'i'.code.toByte(),
        0,
        0,
        0,
        0,
    )
    private val STEAM_BOOTSTRAP_PATH_FMT = "/data/data/%s/files/".toByteArray(Charsets.US_ASCII)
    private val UPSTREAM_ENV_PATH_REGEX = Regex("""(/data/(?:data|user/0)/)app\.gamenative(?=/|$|[\s:;,"'])""")

    @JvmStatic
    fun relocateEnvVars(envVars: String, packageName: String): String {
        if (envVars.isEmpty() || packageName.isBlank() || packageName == UPSTREAM_PACKAGE) return envVars
        if (!envVars.contains(UPSTREAM_PACKAGE)) return envVars
        return UPSTREAM_ENV_PATH_REGEX.replace(envVars) { match ->
            "${match.groupValues[1]}$packageName"
        }
    }

    internal fun canonicalizeAndroidDataPath(path: String): String {
        val normalized = path.trimEnd('/')
        return if (normalized.startsWith("/data/user/0/")) {
            "/data/data/" + normalized.removePrefix("/data/user/0/")
        } else {
            normalized
        }
    }

    internal fun replacementImageFsPrefix(rootDir: File): String? {
        val canonical = canonicalizeAndroidDataPath(rootDir.absolutePath)
        if (canonical == UPSTREAM_IMAGEFS_PREFIX) return null
        return if (canonical.toByteArray(Charsets.UTF_8).size <= UPSTREAM_IMAGEFS_PREFIX_BYTES.size) {
            canonical
        } else {
            null
        }
    }

    internal fun replacementDataPrefix(rootDir: File, packageName: String): String? {
        val canonicalRoot = canonicalizeAndroidDataPath(rootDir.absolutePath)
        val candidate = if (canonicalRoot.endsWith("/files/imagefs")) {
            canonicalRoot.removeSuffix("/files/imagefs")
        } else if (packageName.isNotBlank()) {
            "/data/data/$packageName"
        } else {
            return null
        }
        if (candidate == UPSTREAM_DATA_PREFIX) return null
        return if (candidate.toByteArray(Charsets.UTF_8).size <= UPSTREAM_DATA_PREFIX_BYTES.size) {
            candidate
        } else {
            null
        }
    }

    internal fun replacementPackageName(packageName: String): String? {
        if (packageName.isBlank() || packageName == UPSTREAM_PACKAGE) return null
        return if (packageName.toByteArray(Charsets.UTF_8).size <= UPSTREAM_PACKAGE_BYTES.size) {
            packageName
        } else {
            null
        }
    }

    @JvmStatic
    fun relocateRedirectLibs(rootDir: File, packageName: String) {
        val imageFsReplacement = replacementImageFsPrefix(rootDir)
        val dataReplacement = replacementDataPrefix(rootDir, packageName)
        val pkgReplacement = replacementPackageName(packageName)
        if (imageFsReplacement == null && dataReplacement == null && pkgReplacement == null) {
            if (packageName != UPSTREAM_PACKAGE) {
                Timber.w(
                    "Skipping redirect library relocation for %s (%s): exceeds upstream slot length",
                    packageName,
                    rootDir.absolutePath,
                )
            }
            return
        }

        val imageFsBytes = imageFsReplacement?.toByteArray(Charsets.UTF_8)
        val dataBytes = dataReplacement?.toByteArray(Charsets.UTF_8)
        val pkgBytes = pkgReplacement?.toByteArray(Charsets.UTF_8)
        val pkgImageFsRelBytes = pkgReplacement?.let { "$it/files/imagefs".toByteArray(Charsets.UTF_8) }

        for (relPath in REDIRECT_LIB_REL_PATHS) {
            val libFile = File(rootDir, relPath)
            if (!isRegularNonSymlinkFile(libFile)) continue
            val bytes = libFile.readBytes()
            var replacements = 0
            if (imageFsBytes != null) {
                replacements += replacePrefixInCStringsInPlace(bytes, UPSTREAM_IMAGEFS_PREFIX_BYTES, imageFsBytes)
            }
            if (dataBytes != null) {
                replacements += replacePrefixInCStringsInPlace(bytes, UPSTREAM_DATA_PREFIX_BYTES, dataBytes)
            }
            if (pkgImageFsRelBytes != null) {
                replacements += replaceExactCStringInPlace(bytes, UPSTREAM_IMAGEFS_REL_BYTES, pkgImageFsRelBytes)
            }
            if (pkgBytes != null) {
                replacements += replaceExactCStringInPlace(bytes, UPSTREAM_PACKAGE_BYTES, pkgBytes)
            }
            if (replacements > 0) {
                writeAtomically(libFile, bytes)
                Timber.i("Relocated %d string(s) in %s for package %s", replacements, libFile.name, packageName)
            }
        }
    }

    @JvmStatic
    fun relocateFontsConf(rootDir: File) {
        val fontsConf = File(rootDir, "usr/etc/fonts/fonts.conf")
        if (!isRegularNonSymlinkFile(fontsConf)) return
        val targetPrefix = canonicalizeAndroidDataPath(rootDir.absolutePath)
        relocateTextFile(fontsConf, LEGACY_TEXT_IMAGEFS_PREFIXES, targetPrefix)
    }

    @JvmStatic
    fun relocateVulkanIcdFiles(rootDir: File) {
        val icdDir = File(rootDir, "usr/share/vulkan/icd.d")
        if (!icdDir.isDirectory || Files.isSymbolicLink(icdDir.toPath())) return
        val targetPrefix = canonicalizeAndroidDataPath(rootDir.absolutePath)
        var patched = 0
        icdDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".json") && relocateTextFile(file, LEGACY_TEXT_IMAGEFS_PREFIXES, targetPrefix)) {
                patched++
            }
        }
        if (patched > 0) {
            Timber.i("Relocated %d Vulkan ICD JSON file(s) to %s", patched, targetPrefix)
        }
    }

    @JvmStatic
    fun relocateGraphicsDriverFiles(rootDir: File) {
        relocateVulkanIcdFiles(rootDir)
        val replacement = replacementImageFsPrefix(rootDir) ?: return
        val replacementBytes = replacement.toByteArray(Charsets.UTF_8)
        var patched = 0
        for (relPath in GRAPHICS_DRIVER_ELF_REL_PATHS) {
            val driverLib = File(rootDir, relPath)
            if (!isRegularNonSymlinkFile(driverLib)) continue
            try {
                if (relocateBinaryOrTextFile(driverLib, replacement, replacementBytes)) {
                    patched++
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to relocate graphics driver binary %s", driverLib.absolutePath)
            }
        }
        if (patched > 0) {
            Timber.i("Relocated %d graphics driver binary(ies) to %s", patched, replacement)
        }
    }

    /**
     * Relocates hardcoded `/data/data/app.gamenative/files/imagefs/` inside Proton 10/11 `ntdll.so`
     * (used to populate `dosdevices/z:`) to [imageFsRootDir]. Safe to call on every launch via an
     * O(1) stamp check in the resolved Proton install directory.
     */
    @JvmStatic
    @Synchronized
    fun relocateProtonUnixLibs(protonDir: File, imageFsRootDir: File) {
        val resolvedDir = runCatching { protonDir.canonicalFile }.getOrElse { protonDir }
        if (!resolvedDir.isDirectory) return
        val replacement = replacementImageFsPrefix(imageFsRootDir) ?: return

        val presentLibs = PROTON_NTDLL_REL_PATHS
            .map { rel -> rel to File(resolvedDir, rel) }
            .filter { (_, f) -> isRegularNonSymlinkFile(f) }
        if (presentLibs.isEmpty()) return

        val stampFile = File(resolvedDir, PROTON_STAMP_REL_PATH)
        val preStamp = protonStampValue(replacement, presentLibs)
        if (readStamp(stampFile) == preStamp) return

        val replacementBytes = replacement.toByteArray(Charsets.UTF_8)
        var patched = 0
        var failed = 0
        for ((_, soFile) in presentLibs) {
            try {
                if (relocateBinaryOrTextFile(soFile, replacement, replacementBytes)) {
                    patched++
                }
            } catch (e: Exception) {
                failed++
                Timber.e(e, "Failed to relocate Proton unix library %s", soFile.absolutePath)
            }
        }
        if (failed == 0) {
            writeStamp(stampFile, protonStampValue(replacement, presentLibs))
        }
        if (patched > 0) {
            Timber.i("Relocated %d Proton ntdll.so binary(ies) in %s to %s", patched, resolvedDir.name, replacement)
        }
    }

    private fun protonStampValue(replacement: String, libs: List<Pair<String, File>>): String {
        val meta = libs.joinToString(";") { (rel, file) -> "$rel:${file.length()}:${file.lastModified()}" }
        return "$replacement|$meta"
    }

    @JvmStatic
    @Synchronized
    fun prepareSteamBootstrapBinary(sourceBin: File, filesDir: File, packageName: String): File {
        if (!sourceBin.isFile || packageName.isBlank() || packageName == UPSTREAM_PACKAGE) {
            return sourceBin
        }
        val destDir = File(filesDir, STEAM_BOOTSTRAP_DIR)
        val destBin = File(destDir, STEAM_BOOTSTRAP_BIN)
        val stampFile = File(destDir, STEAM_BOOTSTRAP_STAMP)
        val expectedStamp = "$packageName|${sourceBin.length()}|${sourceBin.lastModified()}"
        if (destBin.isFile && readStamp(stampFile) == expectedStamp) {
            destBin.setExecutable(true, false)
            return destBin
        }

        val bytes = try {
            sourceBin.readBytes()
        } catch (e: Exception) {
            Timber.e(e, "Failed to read %s for relocation", sourceBin.absolutePath)
            return sourceBin
        }
        val replacements = relocateSteamBootstrapBytes(bytes, packageName)
        if (replacements <= 0) {
            Timber.w(
                "Could not relocate libsteambootstrap.so for package %s; falling back to packaged binary",
                packageName,
            )
            return sourceBin
        }

        destDir.mkdirs()
        val tmp = File(destDir, "$STEAM_BOOTSTRAP_BIN.reloc")
        return try {
            tmp.writeBytes(bytes)
            tmp.setReadable(true, false)
            tmp.setExecutable(true, false)
            if (!tmp.renameTo(destBin)) {
                tmp.delete()
                Timber.e("Failed to promote relocated %s", destBin.absolutePath)
                sourceBin
            } else {
                writeStamp(stampFile, expectedStamp)
                Timber.i("Prepared relocated libsteambootstrap.so (%d patch(es)) for %s", replacements, packageName)
                destBin
            }
        } catch (e: Exception) {
            tmp.delete()
            Timber.e(e, "Failed to write relocated %s", destBin.absolutePath)
            sourceBin
        }
    }

    /**
     * Patches the hardcoded `app.gamenative` package ID inside `libsteambootstrap.so`:
     * - Contiguous exact C-string `app.gamenative` if present (package <= 14 UTF-8 bytes).
     * - Split ARM64 `.rodata` literal pool (`"app.game"` + live instructions + `"nati\0\0\0\0"`,
     *   followed at runtime by an immediate `"ve"` at offset 12), leaving all bytes between the two
     *   literal slots untouched. Requires package <= 11 UTF-8 bytes so the NUL terminator lands
     *   before offset 12's immediate `"ve"`.
     */
    internal fun relocateSteamBootstrapBytes(bytes: ByteArray, packageName: String): Int {
        val pkgBytes = replacementPackageName(packageName)?.toByteArray(Charsets.UTF_8) ?: return 0
        var replacements = replaceExactCStringInPlace(bytes, UPSTREAM_PACKAGE_BYTES, pkgBytes)
        if (replacements > 0) return replacements
        if (pkgBytes.size > STEAM_BOOTSTRAP_SPLIT_MAX_LEN) return 0
        if (indexOf(bytes, STEAM_BOOTSTRAP_PATH_FMT, 0) < 0) return 0

        var searchFrom = 0
        while (searchFrom <= bytes.size - STEAM_BOOTSTRAP_PART1.size) {
            val part1Pos = indexOf(bytes, STEAM_BOOTSTRAP_PART1, searchFrom)
            if (part1Pos < 0) break
            val part2Pos = findNearbyPart2(bytes, part1Pos)
            if (part2Pos >= 0) {
                val firstLen = minOf(8, pkgBytes.size)
                System.arraycopy(pkgBytes, 0, bytes, part1Pos, firstLen)
                bytes.fill(0, part1Pos + firstLen, part1Pos + 8)

                val secondLen = (pkgBytes.size - 8).coerceAtLeast(0)
                if (secondLen > 0) {
                    System.arraycopy(pkgBytes, 8, bytes, part2Pos, secondLen)
                }
                bytes.fill(0, part2Pos + secondLen, part2Pos + 4)
                replacements++
                searchFrom = part2Pos + STEAM_BOOTSTRAP_PART2.size
            } else {
                searchFrom = part1Pos + 1
            }
        }
        return replacements
    }

    private fun findNearbyPart2(bytes: ByteArray, part1Pos: Int): Int {
        val minPos = part1Pos + STEAM_BOOTSTRAP_PART1.size
        val maxPos = minOf(part1Pos + 32, bytes.size - STEAM_BOOTSTRAP_PART2.size)
        var offset = minPos
        while (offset <= maxPos) {
            if (matchesAt(bytes, offset, STEAM_BOOTSTRAP_PART2)) return offset
            offset += 4
        }
        return -1
    }

    @JvmStatic
    fun relocateGlibcBox64(rootDir: File) {
        val replacement = replacementImageFsPrefix(rootDir) ?: return
        val replacementBytes = replacement.toByteArray(Charsets.UTF_8)
        var patched = 0
        for (relPath in GLIBC_BOX64_REL_PATHS) {
            val binFile = File(rootDir, relPath)
            if (!isRegularNonSymlinkFile(binFile)) continue
            if (relocateBinaryOrTextFile(binFile, replacement, replacementBytes)) {
                patched++
            }
        }
        val stamp = File(rootDir, BOX64_STAMP_REL_PATH)
        writeStamp(stamp, box64StampValue(rootDir, replacement))
        if (patched > 0) {
            Timber.i("Relocated %d GLIBC box64 binary(ies) to %s", patched, replacement)
        }
    }

    @JvmStatic
    @Synchronized
    fun ensureGlibcBox64Relocated(rootDir: File) {
        val replacement = replacementImageFsPrefix(rootDir) ?: return
        val expectedStamp = box64StampValue(rootDir, replacement)
        val stamp = File(rootDir, BOX64_STAMP_REL_PATH)
        if (readStamp(stamp) == expectedStamp) return
        relocateGlibcBox64(rootDir)
    }

    @JvmStatic
    @Synchronized
    fun relocateGlibcImageFs(rootDir: File, packageName: String) {
        relocateRedirectLibs(rootDir, packageName)
        relocateFontsConf(rootDir)

        val replacement = replacementImageFsPrefix(rootDir)
        if (replacement == null) {
            if (packageName != UPSTREAM_PACKAGE) {
                Timber.w(
                    "Skipping GLIBC imagefs relocation: %s exceeds %d-byte upstream prefix",
                    rootDir.absolutePath,
                    UPSTREAM_IMAGEFS_PREFIX_BYTES.size,
                )
            }
            return
        }

        val replacementBytes = replacement.toByteArray(Charsets.UTF_8)
        var patchedFiles = 0
        var failedFiles = 0
        for (subDirName in GLIBC_SUBDIRS) {
            val subDir = File(rootDir, subDirName)
            if (!subDir.isDirectory || Files.isSymbolicLink(subDir.toPath())) continue
            val (patched, failed) = relocateTree(subDir, replacement, replacementBytes)
            patchedFiles += patched
            failedFiles += failed
        }

        if (failedFiles == 0) {
            val stamp = File(rootDir, GLIBC_STAMP_REL_PATH)
            writeStamp(stamp, "$replacement|$packageName")
            writeStamp(File(rootDir, BOX64_STAMP_REL_PATH), box64StampValue(rootDir, replacement))
        }
        if (patchedFiles > 0) {
            Timber.i("Relocated %d GLIBC imagefs file(s) to %s", patchedFiles, replacement)
        }
    }

    @JvmStatic
    @Synchronized
    fun ensureGlibcImageFsRelocated(rootDir: File, packageName: String) {
        val replacement = replacementImageFsPrefix(rootDir)
        if (replacement == null) {
            if (packageName != UPSTREAM_PACKAGE) {
                Timber.w(
                    "Skipping GLIBC imagefs relocation check: %s exceeds %d-byte upstream prefix",
                    rootDir.absolutePath,
                    UPSTREAM_IMAGEFS_PREFIX_BYTES.size,
                )
            }
            return
        }
        val expectedStamp = "$replacement|$packageName"
        val stamp = File(rootDir, GLIBC_STAMP_REL_PATH)
        if (readStamp(stamp) == expectedStamp) {
            ensureGlibcBox64Relocated(rootDir)
            return
        }
        relocateGlibcImageFs(rootDir, packageName)
    }

    private fun box64StampValue(rootDir: File, replacement: String): String {
        val meta = GLIBC_BOX64_REL_PATHS.joinToString(";") { rel ->
            val f = File(rootDir, rel)
            if (isRegularNonSymlinkFile(f)) "$rel:${f.length()}:${f.lastModified()}" else "$rel:missing"
        }
        return "$replacement|$meta"
    }

    private fun relocateTree(dir: File, replacement: String, replacementBytes: ByteArray): Pair<Int, Int> {
        var patched = 0
        var failed = 0
        val children = dir.listFiles() ?: return 0 to 0
        for (entry in children) {
            if (Files.isSymbolicLink(entry.toPath())) continue
            if (entry.isDirectory) {
                val (subPatched, subFailed) = relocateTree(entry, replacement, replacementBytes)
                patched += subPatched
                failed += subFailed
            } else if (entry.isFile) {
                try {
                    if (relocateBinaryOrTextFile(entry, replacement, replacementBytes)) {
                        patched++
                    }
                } catch (e: Exception) {
                    failed++
                    Timber.e(e, "Failed to relocate %s", entry.absolutePath)
                }
            }
        }
        return patched to failed
    }

    internal fun relocateBinaryOrTextFile(file: File, replacement: String, replacementBytes: ByteArray): Boolean {
        val bytes = file.readBytes()
        if (indexOf(bytes, UPSTREAM_IMAGEFS_PREFIX_BYTES, 0) < 0) return false

        if (isElf(bytes)) {
            var replacements = 0
            replacements += replaceElfInterpInPlace(bytes, UPSTREAM_IMAGEFS_PREFIX_BYTES, replacementBytes)
            replacements += replacePrefixInCStringsInPlace(bytes, UPSTREAM_IMAGEFS_PREFIX_BYTES, replacementBytes)
            if (replacements > 0) {
                writeAtomically(file, bytes)
                return true
            }
            return false
        }

        // Non-ELF files without NUL bytes are scripts, linker scripts, pkg-config, or config files.
        // Skip binary archives (such as static `.a` ar archives) that contain NUL bytes.
        if (bytes.any { it == 0.toByte() }) return false
        val originalText = bytes.toString(Charsets.UTF_8)
        val updatedText = originalText.replace(UPSTREAM_IMAGEFS_PREFIX, replacement)
        if (updatedText == originalText) return false
        writeAtomically(file, updatedText.toByteArray(Charsets.UTF_8))
        return true
    }

    internal fun relocateTextFile(file: File, oldPrefixes: List<String>, newPrefix: String): Boolean {
        if (!isRegularNonSymlinkFile(file)) return false
        val original = file.readText(Charsets.UTF_8)
        var updated = original
        for (prefix in oldPrefixes) {
            if (prefix != newPrefix && updated.contains(prefix)) {
                updated = updated.replace(prefix, newPrefix)
            }
        }
        if (updated == original) return false
        writeAtomically(file, updated.toByteArray(Charsets.UTF_8))
        return true
    }

    internal fun isElf(bytes: ByteArray): Boolean =
        bytes.size >= 52 &&
            bytes[0] == 0x7f.toByte() &&
            bytes[1] == 'E'.code.toByte() &&
            bytes[2] == 'L'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()

    /**
     * Rewrites the ELF `PT_INTERP` path in place without requiring a preceding NUL byte, because
     * linkers may place `.interp` immediately after a non-zero byte in the previous header/section.
     */
    internal fun replaceElfInterpInPlace(
        bytes: ByteArray,
        oldPrefix: ByteArray,
        newPrefix: ByteArray,
    ): Int {
        require(newPrefix.size <= oldPrefix.size)
        if (!isElf(bytes) || bytes[5] != ELF_DATA_LSB) return 0
        val elfClass = bytes[4]
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val phOff: Long
        val phEntSize: Int
        val phNum: Int
        when (elfClass) {
            ELF_CLASS_64 -> {
                if (bytes.size < 64) return 0
                phOff = buf.getLong(32)
                phEntSize = buf.getShort(54).toInt() and 0xffff
                phNum = buf.getShort(56).toInt() and 0xffff
                if (phEntSize < 56) return 0
            }
            ELF_CLASS_32 -> {
                phOff = buf.getInt(28).toLong() and 0xffffffffL
                phEntSize = buf.getShort(42).toInt() and 0xffff
                phNum = buf.getShort(44).toInt() and 0xffff
                if (phEntSize < 32) return 0
            }
            else -> return 0
        }
        if (phOff < 0 || phOff > bytes.size.toLong()) return 0

        var count = 0
        for (i in 0 until phNum) {
            val entryOffLong = phOff + i.toLong() * phEntSize.toLong()
            if (entryOffLong < 0 || entryOffLong + phEntSize > bytes.size.toLong()) break
            val entryOff = entryOffLong.toInt()
            val pType = buf.getInt(entryOff)
            if (pType != ELF_PT_INTERP) continue

            val pOffset: Long
            val pFilesz: Long
            if (elfClass == ELF_CLASS_64) {
                pOffset = buf.getLong(entryOff + 8)
                pFilesz = buf.getLong(entryOff + 32)
            } else {
                pOffset = buf.getInt(entryOff + 4).toLong() and 0xffffffffL
                pFilesz = buf.getInt(entryOff + 16).toLong() and 0xffffffffL
            }
            if (pOffset < 0 || pFilesz <= 0 || pOffset + pFilesz > bytes.size.toLong()) continue
            val start = pOffset.toInt()
            val limit = (pOffset + pFilesz).toInt()
            if (start + oldPrefix.size >= limit) continue
            if (!matchesAt(bytes, start, oldPrefix)) continue
            val afterPrefix = start + oldPrefix.size
            if (bytes[afterPrefix] != 0.toByte() && bytes[afterPrefix] != '/'.code.toByte()) continue
            var end = afterPrefix
            while (end < limit && bytes[end] != 0.toByte()) end++
            if (end >= limit) continue
            val suffixLen = end - afterPrefix
            System.arraycopy(newPrefix, 0, bytes, start, newPrefix.size)
            System.arraycopy(bytes, afterPrefix, bytes, start + newPrefix.size, suffixLen)
            bytes.fill(0, start + newPrefix.size + suffixLen, end)
            count++
        }
        return count
    }

    internal fun replaceExactCStringInPlace(
        bytes: ByteArray,
        oldValue: ByteArray,
        newValue: ByteArray,
    ): Int {
        require(newValue.size <= oldValue.size)
        var count = 0
        var searchFrom = 0
        val limit = bytes.size - oldValue.size - 1
        while (searchFrom <= limit) {
            val pos = indexOf(bytes, oldValue, searchFrom)
            if (pos < 0) break
            val after = pos + oldValue.size
            val startsCString = pos == 0 || bytes[pos - 1] == 0.toByte()
            val endsCString = after < bytes.size && bytes[after] == 0.toByte()
            if (!startsCString || !endsCString) {
                searchFrom = pos + 1
                continue
            }
            System.arraycopy(newValue, 0, bytes, pos, newValue.size)
            bytes.fill(0, pos + newValue.size, after)
            count++
            searchFrom = after + 1
        }
        return count
    }

    /**
     * Rewrites all valid occurrences of [oldPrefix] inside NUL-terminated C-strings (including
     * `KEY=/path`, `PATH1:PATH2`, and standalone `/path/...` literals), shifting tail bytes left
     * and NUL-padding the freed bytes up to the original NUL terminator.
     */
    internal fun replacePrefixInCStringsInPlace(
        bytes: ByteArray,
        oldPrefix: ByteArray,
        newPrefix: ByteArray,
    ): Int {
        require(newPrefix.size <= oldPrefix.size)
        var count = 0
        var searchFrom = 0
        val limit = bytes.size - oldPrefix.size
        while (searchFrom <= limit) {
            val pos = indexOf(bytes, oldPrefix, searchFrom)
            if (pos < 0) break
            val afterPrefix = pos + oldPrefix.size
            if (!isValidLeftBoundary(bytes, pos) || !isValidRightBoundary(bytes, afterPrefix)) {
                searchFrom = pos + 1
                continue
            }
            var end = afterPrefix
            while (end < bytes.size && bytes[end] != 0.toByte()) end++
            if (end >= bytes.size) break

            var readPos = pos
            var writePos = pos
            var prevOriginalByte: Byte = if (pos == 0) 0 else bytes[pos - 1]
            var replacedInString = 0
            while (readPos < end) {
                if (readPos + oldPrefix.size <= end &&
                    matchesAt(bytes, readPos, oldPrefix) &&
                    isLeftBoundaryByte(prevOriginalByte) &&
                    isValidRightBoundary(bytes, readPos + oldPrefix.size)
                ) {
                    System.arraycopy(newPrefix, 0, bytes, writePos, newPrefix.size)
                    writePos += newPrefix.size
                    prevOriginalByte = oldPrefix[oldPrefix.size - 1]
                    readPos += oldPrefix.size
                    replacedInString++
                } else {
                    val b = bytes[readPos++]
                    bytes[writePos++] = b
                    prevOriginalByte = b
                }
            }
            if (replacedInString > 0) {
                bytes.fill(0, writePos, end)
                count += replacedInString
            }
            searchFrom = end + 1
        }
        return count
    }

    private fun isValidLeftBoundary(bytes: ByteArray, pos: Int): Boolean =
        pos == 0 || isLeftBoundaryByte(bytes[pos - 1])

    private fun isLeftBoundaryByte(b: Byte): Boolean =
        when (b.toInt() and 0xff) {
            0, '='.code, ':'.code, ' '.code, '\t'.code, '\n'.code, '\r'.code,
            '"'.code, '\''.code, '('.code, ';'.code, ','.code,
            -> true
            else -> false
        }

    private fun isValidRightBoundary(bytes: ByteArray, pos: Int): Boolean {
        if (pos >= bytes.size) return false
        return when (bytes[pos].toInt() and 0xff) {
            0, '/'.code, ':'.code, ' '.code, '\t'.code, '\n'.code, '\r'.code,
            '"'.code, '\''.code, ')'.code, ';'.code, ','.code,
            -> true
            else -> false
        }
    }

    private fun matchesAt(haystack: ByteArray, offset: Int, needle: ByteArray): Boolean {
        if (offset < 0 || offset + needle.size > haystack.size) return false
        for (i in needle.indices) {
            if (haystack[offset + i] != needle[i]) return false
        }
        return true
    }

    internal fun indexOf(haystack: ByteArray, needle: ByteArray, fromIndex: Int): Int {
        if (needle.isEmpty()) return fromIndex
        val first = needle[0]
        val max = haystack.size - needle.size
        var i = fromIndex
        while (i <= max) {
            if (haystack[i] != first) {
                i++
                continue
            }
            var j = 1
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }

    internal fun isRegularNonSymlinkFile(file: File): Boolean =
        file.isFile && !Files.isSymbolicLink(file.toPath())

    internal fun writeAtomically(target: File, bytes: ByteArray) {
        val wasExecutable = target.canExecute()
        val parent = target.parentFile ?: error("Missing parent directory for ${target.absolutePath}")
        val tmp = File(parent, "${target.name}.reloc")
        try {
            tmp.writeBytes(bytes)
            tmp.setReadable(true, false)
            if (wasExecutable) tmp.setExecutable(true, false)
            if (!tmp.renameTo(target)) {
                error("Failed to replace relocated ${target.absolutePath}")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    internal fun readStamp(stampFile: File): String? =
        runCatching { if (stampFile.isFile) stampFile.readText(Charsets.UTF_8).trim() else null }.getOrNull()

    internal fun writeStamp(stampFile: File, value: String) {
        runCatching {
            stampFile.parentFile?.mkdirs()
            stampFile.writeText(value, Charsets.UTF_8)
        }.onFailure {
            Timber.w(it, "Failed to write relocation stamp %s", stampFile.absolutePath)
        }
    }
}

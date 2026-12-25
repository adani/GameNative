package app.gamenative.display

import android.content.Context
import app.gamenative.service.SteamService
import app.gamenative.utils.AssetUtils
import com.winlator.core.TarCompressorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.nio.file.Files

/** Versioned gamescope payload (gamescope, XWayland, scaling clients), fetched on the first gamescope launch. */
object GamescopePayload {
    const val VERSION = "20261223.1"
    const val ARCHIVE = "gamescope-gamenative-$VERSION.tzst"
    private const val STAMP = ".payload.version"
    private const val PREFIX_STAMP = ".payload.prefix"
    private const val UPSTREAM_PREFIX = "/data/user/0/app.gamenative/files/gamescope"
    private val UPSTREAM_PREFIX_BYTES = UPSTREAM_PREFIX.toByteArray(Charsets.US_ASCII)

    fun directory(filesDir: File): File = GamescopeSettings.gamescopeDir(filesDir)

    fun isReady(filesDir: File): Boolean {
        val dir = directory(filesDir)
        return File(dir, "bin").isDirectory &&
            runCatching { File(dir, STAMP).readText().trim() }.getOrNull() == VERSION
    }

    suspend fun ensure(context: Context, onProgress: (Float) -> Unit = {}): File = withContext(Dispatchers.IO) {
        val filesDir = context.filesDir
        if (isReady(filesDir)) {
            val dir = directory(filesDir)
            relocatePrefix(dir, dir)
            return@withContext dir
        }
        val archive = File(filesDir, ARCHIVE)
        if (!archive.isFile || archive.length() == 0L) {
            archive.delete()
            // A payload shipped inside the APK wins over the download: it is the
            // build that was exercised with this app, and it needs no network.
            // Only when the asset is absent does the published archive get
            // fetched.
            if (copyFromAssets(context, archive)) {
                onProgress(1.0f)
            } else {
                try {
                    SteamService.fetchFileWithFallback(ARCHIVE, archive, context, onProgress)
                } catch (e: Exception) {
                    archive.delete()
                    throw e
                }
            }
        }
        install(archive, filesDir)
    }

    /** Whether this APK carries the payload, and if so, copy it out to [dest]. */
    private fun copyFromAssets(context: Context, dest: File): Boolean {
        val assets = context.assets
        val present = runCatching { assets.open(ARCHIVE).close() }.isSuccess
        if (!present) return false
        return runCatching {
            assets.open(ARCHIVE).use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
        }
            .onFailure {
                Timber.w(it, "Failed to copy $ARCHIVE from assets")
                dest.delete()
            }
            .isSuccess
    }

    @Synchronized
    internal fun install(archive: File, filesDir: File): File {
        val target = directory(filesDir)
        if (isReady(filesDir)) {
            relocatePrefix(target, target)
            return target
        }
        val tempDir = File(target.parentFile, "${target.name}.tmp")
        AssetUtils.deleteTree(tempDir)
        tempDir.mkdirs()
        if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, archive, tempDir)) {
            AssetUtils.deleteTree(tempDir)
            archive.delete()
            error("Failed to extract $ARCHIVE")
        }
        relocatePrefix(tempDir, target)
        File(tempDir, STAMP).writeText(VERSION)
        AssetUtils.deleteTree(target)
        if (!tempDir.renameTo(target)) {
            AssetUtils.deleteTree(tempDir)
            error("Failed to promote $ARCHIVE")
        }
        archive.delete()
        Timber.i("Gamescope payload $VERSION ready at ${target.absolutePath}")
        return target
    }

    internal fun replacementPrefix(targetPath: String): String? {
        val normalized = targetPath.trimEnd('/')
        if (normalized == UPSTREAM_PREFIX) return null
        if (normalized.toByteArray(Charsets.UTF_8).size <= UPSTREAM_PREFIX_BYTES.size) {
            return normalized
        }
        if (normalized.startsWith("/data/user/0/")) {
            val alias = "/data/data/" + normalized.removePrefix("/data/user/0/")
            if (alias.toByteArray(Charsets.UTF_8).size <= UPSTREAM_PREFIX_BYTES.size) {
                return alias
            }
        }
        return null
    }

    /**
     * Upstream Xwayland and xkbcomp embed `/data/user/0/app.gamenative/files/gamescope` in `.rodata`.
     * Rewrite those NUL-terminated strings in place with NUL padding so side-by-side package IDs
     * such as `app.vibegn` can execute xkbcomp and compile keymaps inside their own app sandbox.
     */
    @Synchronized
    internal fun relocatePrefix(payloadDir: File, targetDir: File) {
        val normalized = targetDir.absolutePath.trimEnd('/')
        if (normalized == UPSTREAM_PREFIX) return
        val replacement = replacementPrefix(normalized)
        if (replacement == null) {
            Timber.w(
                "Skipping gamescope prefix relocation: %s exceeds %d-byte upstream prefix",
                normalized,
                UPSTREAM_PREFIX_BYTES.size,
            )
            return
        }
        val stampFile = File(payloadDir, PREFIX_STAMP)
        if (runCatching { stampFile.readText().trim() }.getOrNull() == replacement) return

        val binDir = File(payloadDir, "bin")
        val replacementBytes = replacement.toByteArray(Charsets.UTF_8)
        var patchedFiles = 0
        var patchedStrings = 0
        binDir.listFiles()?.forEach { file ->
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) return@forEach
            val bytes = file.readBytes()
            val replacements = replacePrefixInPlace(bytes, UPSTREAM_PREFIX_BYTES, replacementBytes)
            if (replacements > 0) {
                val tmp = File(binDir, "${file.name}.reloc")
                try {
                    tmp.writeBytes(bytes)
                    tmp.setExecutable(true, false)
                    if (!tmp.renameTo(file)) {
                        error("Failed to replace relocated ${file.name}")
                    }
                } catch (e: Exception) {
                    tmp.delete()
                    throw e
                }
                patchedFiles++
                patchedStrings += replacements
            }
        }
        stampFile.writeText(replacement)
        if (patchedFiles > 0) {
            Timber.i(
                "Relocated %d hardcoded prefix string(s) across %d gamescope binary(ies) to %s",
                patchedStrings,
                patchedFiles,
                replacement,
            )
        }
    }

    private fun replacePrefixInPlace(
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
            val startsCString = pos == 0 || bytes[pos - 1] == 0.toByte()
            val validBoundary = afterPrefix < bytes.size &&
                (bytes[afterPrefix] == 0.toByte() || bytes[afterPrefix] == '/'.code.toByte())
            if (!startsCString || !validBoundary) {
                searchFrom = pos + 1
                continue
            }
            var end = afterPrefix
            while (end < bytes.size && bytes[end] != 0.toByte()) end++
            if (end >= bytes.size) break
            val suffixLen = end - afterPrefix
            System.arraycopy(newPrefix, 0, bytes, pos, newPrefix.size)
            System.arraycopy(bytes, afterPrefix, bytes, pos + newPrefix.size, suffixLen)
            bytes.fill(0, pos + newPrefix.size + suffixLen, end)
            count++
            searchFrom = end + 1
        }
        return count
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, fromIndex: Int): Int {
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
}

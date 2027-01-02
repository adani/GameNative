package app.gamenative.ui.screen.support

import android.content.Context
import app.gamenative.api.AiAgentModels
import app.gamenative.data.GameSource
import app.gamenative.service.amazon.AmazonManifest
import app.gamenative.service.gog.GOGManifestUtils
import app.gamenative.utils.DepotManifestFiles
import `in`.dragonbra.javasteam.enums.EDepotFileFlag
import `in`.dragonbra.javasteam.types.DepotManifest
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

object GameInventoryCollector {

    const val MAX_INVENTORY_FILES = 25_000
    const val MAX_SCAN_DEPTH = 6
    const val MAX_PATH_LENGTH = 512

    const val SOURCE_STEAM_MANIFEST = "steam_manifest"
    const val SOURCE_GOG_MANIFEST = "gog_manifest"
    const val SOURCE_AMAZON_MANIFEST = "amazon_manifest"
    const val SOURCE_INSTALL_DIR_SCAN = "install_dir_scan"

    private const val CACHE_DIR_NAME = "ai_help_game_files"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val DEPOT_DOWNLOADER_DIR = ".DepotDownloader"

    private val FORBIDDEN_HOST_PREFIXES = listOf(
        "/storage/",
        "/data/",
        "/sdcard/",
        "/mnt/",
        "/proc/",
        "/sys/",
        "/vendor/",
        "/system/",
        "/etc/",
        "/dev/",
        "/tmp/",
        "/home/",
        "/var/",
        "/usr/",
    )

    private data class CacheEntry(
        val file: File,
        val writtenAtMs: Long,
        val dirLastModified: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    data class DepotSummary(
        val depotId: String,
        val manifestGid: String? = null,
        val fileCount: Int,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("depot_id", depotId)
            if (!manifestGid.isNullOrBlank()) put("manifest_gid", manifestGid)
            put("file_count", fileCount)
        }
    }

    data class FileEntry(
        val path: String,
        val size: Long? = null,
        val depotId: String? = null,
        val flags: Int? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("path", path)
            if (size != null && size >= 0L) put("size", size)
            if (!depotId.isNullOrBlank()) put("depot_id", depotId)
            if (flags != null && flags != 0) put("flags", flags)
        }
    }

    data class GameInventory(
        val source: String,
        val store: String,
        val appId: String,
        val buildId: String? = null,
        val branch: String? = null,
        val totalFiles: Int,
        val truncated: Boolean,
        val depots: List<DepotSummary> = emptyList(),
        val files: List<FileEntry>,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("source", source)
            put("store", store)
            put("app_id", appId)
            if (!buildId.isNullOrBlank()) put("build_id", buildId)
            if (!branch.isNullOrBlank()) put("branch", branch)
            put("total_files", totalFiles)
            put("truncated", truncated)
            if (depots.isNotEmpty()) {
                put("depots", JSONArray().apply { depots.forEach { put(it.toJson()) } })
            }
            put("files", JSONArray().apply { files.forEach { put(it.toJson()) } })
        }
    }

    fun sanitizeRelativePath(raw: String): String? {
        if (raw.isBlank()) return null
        if (raw.any { it.code < 0x20 || it.code == 0x7f }) return null
        val normalized = raw.trim().replace('\\', '/')
        if (normalized.isEmpty()) return null
        if (normalized.length >= 2 && normalized[0].isLetter() && normalized[1] == ':') return null
        val lower = normalized.lowercase(Locale.ROOT)
        if (FORBIDDEN_HOST_PREFIXES.any { lower.startsWith(it) }) return null
        val stripped = normalized.trimStart('/')
        if (stripped.isEmpty() || stripped.length > MAX_PATH_LENGTH) return null
        val segments = stripped.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        val first = segments.first()
        if (first.equals(SupportGameFiles.PATCH_DIR, ignoreCase = true) ||
            first.equals(DEPOT_DOWNLOADER_DIR, ignoreCase = true)
        ) {
            return null
        }
        return stripped
    }

    fun collectFromSteamManifests(
        installDir: File,
        appId: String,
        buildId: String? = null,
        branch: String? = null,
        maxFiles: Int = MAX_INVENTORY_FILES,
    ): GameInventory? {
        if (!installDir.isDirectory) return null
        val manifests = runCatching { DepotManifestFiles.installedManifests(installDir.absolutePath) }
            .getOrDefault(emptyMap())
        if (manifests.isEmpty()) return null

        val files = ArrayList<FileEntry>()
        val depots = ArrayList<DepotSummary>()
        var totalFiles = 0
        var truncated = false

        manifests.entries.sortedBy { it.key }.forEach { (depotId, gid) ->
            val manifestFile = DepotManifestFiles.manifestFile(installDir.absolutePath, depotId, gid.toLong())
            if (!manifestFile.isFile) return@forEach
            val manifest = runCatching { DepotManifest.loadFromFile(manifestFile.absolutePath) }.getOrNull()
                ?: return@forEach
            if (manifest.filenamesEncrypted) return@forEach
            var depotCount = 0
            for (fileData in manifest.files.orEmpty()) {
                val flags = fileData.flags
                if (flags != null && EDepotFileFlag.Directory in flags) continue
                val cleanPath = sanitizeRelativePath(fileData.fileName) ?: continue
                totalFiles++
                depotCount++
                if (files.size < maxFiles) {
                    val flagCode = flags?.let { EDepotFileFlag.code(it) }?.takeIf { it != 0 }
                    files.add(
                        FileEntry(
                            path = cleanPath,
                            size = fileData.totalSize.takeIf { it >= 0L },
                            depotId = depotId.toString(),
                            flags = flagCode,
                        ),
                    )
                } else {
                    truncated = true
                }
            }
            if (depotCount > 0) {
                depots.add(
                    DepotSummary(
                        depotId = depotId.toString(),
                        manifestGid = gid.toString(),
                        fileCount = depotCount,
                    ),
                )
            }
        }

        if (files.isEmpty()) return null
        return GameInventory(
            source = SOURCE_STEAM_MANIFEST,
            store = "steam",
            appId = appId,
            buildId = buildId?.trim()?.takeIf { it.isNotEmpty() },
            branch = branch?.trim()?.takeIf { it.isNotEmpty() },
            totalFiles = totalFiles,
            truncated = truncated,
            depots = depots,
            files = files,
        )
    }

    fun collectFromGogFiles(
        installDir: File,
        appId: String,
        buildId: String? = null,
        branch: String? = null,
        maxFiles: Int = MAX_INVENTORY_FILES,
    ): GameInventory? {
        if (!installDir.isDirectory) return null
        val listFile = File(installDir, GOGManifestUtils.FILE_LIST_FILE_NAME)
        if (!listFile.isFile) return null
        val root = runCatching { JSONObject(listFile.readText()) }.getOrNull() ?: return null
        val array = root.optJSONArray("files") ?: return null
        val effectiveBuildId = buildId?.trim()?.takeIf { it.isNotEmpty() }
            ?: root.optString(GOGManifestUtils.KEY_BUILD_ID, "").trim().takeIf { it.isNotEmpty() }

        val files = ArrayList<FileEntry>()
        val seen = HashSet<String>()
        var totalFiles = 0
        var truncated = false
        for (i in 0 until array.length()) {
            val cleanPath = sanitizeRelativePath(array.optString(i, "")) ?: continue
            if (!seen.add(cleanPath.lowercase(Locale.ROOT))) continue
            totalFiles++
            if (files.size < maxFiles) {
                files.add(FileEntry(path = cleanPath))
            } else {
                truncated = true
            }
        }
        if (files.isEmpty()) return null
        return GameInventory(
            source = SOURCE_GOG_MANIFEST,
            store = "gog",
            appId = appId,
            buildId = effectiveBuildId,
            branch = branch?.trim()?.takeIf { it.isNotEmpty() },
            totalFiles = totalFiles,
            truncated = truncated,
            files = files,
        )
    }

    fun collectFromAmazonManifest(
        context: Context,
        productId: String,
        appId: String = productId,
        buildId: String? = null,
        branch: String? = null,
        maxFiles: Int = MAX_INVENTORY_FILES,
    ): GameInventory? {
        val cleanProductId = productId.trim().takeIf { it.isNotEmpty() } ?: return null
        val manifestFile = File(context.filesDir, "manifests/amazon/$cleanProductId.proto")
        return collectFromAmazonManifestFile(manifestFile, appId, buildId, branch, maxFiles)
    }

    fun collectFromAmazonManifestFile(
        manifestFile: File,
        appId: String,
        buildId: String? = null,
        branch: String? = null,
        maxFiles: Int = MAX_INVENTORY_FILES,
    ): GameInventory? {
        if (!manifestFile.isFile) return null
        val parsed = runCatching { AmazonManifest.parse(manifestFile.readBytes()) }.getOrNull() ?: return null
        val files = ArrayList<FileEntry>()
        var totalFiles = 0
        var truncated = false
        for (mf in parsed.allFiles) {
            val cleanPath = sanitizeRelativePath(mf.unixPath) ?: continue
            totalFiles++
            if (files.size < maxFiles) {
                files.add(FileEntry(path = cleanPath, size = mf.size.takeIf { it >= 0L }))
            } else {
                truncated = true
            }
        }
        if (files.isEmpty()) return null
        return GameInventory(
            source = SOURCE_AMAZON_MANIFEST,
            store = "amazon",
            appId = appId,
            buildId = buildId?.trim()?.takeIf { it.isNotEmpty() },
            branch = branch?.trim()?.takeIf { it.isNotEmpty() },
            totalFiles = totalFiles,
            truncated = truncated,
            files = files,
        )
    }

    fun scanInstallDirectory(
        installDir: File,
        store: String,
        appId: String,
        buildId: String? = null,
        branch: String? = null,
        maxFiles: Int = MAX_INVENTORY_FILES,
        maxDepth: Int = MAX_SCAN_DEPTH,
    ): GameInventory? {
        if (!installDir.isDirectory) return null
        val files = ArrayList<FileEntry>()
        var totalFiles = 0
        var truncated = false
        var level = listOf(installDir to "")

        for (depth in 1..maxDepth.coerceAtLeast(1)) {
            if (level.isEmpty() || truncated) break
            val next = ArrayList<Pair<File, String>>()
            for ((dir, prefix) in level) {
                val children = dir.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) } ?: continue
                for (child in children) {
                    val path = child.toPath()
                    if (Files.isSymbolicLink(path)) continue
                    val name = child.name
                    if (name.equals(SupportGameFiles.PATCH_DIR, ignoreCase = true) ||
                        name.equals(DEPOT_DOWNLOADER_DIR, ignoreCase = true)
                    ) {
                        continue
                    }
                    val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (child.isDirectory) {
                        if (depth < maxDepth) next.add(child to rel)
                    } else if (child.isFile) {
                        val cleanPath = sanitizeRelativePath(rel) ?: continue
                        totalFiles++
                        if (files.size < maxFiles) {
                            files.add(FileEntry(path = cleanPath, size = child.length().takeIf { it >= 0L }))
                        } else {
                            truncated = true
                            break
                        }
                    }
                }
                if (truncated) break
            }
            level = next
        }

        if (files.isEmpty()) return null
        return GameInventory(
            source = SOURCE_INSTALL_DIR_SCAN,
            store = store,
            appId = appId,
            buildId = buildId?.trim()?.takeIf { it.isNotEmpty() },
            branch = branch?.trim()?.takeIf { it.isNotEmpty() },
            totalFiles = totalFiles,
            truncated = truncated,
            files = files,
        )
    }

    fun writeGzipInventory(inventory: GameInventory, outputFile: File): File {
        val parent = outputFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val temp = File(parent, ".${outputFile.name}.${System.nanoTime()}.tmp")
        try {
            val bytes = inventory.toJson().toString().toByteArray(StandardCharsets.UTF_8)
            GZIPOutputStream(temp.outputStream().buffered()).use { gz ->
                gz.write(bytes)
            }
            try {
                Files.move(
                    temp.toPath(),
                    outputFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
        return outputFile
    }

    fun collectGzipFile(
        context: Context,
        appId: String?,
        gameInfo: AiAgentModels.GameInfo,
    ): File? {
        val cleanAppId = appId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val source = GameSource.fromContainerId(cleanAppId) ?: return null
        val store = gameInfo.store?.trim()?.takeIf { it.isNotEmpty() } ?: AiContextCollector.storeNameOf(source)
        val inventoryAppId = gameInfo.storeAppId?.trim()?.takeIf { it.isNotEmpty() } ?: cleanAppId
        val installDir = runCatching { SupportGameFiles.installRoot(context, cleanAppId) }.getOrNull()
        val dirMtime = installDir?.lastModified() ?: 0L
        val cacheKey = "$cleanAppId|${installDir?.absolutePath.orEmpty()}|${gameInfo.buildId.orEmpty()}|${gameInfo.branch.orEmpty()}"
        val now = System.currentTimeMillis()
        cache[cacheKey]?.let { hit ->
            if (now - hit.writtenAtMs < CACHE_TTL_MS &&
                hit.dirLastModified == dirMtime &&
                hit.file.isFile &&
                hit.file.length() > 0L
            ) {
                return hit.file
            }
        }

        val inventory = when (source) {
            GameSource.STEAM -> installDir?.let { dir ->
                collectFromSteamManifests(dir, inventoryAppId, gameInfo.buildId, gameInfo.branch)
                    ?: scanInstallDirectory(dir, store, inventoryAppId, gameInfo.buildId, gameInfo.branch)
            }
            GameSource.GOG -> installDir?.let { dir ->
                collectFromGogFiles(dir, inventoryAppId, gameInfo.buildId, gameInfo.branch)
                    ?: scanInstallDirectory(dir, store, inventoryAppId, gameInfo.buildId, gameInfo.branch)
            }
            GameSource.AMAZON -> {
                val productId = gameInfo.storeAppId?.trim()?.takeIf { it.isNotEmpty() }
                productId?.let { collectFromAmazonManifest(context, it, inventoryAppId, gameInfo.buildId, gameInfo.branch) }
                    ?: installDir?.let { dir ->
                        scanInstallDirectory(dir, store, inventoryAppId, gameInfo.buildId, gameInfo.branch)
                    }
            }
            GameSource.EPIC, GameSource.EA, GameSource.UBISOFT, GameSource.CUSTOM_GAME -> installDir?.let { dir ->
                scanInstallDirectory(dir, store, inventoryAppId, gameInfo.buildId, gameInfo.branch)
            }
        } ?: return null

        val safeName = cleanAppId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outFile = File(File(context.cacheDir, CACHE_DIR_NAME), "$safeName.json.gz")
        val written = runCatching { writeGzipInventory(inventory, outFile) }.getOrNull() ?: return null
        cache[cacheKey] = CacheEntry(written, now, dirMtime)
        return written
    }

    internal fun clearCacheForTest() {
        cache.clear()
    }
}

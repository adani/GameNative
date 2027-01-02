package app.gamenative.utils

import android.content.Context
import app.gamenative.data.GameSource
import app.gamenative.filedetect.Detection
import app.gamenative.filedetect.FileDetectionRules
import app.gamenative.filedetect.FileDetector
import app.gamenative.filedetect.GameFileDetection
import java.io.File
import java.nio.file.Files
import java.util.Locale

object LocalGameSignalDetector {
    private const val MAX_WALK_DEPTH = 6
    private const val MAX_WALK_FILES = 8_000

    private val DX12_IMPORT_DLLS = setOf("d3d12.dll", "d3d12core.dll")
    private val DX12_PATH_DLLS = setOf("d3d12.dll", "d3d12core.dll", "dstorage.dll", "dstoragecore.dll")
    private val DX11_DLLS = setOf("d3d11.dll", "d3d10.dll", "d3d10_1.dll")
    private val DX8_DLLS = setOf("d3d8.dll", "ddraw.dll")

    fun detectFromPathsAndImports(
        gameSource: GameSource,
        relativePaths: Collection<String>,
        importedDlls: Set<String> = emptySet(),
        detection: Detection? = null,
        redistComponents: Set<String> = emptySet(),
        exeBitness: Int? = null,
        isVrGame: Boolean = false,
    ): LocalGameSignals {
        val normalizedImports = importedDlls.mapTo(LinkedHashSet()) { fileNameLower(it) }
        val normalizedPathNames = relativePaths.mapTo(LinkedHashSet()) { fileNameLower(it) }

        val directXMajor = inferDirectXMajor(normalizedImports, normalizedPathNames)

        val engines = detection?.engines.orEmpty()
            .map { normalizeDetectionName(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        val sdks = detection?.sdks.orEmpty()
            .map { normalizeDetectionName(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        val antiCheats = detection?.antiCheat.orEmpty()
            .map { normalizeDetectionName(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        val normalizedRedists = redistComponents
            .map { it.lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

        return LocalGameSignals(
            gameSource = gameSource,
            directXMajor = directXMajor,
            engines = engines,
            sdks = sdks,
            antiCheats = antiCheats,
            exeBitness = exeBitness,
            redistComponents = normalizedRedists,
            isVrGame = isVrGame,
        )
    }

    fun detect(
        context: Context,
        gameDir: File?,
        gameSource: GameSource,
        executablePath: String? = null,
        isVrGame: Boolean = false,
    ): LocalGameSignals {
        if (gameDir == null || !gameDir.isDirectory) {
            return LocalGameSignals(gameSource = gameSource, isVrGame = isVrGame)
        }

        val relativePaths = walkRelativePaths(gameDir)
        val detection = runCatching {
            FileDetector(FileDetectionRules.ruleSet(context)).detect(relativePaths)
        }.getOrNull()
        val redistComponents = runCatching {
            CustomGameRedist.resolve(gameDir).components
        }.getOrDefault(emptySet())

        val candidateExe = resolveCandidateExecutable(gameDir, executablePath)
        val importedDlls = candidateExe?.let { PeVersionReader.readImportedDlls(it) }.orEmpty()
        val exeBitness = candidateExe?.let { runCatching { GameFileDetection.exeBitness(it) }.getOrNull() }

        return detectFromPathsAndImports(
            gameSource = gameSource,
            relativePaths = relativePaths,
            importedDlls = importedDlls,
            detection = detection,
            redistComponents = redistComponents,
            exeBitness = exeBitness,
            isVrGame = isVrGame,
        )
    }

    private fun inferDirectXMajor(importedDlls: Set<String>, pathFileNames: Set<String>): Int? = when {
        importedDlls.any { it in DX12_IMPORT_DLLS } || pathFileNames.any { it in DX12_PATH_DLLS } -> 12
        importedDlls.any { it in DX11_DLLS } || pathFileNames.any { it in DX11_DLLS } -> 11
        "d3d9.dll" in importedDlls ||
            "d3d9.dll" in pathFileNames ||
            pathFileNames.any { it.startsWith("d3dx9_") && it.endsWith(".dll") } -> 9
        importedDlls.any { it in DX8_DLLS } || pathFileNames.any { it in DX8_DLLS } -> 8
        else -> null
    }

    private fun normalizeDetectionName(raw: String): String =
        raw.substringAfter('.').lowercase(Locale.ROOT)

    private fun fileNameLower(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)

    private fun walkRelativePaths(root: File): List<String> {
        val result = ArrayList<String>()

        fun visit(dir: File, prefix: String, depth: Int) {
            if (depth > MAX_WALK_DEPTH || result.size >= MAX_WALK_FILES) return
            val children = runCatching { dir.listFiles() }.getOrNull() ?: return
            for (child in children) {
                if (result.size >= MAX_WALK_FILES) return
                val isSymlink = runCatching { Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)
                if (isSymlink) continue
                val relPath = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) {
                    visit(child, relPath, depth + 1)
                } else if (child.isFile) {
                    result.add(relPath)
                }
            }
        }

        visit(root, "", 0)
        return result
    }

    private fun resolveCandidateExecutable(gameDir: File, executablePath: String?): File? {
        if (!executablePath.isNullOrBlank() && !ContainerUtils.isAbsoluteWindowsPath(executablePath)) {
            val explicit = File(gameDir, executablePath.replace('\\', File.separatorChar))
            if (explicit.isFile) return explicit
        }

        val unique = runCatching { CustomGameScanner.findUniqueExeRelativeToFolder(gameDir) }.getOrNull()
        if (!unique.isNullOrBlank()) {
            val file = File(gameDir, unique.replace('\\', File.separatorChar))
            if (file.isFile) return file
        }

        val topLevelExes = runCatching {
            gameDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".exe", ignoreCase = true) }
                ?.map { it.name }
                ?.sortedBy { it.lowercase(Locale.ROOT) }
                .orEmpty()
        }.getOrDefault(emptyList())

        val candidateName = ContainerUtils.filterExesForUnpacking(topLevelExes).firstOrNull() ?: return null
        return File(gameDir, candidateName).takeIf { it.isFile }
    }
}

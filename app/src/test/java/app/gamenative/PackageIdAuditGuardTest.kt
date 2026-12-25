package app.gamenative

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Structural guard preventing future upstream merges from re-introducing unhandled hardcoded
 * `app.gamenative` or `com.winlator*` sandbox paths, manifest authorities/actions, or prebuilt
 * native binaries that break side-by-side `app.vibegn` installs.
 */
class PackageIdAuditGuardTest {

    private val repoRoot: File by lazy {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        listOf(cwd, cwd.parentFile).firstOrNull { File(it, "app/src/main/AndroidManifest.xml").isFile }
            ?: error("Could not locate repository root from ${cwd.absolutePath}")
    }

    @Test
    fun sourceFilesDoNotIntroduceHardcodedUpstreamSandboxPaths() {
        val allowedRelPaths = setOf(
            "app/src/main/java/com/winlator/core/PackagePathRelocator.kt",
            "app/src/main/java/app/gamenative/display/GamescopePayload.kt",
            "app/src/main/java/app/gamenative/utils/launchdependencies/BionicSteamAssetsDependency.kt",
        )
        val forbiddenPathRegex = Regex("""/data/(?:data|user/0)/(?:app\.gamenative|com\.winlator(?:\.cmod)?)""")
        val forbiddenAuthorityOrActionRegex = Regex(""""app\.gamenative\.(?:fileprovider|LAUNCH_GAME)"""")
        val violations = mutableListOf<String>()

        File(repoRoot, "app/src/main/java").walkTopDown()
            .filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }
            .forEach { file ->
                val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
                if (relPath in allowedRelPaths) return@forEach
                file.readLines().forEachIndexed { idx, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                        return@forEachIndexed
                    }
                    val codePart = stripLineComment(line)
                    if (forbiddenPathRegex.containsMatchIn(codePart)) {
                        violations.add("$relPath:${idx + 1}: hardcoded sandbox path -> ${trimmed.take(120)}")
                    }
                    if (forbiddenAuthorityOrActionRegex.containsMatchIn(codePart)) {
                        violations.add("$relPath:${idx + 1}: hardcoded package authority/action -> ${trimmed.take(120)}")
                    }
                }
            }

        assertTrue(
            "Found unhandled hardcoded upstream package references. Use BuildConfig.APPLICATION_ID / context.filesDir " +
                "or handle relocation in PackagePathRelocator:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun manifestsAndXmlResourcesUseApplicationIdPlaceholder() {
        val targets = buildList {
            add(File(repoRoot, "app/src/main/AndroidManifest.xml"))
            add(File(repoRoot, "app/src/legacy/AndroidManifest.xml"))
            File(repoRoot, "app/src/main/res/xml").listFiles()
                ?.filter { it.isFile && it.name.endsWith(".xml") }
                ?.let { addAll(it) }
        }
        val violations = mutableListOf<String>()
        for (file in targets) {
            if (!file.isFile) continue
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val withoutComments = file.readText().replace(Regex("<!--[\\s\\S]*?-->"), "")
            withoutComments.lines().forEachIndexed { idx, line ->
                if (!line.contains("app.gamenative")) return@forEachIndexed
                // Server-registered Nexus OAuth redirect URI for client_id="gamenative".
                if (relPath == "app/src/main/AndroidManifest.xml" &&
                    line.trim() == """android:scheme="app.gamenative" />"""
                ) {
                    return@forEachIndexed
                }
                violations.add("$relPath:${idx + 1}: ${line.trim()}")
            }
        }

        assertTrue(
            "Found hardcoded app.gamenative in manifest or res/xml (use \${applicationId} instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun packagedJniLibsDoNotIntroduceUnhandledHardcodedPackageIds() {
        val auditedJniLibs = setOf(
            // Overridden via EVSHIM_BASE_PATH pinned in BionicProgramLauncherComponent.
            "libevshim.so",
            // Unmaintained XR flavor only (BuildConfig.XR_BUILD).
            "libkgslshim.so",
            // Relocated in-place by PackagePathRelocator.prepareSteamBootstrapBinary.
            "libsteambootstrap.so",
        )
        val fullNeedle = "app.gamenative".toByteArray(Charsets.US_ASCII)
        val splitNeedle = "app.game".toByteArray(Charsets.US_ASCII)
        val violations = mutableListOf<String>()

        File(repoRoot, "app/src/main/jniLibs/arm64-v8a").listFiles()
            ?.filter { it.isFile && it.name.endsWith(".so") }
            ?.sortedBy { it.name }
            ?.forEach { soFile ->
                if (soFile.name in auditedJniLibs) return@forEach
                val bytes = soFile.readBytes()
                if (containsBytes(bytes, fullNeedle) || containsBytes(bytes, splitNeedle)) {
                    violations.add("app/src/main/jniLibs/arm64-v8a/${soFile.name}")
                }
            }

        assertTrue(
            "Found new prebuilt jniLib containing hardcoded app.gamenative / app.game. Audit disassembly " +
                "and add relocation or override before allowlisting:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun stripLineComment(line: String): String {
        var inString = false
        var escaped = false
        for (i in 0 until line.length - 1) {
            val c = line[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\' && inString) {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString && c == '/' && line[i + 1] == '/') {
                return line.substring(0, i)
            }
        }
        return line
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        val max = haystack.size - needle.size
        var i = 0
        while (i <= max) {
            if (haystack[i] == needle[0]) {
                var j = 1
                while (j < needle.size && haystack[i + j] == needle[j]) j++
                if (j == needle.size) return true
            }
            i++
        }
        return false
    }
}

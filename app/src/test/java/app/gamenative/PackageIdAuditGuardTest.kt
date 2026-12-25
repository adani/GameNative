package app.gamenative

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
                val withoutComments = stripJavaKotlinComments(file.readText())
                withoutComments.lines().forEachIndexed { idx, line ->
                    if (forbiddenPathRegex.containsMatchIn(line)) {
                        violations.add("$relPath:${idx + 1}: hardcoded sandbox path -> ${line.trim().take(120)}")
                    }
                    if (forbiddenAuthorityOrActionRegex.containsMatchIn(line)) {
                        violations.add("$relPath:${idx + 1}: hardcoded package authority/action -> ${line.trim().take(120)}")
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
            "app/src/main/jniLibs/arm64-v8a/libevshim.so",
            "app/src/main/jniLibs/arm64-v8a/libkgslshim.so",
            "app/src/main/jniLibs/arm64-v8a/libsteambootstrap.so",
        )
        val jniLibDirs = listOf(
            File(repoRoot, "app/src/main/jniLibs/arm64-v8a"),
            File(repoRoot, "app/src/main/jniLibs/armeabi-v7a"),
            File(repoRoot, "app/src/legacy/jniLibs/arm64-v8a"),
            File(repoRoot, "app/src/legacy/jniLibs/armeabi-v7a"),
        )
        val fullNeedle = "app.gamenative".toByteArray(Charsets.US_ASCII)
        val splitNeedle = "app.game".toByteArray(Charsets.US_ASCII)
        val violations = mutableListOf<String>()

        for (dir in jniLibDirs) {
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".so") }
                ?.sortedBy { it.name }
                ?.forEach { soFile ->
                    val relPath = soFile.relativeTo(repoRoot).invariantSeparatorsPath
                    if (relPath in auditedJniLibs) return@forEach
                    val bytes = soFile.readBytes()
                    if (containsBytes(bytes, fullNeedle) || containsBytes(bytes, splitNeedle)) {
                        violations.add(relPath)
                    }
                }
        }

        assertTrue(
            "Found new prebuilt jniLib containing hardcoded app.gamenative / app.game. Audit disassembly " +
                "and add relocation or override before allowlisting:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun stripJavaKotlinComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inString = false
        var inChar = false
        var inLineComment = false
        var inBlockComment = false
        while (i < source.length) {
            val c = source[i]
            val next = if (i + 1 < source.length) source[i + 1] else '\u0000'
            when {
                inLineComment -> {
                    if (c == '\n') {
                        inLineComment = false
                        out.append(c)
                    }
                    i++
                }
                inBlockComment -> {
                    if (c == '*' && next == '/') {
                        inBlockComment = false
                        i += 2
                    } else {
                        if (c == '\n') out.append(c)
                        i++
                    }
                }
                inString -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < source.length) {
                        out.append(next)
                        i += 2
                    } else {
                        if (c == '"') inString = false
                        i++
                    }
                }
                inChar -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < source.length) {
                        out.append(next)
                        i += 2
                    } else {
                        if (c == '\'') inChar = false
                        i++
                    }
                }
                c == '/' && next == '/' -> {
                    inLineComment = true
                    i += 2
                }
                c == '/' && next == '*' -> {
                    inBlockComment = true
                    i += 2
                }
                c == '"' -> {
                    inString = true
                    out.append(c)
                    i++
                }
                c == '\'' -> {
                    inChar = true
                    out.append(c)
                    i++
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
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

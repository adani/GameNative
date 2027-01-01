package app.gamenative

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GradleBuildResilienceTest {

    private val repoRoot: File by lazy {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        listOf(cwd, cwd.parentFile).firstOrNull { File(it, "settings.gradle.kts").isFile }
            ?: error("Could not locate repository root from ${cwd.absolutePath}")
    }

    @Test
    fun settingsConfiguresGoogleMavenCentralMirrorBeforeMavenCentral() {
        val settingsText = File(repoRoot, "settings.gradle.kts").readText()
        val mirrorUrl = "https://maven-central.storage-download.googleapis.com/maven2"
        val pluginBlock = settingsText.substringAfter("pluginManagement {").substringBefore("dependencyResolutionManagement {")
        val depBlock = settingsText.substringAfter("dependencyResolutionManagement {")

        assertMirrorBeforeMavenCentral("pluginManagement", pluginBlock, mirrorUrl)
        assertMirrorBeforeMavenCentral("dependencyResolutionManagement", depBlock, mirrorUrl)
    }

    @Test
    fun robolectricDefaultsToGoogleMavenCentralMirror() {
        assertEquals(
            "https://maven-central.storage-download.googleapis.com/maven2",
            System.getProperty("robolectric.dependency.repo.url"),
        )
    }

    @Test
    fun stagedLegacyGradleHelperProvidesBoundedColdBuildStages() {
        val script = File(repoRoot, "tools/gradle-legacy.sh")
        assertTrue("Expected tools/gradle-legacy.sh to exist", script.isFile)
        assertTrue("Expected tools/gradle-legacy.sh to be executable", script.canExecute())

        val text = script.readText()
        for (stage in listOf("prepare", "compile", "test", "native", "apk")) {
            assertTrue(
                "Expected tools/gradle-legacy.sh to define '$stage' stage",
                Regex("""(?m)^\s*${stage}\)""").containsMatchIn(text),
            )
        }
    }

    private fun assertMirrorBeforeMavenCentral(blockName: String, block: String, mirrorUrl: String) {
        val mirrorIdx = block.indexOf(mirrorUrl)
        val centralIdx = block.indexOf("mavenCentral()")
        assertTrue("Expected $blockName in settings.gradle.kts to declare $mirrorUrl", mirrorIdx >= 0)
        assertTrue("Expected $blockName in settings.gradle.kts to keep mavenCentral() fallback", centralIdx >= 0)
        assertTrue(
            "Expected $mirrorUrl to appear before mavenCentral() in $blockName to avoid Maven Central HTTP 429 rate limits",
            mirrorIdx < centralIdx,
        )
    }
}

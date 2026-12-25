package app.gamenative.utils

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import com.winlator.container.Container
import com.winlator.contents.ContentsManager
import com.winlator.core.PackagePathRelocator
import com.winlator.core.envvars.EnvVars
import com.winlator.xenvironment.ImageFs
import com.winlator.xenvironment.XEnvironment
import com.winlator.xenvironment.components.BionicProgramLauncherComponent
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SideBySideHygieneTest {

    private val baseContext: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        unmockkStatic(ImageFs::class)
    }

    @Test
    fun relocateEnvVarsRewritesUpstreamSandboxPathsWithoutTouchingOtherTokens() {
        val raw = "FOO=/data/data/app.gamenative/files/imagefs/usr/lib " +
            "BAR=/data/user/0/app.gamenative/files/a:/data/data/app.gamenative/files/b " +
            "EXACT=/data/data/app.gamenative " +
            "GOLD=/data/data/app.gamenative.gold/files/x " +
            "PLAIN=app.gamenative"

        val relocated = PackagePathRelocator.relocateEnvVars(raw, "app.vibegn")
        assertEquals(
            "FOO=/data/data/app.vibegn/files/imagefs/usr/lib " +
                "BAR=/data/user/0/app.vibegn/files/a:/data/data/app.vibegn/files/b " +
                "EXACT=/data/data/app.vibegn " +
                "GOLD=/data/data/app.gamenative.gold/files/x " +
                "PLAIN=app.gamenative",
            relocated,
        )
        assertEquals(raw, PackagePathRelocator.relocateEnvVars(raw, "app.gamenative"))
    }

    @Test
    fun bestConfigServiceRelocatesUpstreamPathsInImportedEnvVars() {
        PrefManager.init(baseContext)
        val vibegnContext = object : ContextWrapper(baseContext) {
            override fun getPackageName(): String = "app.vibegn"
        }
        val configJson = Json.parseToJsonElement(
            """
            {
              "containerVariant": "bionic",
              "wineVersion": "proton-9.0-arm64ec",
              "dxwrapper": "dxvk",
              "dxwrapperConfig": "version=2.4.1",
              "envVars": "WINEESYNC=1 CUSTOM_DIR=/data/data/app.gamenative/files/imagefs/usr/share OTHER=/data/user/0/app.gamenative/files/foo"
            }
            """.trimIndent(),
        ).jsonObject

        val result = runBlocking {
            BestConfigService.parseConfigToContainerData(
                context = vibegnContext,
                configJson = configJson,
                matchType = "exact_gpu_match",
                applyKnownConfig = true,
                storeMatch = false,
                forceApply = true,
                preserveConfigValues = true,
            )
        }

        assertNotNull(result)
        val envVars = result!!["envVars"] as String
        assertFalse("Imported envVars still contain app.gamenative: $envVars", envVars.contains("app.gamenative"))
        assertTrue(envVars.contains("CUSTOM_DIR=/data/data/app.vibegn/files/imagefs/usr/share"))
        assertTrue(envVars.contains("OTHER=/data/user/0/app.vibegn/files/foo"))
    }

    @Test
    fun bionicLauncherBuildShellEnvVarsPinsEvshimBasePathOverStaleContainerEnv() {
        val tempFilesDir = File(baseContext.cacheDir, "evshim-test-${System.nanoTime()}").apply { mkdirs() }
        val imageFsRoot = File(tempFilesDir, "imagefs").apply { mkdirs() }
        try {
            val testContext = object : ContextWrapper(baseContext) {
                override fun getFilesDir(): File = tempFilesDir
            }
            val imageFs = ImageFs.find(imageFsRoot)
            mockkStatic(ImageFs::class)
            every { ImageFs.find(any<Context>()) } returns imageFs

            val container = Container("STEAM_1").apply {
                rootDir = File(tempFilesDir, "container").apply { mkdirs() }
            }
            val launcher = BionicProgramLauncherComponent(ContentsManager(testContext), null)
            XEnvironment(testContext, imageFs).addComponent(launcher)
            launcher.container = container
            launcher.envVars = EnvVars("EVSHIM_BASE_PATH=/data/data/app.gamenative/files FOO=bar")

            val shellEnv = launcher.buildShellEnvVars(null, null)
            assertNotNull(shellEnv)
            assertEquals(tempFilesDir.absolutePath, shellEnv!!.get("EVSHIM_BASE_PATH"))
            assertEquals("bar", shellEnv.get("FOO"))
        } finally {
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    fun intentLaunchManagerBuildsVibegnLinksAndAcceptsBothSchemesAndRelocatesConfigEnvVars() {
        assertEquals("vibegn", IntentLaunchManager.launchLinkScheme("app.vibegn"))
        assertEquals("vibegn", IntentLaunchManager.launchLinkScheme("app.vibegn.gold"))
        assertEquals("gamenative", IntentLaunchManager.launchLinkScheme("app.vibegnfoo"))
        assertEquals("gamenative", IntentLaunchManager.launchLinkScheme("app.gamenative"))
        assertEquals(
            "vibegn://run?appid=730&gamesource=STEAM",
            IntentLaunchManager.buildLaunchLink(730, "STEAM", "app.vibegn"),
        )
        assertEquals(
            "gamenative://run?appid=730&gamesource=STEAM",
            IntentLaunchManager.buildLaunchLink(730, "STEAM", "app.gamenative"),
        )

        val vibegnIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vibegn://run?appid=730&gamesource=STEAM"))
        val vibegnReq = IntentLaunchManager.parseLaunchIntent(vibegnIntent, baseContext)
        assertNotNull(vibegnReq)
        assertEquals("STEAM_730", vibegnReq!!.appId)

        val legacyIntent = Intent(Intent.ACTION_VIEW, Uri.parse("gamenative://run?appid=570&gamesource=STEAM"))
        val legacyReq = IntentLaunchManager.parseLaunchIntent(legacyIntent, baseContext)
        assertNotNull(legacyReq)
        assertEquals("STEAM_570", legacyReq!!.appId)

        val unknownIntent = Intent(Intent.ACTION_VIEW, Uri.parse("otherapp://run?appid=730&gamesource=STEAM"))
        assertNull(IntentLaunchManager.parseLaunchIntent(unknownIntent, baseContext))

        val vibegnContext = object : ContextWrapper(baseContext) {
            override fun getPackageName(): String = "app.vibegn"
        }
        val launchIntent = Intent("${BuildConfig.APPLICATION_ID}.LAUNCH_GAME").apply {
            putExtra("app_id", 730)
            putExtra("game_source", "STEAM")
            putExtra("container_config", """{"envVars":"LD_FOO=/data/data/app.gamenative/files/lib"}""")
        }
        val parsed = IntentLaunchManager.parseLaunchIntent(launchIntent, vibegnContext)
        assertNotNull(parsed?.containerConfig)
        assertEquals("LD_FOO=/data/data/app.vibegn/files/lib", parsed!!.containerConfig!!.envVars)
    }

    @Test
    fun updateCheckerSkipsUpstreamChannelForNonUpstreamApplicationIds() {
        assertTrue(UpdateChecker.isUpstreamUpdateChannel("app.gamenative"))
        assertTrue(UpdateChecker.isUpstreamUpdateChannel("app.gamenative.gold"))
        assertFalse(UpdateChecker.isUpstreamUpdateChannel("app.vibegn"))
        assertFalse(UpdateChecker.isUpstreamUpdateChannel("app.vibegn.gold"))

        if (!UpdateChecker.isUpstreamUpdateChannel(BuildConfig.APPLICATION_ID)) {
            val result = runBlocking { UpdateChecker.checkForUpdate(baseContext) }
            assertNull(result)
        }
    }
}

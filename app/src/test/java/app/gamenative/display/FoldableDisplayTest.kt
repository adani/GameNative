package app.gamenative.display

import android.content.pm.PackageManager
import androidx.compose.runtime.saveable.SaverScope
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import app.gamenative.PrefManager
import app.gamenative.utils.IntentLaunchManager
import com.winlator.container.Container
import com.winlator.container.ContainerData
import io.mockk.mockk
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
class FoldableDisplayTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        FoldableDisplay.resetForTest()
    }

    @After
    fun tearDown() {
        FoldableDisplay.resetForTest()
    }

    @Test
    fun resolveFoldPosture_handlesAllSensorAndFeatureCombinations() {
        assertEquals(FoldPosture.FOLDED, FoldableDisplay.resolveFoldPosture(false, null))
        assertEquals(FoldPosture.FOLDED, FoldableDisplay.resolveFoldPosture(false, 0f))
        assertEquals(FoldPosture.FOLDED, FoldableDisplay.resolveFoldPosture(false, 30f))
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.resolveFoldPosture(false, 31f))
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.resolveFoldPosture(false, 90f))
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.resolveFoldPosture(false, 180f))
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.resolveFoldPosture(true, null))
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.resolveFoldPosture(true, 0f))
    }

    @Test
    fun resolveContainerScreenSize_respectsPostureAndFallback() {
        assertEquals(
            "1280x720",
            FoldableDisplay.resolveContainerScreenSize("1280x720", "1920x1080", FoldPosture.FOLDED),
        )
        assertEquals(
            "1920x1080",
            FoldableDisplay.resolveContainerScreenSize("1280x720", "1920x1080", FoldPosture.UNFOLDED),
        )
        assertEquals(
            "1280x720",
            FoldableDisplay.resolveContainerScreenSize("1280x720", "", FoldPosture.UNFOLDED),
        )
        assertEquals(
            "1280x720",
            FoldableDisplay.resolveContainerScreenSize("1280x720", "   ", FoldPosture.UNFOLDED),
        )
        assertEquals(
            "2176x1812",
            FoldableDisplay.resolveContainerScreenSize("1280x720", " 2176x1812 ", FoldPosture.UNFOLDED),
        )
    }

    @Test
    fun launchPosture_latchedFolded_staysFoldedWhenUnfoldedMidGame() {
        val container = Container("test-folded").apply {
            screenSize = "1280x720"
            unfoldedScreenSize = "1920x1080"
        }

        FoldableDisplay.onHingeAngleChanged(0f)
        val latched = FoldableDisplay.captureLaunchPosture()
        container.setActiveScreenSize(
            FoldableDisplay.resolveContainerScreenSize(
                container.screenSize,
                container.unfoldedScreenSize,
                latched,
            ),
        )

        FoldableDisplay.onHingeAngleChanged(180f)
        FoldableDisplay.onWindowLayoutInfo(WindowLayoutInfo(listOf(mockk<FoldingFeature>())))

        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.currentPosture())
        assertEquals(FoldPosture.FOLDED, FoldableDisplay.launchPosture())
        assertEquals("1280x720", container.activeScreenSize)

        val nextLaunch = FoldableDisplay.captureLaunchPosture()
        assertEquals(FoldPosture.UNFOLDED, nextLaunch)
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.launchPosture())
    }

    @Test
    fun launchPosture_latchedUnfolded_staysUnfoldedWhenFoldedMidGame() {
        val container = Container("test-unfolded").apply {
            screenSize = "1280x720"
            unfoldedScreenSize = "2176x1812"
        }

        FoldableDisplay.onWindowLayoutInfo(WindowLayoutInfo(listOf(mockk<FoldingFeature>())))
        val latched = FoldableDisplay.captureLaunchPosture()
        container.setActiveScreenSize(
            FoldableDisplay.resolveContainerScreenSize(
                container.screenSize,
                container.unfoldedScreenSize,
                latched,
            ),
        )

        FoldableDisplay.onWindowLayoutInfo(WindowLayoutInfo(emptyList()))
        FoldableDisplay.onHingeAngleChanged(0f)

        assertEquals(FoldPosture.FOLDED, FoldableDisplay.currentPosture())
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.launchPosture())
        assertEquals("2176x1812", container.activeScreenSize)

        val nextLaunch = FoldableDisplay.captureLaunchPosture()
        assertEquals(FoldPosture.FOLDED, nextLaunch)
        assertEquals(FoldPosture.FOLDED, FoldableDisplay.launchPosture())
    }

    @Test
    fun onHingeAngleCleared_dropsStaleAngleBeforeReRegistration() {
        FoldableDisplay.onHingeAngleChanged(150f)
        assertEquals(FoldPosture.UNFOLDED, FoldableDisplay.currentPosture())

        FoldableDisplay.onHingeAngleCleared()
        assertEquals(FoldPosture.FOLDED, FoldableDisplay.currentPosture())
    }

    @Test
    fun onWindowLayoutInfo_andHingeAngle_markDeviceFoldable() {
        assertFalse(FoldableDisplay.isFoldableFlow.value)
        FoldableDisplay.onWindowLayoutInfo(WindowLayoutInfo(listOf(mockk<FoldingFeature>())))
        assertTrue(FoldableDisplay.isFoldableFlow.value)

        FoldableDisplay.resetForTest()
        assertFalse(FoldableDisplay.isFoldableFlow.value)
        FoldableDisplay.onHingeAngleChanged(0f)
        assertTrue(FoldableDisplay.isFoldableFlow.value)
    }

    @Test
    fun containerJsonRoundTrip_persistsUnfoldedScreenSizeAndExcludesActiveScreenSize() {
        val rootDir: File = tempFolder.newFolder("container-1")
        val container = Container("1").apply {
            setRootDir(rootDir)
            screenSize = "1280x720"
            unfoldedScreenSize = "1920x1080"
            setActiveScreenSize("2176x1812")
        }

        assertEquals("1280x720", container.screenSize)
        assertEquals("2176x1812", container.activeScreenSize)
        assertTrue(container.saveDataChecked())

        val savedJson = JSONObject(container.configFile.readText())
        assertEquals("1280x720", savedJson.getString("screenSize"))
        assertEquals("1920x1080", savedJson.getString("unfoldedScreenSize"))
        assertFalse(savedJson.has("activeScreenSize"))

        val reloaded = Container("1").apply {
            setRootDir(rootDir)
            loadData(savedJson)
        }
        assertEquals("1280x720", reloaded.screenSize)
        assertEquals("1920x1080", reloaded.unfoldedScreenSize)
        assertEquals("1280x720", reloaded.activeScreenSize)

        reloaded.unfoldedScreenSize = ""
        assertTrue(reloaded.saveDataChecked())
        val blankJson = JSONObject(reloaded.configFile.readText())
        assertFalse(blankJson.has("unfoldedScreenSize"))

        reloaded.unfoldedScreenSize = "1600x900"
        reloaded.loadData(blankJson)
        assertEquals("", reloaded.unfoldedScreenSize)
    }

    @Test
    fun containerDataSaver_roundTripsAndDefaultsMissingUnfoldedScreenSize() {
        val saverScope = SaverScope { true }
        val original = ContainerData(
            screenSize = "1280x720",
            unfoldedScreenSize = "1920x1080",
        )
        val saved = with(ContainerData.Saver) { saverScope.save(original) }!!
        val restored = ContainerData.Saver.restore(saved)!!
        assertEquals("1920x1080", restored.unfoldedScreenSize)

        val savedPairs = (saved as List<*>).chunked(2)
        val legacySaved = savedPairs
            .filterNot { it[0] == "unfoldedScreenSize" }
            .flatten()
        val legacyRestored = ContainerData.Saver.restore(legacySaved)!!
        assertEquals("", legacyRestored.unfoldedScreenSize)

        val updatedSaved = savedPairs
            .map { pair -> if (pair[0] == "unfoldedScreenSize") listOf("unfoldedScreenSize", "2176x1812") else pair }
            .flatten()
        val updatedRestored = ContainerData.Saver.restore(updatedSaved)!!
        assertEquals("2176x1812", updatedRestored.unfoldedScreenSize)
    }

    @Test
    fun gamescopeOutputResolution_usesActiveScreenSizeWhenOff() {
        val container = Container("gs-test").apply {
            screenSize = "1280x720"
            unfoldedScreenSize = "1920x1080"
            setActiveScreenSize("1920x1080")
            putExtra(GamescopeSettings.EXTRA_OUTPUT_RESOLUTION, GamescopeSettings.OUTPUT_RESOLUTION_OFF)
        }
        assertEquals("1920x1080", GamescopeSettings.outputResolution(container))

        container.setActiveScreenSize(null)
        assertEquals("1280x720", GamescopeSettings.outputResolution(container))
    }

    @Test
    fun unfoldedScreenSizeMenuHelper_mapsSameAsFoldedPresetAndCustom() {
        val entries = listOf("Custom", "640x480 (4:3)", "1280x720 (16:9)", "1920x1080 (16:9)")
        val formatCustom: (String, String) -> String = { label, value -> "$label ($value)" }

        val sameAsFolded = FoldableDisplay.buildUnfoldedScreenSizeMenuState(
            unfoldedScreenSize = "",
            foldedScreenSize = "1280x720",
            presetEntries = entries,
            sameAsFoldedLabel = "Same as Folded",
            customLabel = "Custom",
            formatCustomLabel = formatCustom,
        )
        assertEquals(0, sameAsFolded.selectedIndex)
        assertEquals("Same as Folded", sameAsFolded.items[0])
        assertEquals("Custom", sameAsFolded.items[1])
        assertEquals("640x480 (4:3)", sameAsFolded.items[2])
        assertEquals("1280", sameAsFolded.customWidth)
        assertEquals("720", sameAsFolded.customHeight)

        val preset = FoldableDisplay.buildUnfoldedScreenSizeMenuState(
            unfoldedScreenSize = "1920x1080",
            foldedScreenSize = "1280x720",
            presetEntries = entries,
            sameAsFoldedLabel = "Same as Folded",
            customLabel = "Custom",
            formatCustomLabel = formatCustom,
        )
        assertEquals(4, preset.selectedIndex)
        assertEquals("Custom", preset.items[1])
        assertEquals("1920", preset.customWidth)
        assertEquals("1080", preset.customHeight)

        val custom = FoldableDisplay.buildUnfoldedScreenSizeMenuState(
            unfoldedScreenSize = "2176x1812",
            foldedScreenSize = "1280x720",
            presetEntries = entries,
            sameAsFoldedLabel = "Same as Folded",
            customLabel = "Custom",
            formatCustomLabel = formatCustom,
        )
        assertEquals(1, custom.selectedIndex)
        assertEquals("Custom (2176x1812)", custom.items[1])
        assertEquals("2176", custom.customWidth)
        assertEquals("1812", custom.customHeight)

        assertEquals(
            UnfoldedScreenSizeSelection.SameAsFolded,
            FoldableDisplay.resolveUnfoldedScreenSizeSelection(0, entries),
        )
        assertEquals(
            UnfoldedScreenSizeSelection.Custom,
            FoldableDisplay.resolveUnfoldedScreenSizeSelection(1, entries),
        )
        assertEquals(
            UnfoldedScreenSizeSelection.Preset("1920x1080"),
            FoldableDisplay.resolveUnfoldedScreenSizeSelection(4, entries),
        )
    }

    @Test
    @Config(sdk = [34])
    fun isFoldableDevice_detectsHingeFeatureAndReturnsFalseOnNonFoldable() {
        val context = RuntimeEnvironment.getApplication()
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.setSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE, false)
        PrefManager.foldableDeviceDetected = false

        assertFalse(FoldableDisplay.isFoldableDevice(context))

        shadowPm.setSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE, true)
        assertTrue(FoldableDisplay.isFoldableDevice(context))
        assertTrue(FoldableDisplay.isFoldableFlow.value)
    }

    @Test
    fun intentLaunchMerge_preservesAndOverridesUnfoldedScreenSize() {
        val base = ContainerData(screenSize = "1280x720", unfoldedScreenSize = "1920x1080")
        val noOverride = ContainerData(screenSize = "1280x720", unfoldedScreenSize = "")
        val withOverride = ContainerData(screenSize = "1280x720", unfoldedScreenSize = "2176x1812")

        assertEquals(
            "1920x1080",
            IntentLaunchManager.mergeConfigurations(base, noOverride).unfoldedScreenSize,
        )
        assertEquals(
            "2176x1812",
            IntentLaunchManager.mergeConfigurations(base, withOverride).unfoldedScreenSize,
        )
    }
}

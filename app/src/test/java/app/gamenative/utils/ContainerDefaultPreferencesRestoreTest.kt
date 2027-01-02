package app.gamenative.utils

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.gamenative.PrefManager
import com.winlator.container.Container
import com.winlator.container.ContainerData
import com.winlator.core.KeyValueSet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ContainerDefaultPreferencesRestoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ContainerDefaultsResolver.resetActiveProfileForTests()
        ContainerUtils.deviceProfileProvider = ContainerUtils::buildDeviceProfile
    }

    @After
    fun tearDown() {
        ContainerDefaultsResolver.resetActiveProfileForTests()
        ContainerUtils.deviceProfileProvider = ContainerUtils::buildDeviceProfile
    }

    @Test
    fun supportedRedistWinComponents_matchesContainerRedistSetPlusDirect3d() {
        assertEquals(
            Container.REDIST_WINCOMPONENTS + "direct3d",
            ContainerDefaultsResolver.SUPPORTED_REDIST_WINCOMPONENTS,
        )
    }

    @Test
    fun setDefaultContainerData_persistsSparseOverridesSoUntouchedFieldsTrackResolverUpdates() {
        installFakePrefManager(FakeDataStore()).use {
            val initialProfile = DeviceProfile(
                gpuRenderer = "Adreno (TM) 740",
                manufacturer = "AYN",
                sdkInt = 34,
                totalRamMb = 8_192L,
                cpuCount = 8,
                defaultScreenSize = "1280x720",
            )
            ContainerDefaultsResolver.updateActiveProfile(initialProfile)

            val edited = ContainerUtils.getDefaultContainerData().copy(screenSize = "1920x1080")
            ContainerUtils.setDefaultContainerData(edited)

            val customized = PrefManager.customizedContainerDefaultKeys()
            assertEquals(setOf("screen_size"), customized)
            assertEquals("1920x1080", ContainerUtils.getDefaultContainerData().screenSize)
            assertEquals("4096", ContainerUtils.getDefaultContainerData().videoMemorySize)
            assertEquals(
                ContainerUtils.WRAPPER_TURNIP_CAPABLE,
                KeyValueSet(ContainerUtils.getDefaultContainerData().graphicsDriverConfig).get("version"),
            )

            val updatedProfile = initialProfile.copy(
                gpuRenderer = "Adreno (TM) 830",
                totalRamMb = 12_288L,
            )
            ContainerDefaultsResolver.updateActiveProfile(updatedProfile)

            val afterUpdate = ContainerUtils.getDefaultContainerData()
            assertEquals("1920x1080", afterUpdate.screenSize)
            assertEquals("6144", afterUpdate.videoMemorySize)
            assertEquals(
                ContainerUtils.WRAPPER_ADRENO_8ELITE,
                KeyValueSet(afterUpdate.graphicsDriverConfig).get("version"),
            )
        }
    }

    @Test
    fun restoreDefaultContainerData_refreshesHardwareProfileAndClearsStaleOverrides() {
        installFakePrefManager(FakeDataStore()).use {
            val profile = DeviceProfile(
                gpuRenderer = "Adreno (TM) 740",
                manufacturer = "samsung",
                sdkInt = 34,
                totalRamMb = 12_288L,
                cpuCount = 8,
                defaultScreenSize = "1280x720",
            )
            ContainerUtils.deviceProfileProvider = { profile }
            ContainerDefaultsResolver.updateActiveProfile(
                profile.copy(gpuRenderer = "Mali-G715", manufacturer = "generic", totalRamMb = 4_096L),
            )

            val staleOldConfig = ContainerUtils.getDefaultContainerData().copy(
                containerVariant = Container.GLIBC,
                wineVersion = "wine-9.2-x86_64",
                graphicsDriver = "vortek",
                graphicsDriverConfig = "version=System",
                dxwrapper = "wined3d",
                dxwrapperConfig = "version=1.10.3",
                videoMemorySize = "2048",
                displayServer = Container.DISPLAY_SERVER_X11,
                screenSize = "854x480",
                envVars = "OLD_VAR=1",
            )
            ContainerUtils.setDefaultContainerData(staleOldConfig)
            assertTrue(PrefManager.customizedContainerDefaultKeys().isNotEmpty())
            assertEquals(Container.GLIBC, ContainerUtils.getDefaultContainerData().containerVariant)
            assertEquals("2048", ContainerUtils.getDefaultContainerData().videoMemorySize)

            val restored = ContainerUtils.restoreDefaultContainerData(context)

            assertTrue(PrefManager.customizedContainerDefaultKeys().isEmpty())
            assertEquals(Container.BIONIC, restored.containerVariant)
            assertEquals(ContainerDefaultsResolver.DEFAULT_PROTON_WINE_VERSION, restored.wineVersion)
            assertEquals("Wrapper", restored.graphicsDriver)
            assertEquals(ContainerUtils.WRAPPER_TURNIP_CAPABLE, KeyValueSet(restored.graphicsDriverConfig).get("version"))
            assertEquals(Container.DEFAULT_DXWRAPPER, restored.dxwrapper)
            assertEquals(ContainerUtils.DXVK_DEFAULT, KeyValueSet(restored.dxwrapperConfig).get("version"))
            assertEquals("6144", restored.videoMemorySize)
            assertEquals(Container.DISPLAY_SERVER_GAMESCOPE, restored.displayServer)
            assertEquals("1280x720", restored.screenSize)
            assertTrue(restored.envVars.contains("FD_DEV_FEATURES=enable_tp_ubwc_flag_hint=1"))
            assertEquals(restored, ContainerUtils.getDefaultContainerData())
        }
    }

    @Test
    fun setDefaultContainerData_stillRejectsHtml5Variant() {
        installFakePrefManager(FakeDataStore()).use {
            ContainerDefaultsResolver.updateActiveProfile(
                DeviceProfile(gpuRenderer = "Adreno (TM) 740", sdkInt = 34, totalRamMb = 8_192L),
            )
            val baseline = ContainerUtils.getDefaultContainerData()
            ContainerUtils.setDefaultContainerData(
                baseline.copy(containerVariant = Container.CONTAINER_VARIANT_HTML5, screenSize = "640x480"),
            )

            val current = ContainerUtils.getDefaultContainerData()
            assertEquals(Container.BIONIC, current.containerVariant)
            assertFalse(current.screenSize == "640x480")
            assertTrue(PrefManager.customizedContainerDefaultKeys().isEmpty())
        }
    }
}

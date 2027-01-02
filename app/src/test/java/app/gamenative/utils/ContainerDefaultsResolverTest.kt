package app.gamenative.utils

import app.gamenative.data.GameSource
import com.winlator.container.Container
import com.winlator.core.DefaultVersion
import com.winlator.core.KeyValueSet
import com.winlator.core.envvars.EnvVars
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerDefaultsResolverTest {

    @After
    fun tearDown() {
        ContainerDefaultsResolver.resetActiveProfileForTests()
    }

    @Test
    fun classifyGpu_coversEveryProfileAndOrdering() {
        assertEquals(GpuProfile.ADRENO_6XX, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 650"))
        assertEquals(GpuProfile.ADRENO_710_720_732, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 710"))
        assertEquals(GpuProfile.ADRENO_710_720_732, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 720"))
        assertEquals(GpuProfile.ADRENO_710_720_732, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 732"))
        assertEquals(GpuProfile.ADRENO_7XX_TURNIP, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 740"))
        assertEquals(GpuProfile.ADRENO_7XX_TURNIP, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 750"))
        assertEquals(GpuProfile.ADRENO_A12, ContainerDefaultsResolver.classifyGpu("Adreno (TM) A12"))
        assertEquals(GpuProfile.ADRENO_8_ELITE, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 830"))
        assertEquals(GpuProfile.ADRENO_8_ELITE_GEN5, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 840"))
        assertEquals(GpuProfile.ADRENO_85X, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 850"))
        assertEquals(GpuProfile.ADRENO_OTHER, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 540"))
        assertEquals(GpuProfile.ADRENO_OTHER, ContainerDefaultsResolver.classifyGpu("Adreno (TM) 810"))
        assertEquals(GpuProfile.ADRENO_OTHER, ContainerDefaultsResolver.classifyGpu("", isAdrenoGpuHint = true))
        assertEquals(GpuProfile.XCLIPSE, ContainerDefaultsResolver.classifyGpu("Samsung Xclipse 940"))
        assertEquals(GpuProfile.NON_ADRENO, ContainerDefaultsResolver.classifyGpu("Mali-G715"))
        assertEquals(GpuProfile.NON_ADRENO, ContainerDefaultsResolver.classifyGpu("PowerVR Rogue GE8320"))
        assertEquals(GpuProfile.NON_ADRENO, ContainerDefaultsResolver.classifyGpu(""))
    }

    @Test
    fun hardwareRules_matchProvenDriverAndDxvkPairings() {
        val adreno6xx = ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_6XX)
        assertEquals("Wrapper", adreno6xx.graphicsDriver)
        assertEquals(ContainerUtils.WRAPPER_TURNIP_CAPABLE, adreno6xx.wrapperVersion)
        assertEquals("1.11.1-sarek", adreno6xx.dxvkBundledVersion)
        assertEquals(ContainerUtils.DXVK_DEFAULT, adreno6xx.dxvkVersion)
        assertEquals("1", adreno6xx.asyncCache)

        val adreno710 = ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_710_720_732)
        assertEquals("Wrapper", adreno710.graphicsDriver)
        assertEquals("System", adreno710.wrapperVersion)
        assertEquals("2.4.1-gplasync", adreno710.dxvkVersion)
        assertEquals("1", adreno710.asyncCache)

        val adreno7xx = ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_7XX_TURNIP)
        assertEquals(ContainerUtils.WRAPPER_TURNIP_CAPABLE, adreno7xx.wrapperVersion)
        assertEquals("2.4.1-gplasync", adreno7xx.dxvkBundledVersion)
        assertEquals(ContainerUtils.DXVK_DEFAULT, adreno7xx.dxvkVersion)

        assertEquals(ContainerUtils.WRAPPER_ADRENO_A12, ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_A12).wrapperVersion)
        assertEquals(ContainerUtils.WRAPPER_ADRENO_8ELITE, ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_8_ELITE).wrapperVersion)
        assertEquals(ContainerUtils.WRAPPER_ADRENO_8ELITE_GEN5, ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_8_ELITE_GEN5).wrapperVersion)
        assertEquals(ContainerUtils.WRAPPER_ADRENO_85X, ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_85X).wrapperVersion)

        val adrenoOther = ContainerDefaultsResolver.ruleFor(GpuProfile.ADRENO_OTHER)
        assertEquals("Wrapper", adrenoOther.graphicsDriver)
        assertEquals("System", adrenoOther.wrapperVersion)
        assertEquals("async-1.10.3", adrenoOther.dxvkVersion)
        assertEquals("0", adrenoOther.asyncCache)

        for (nonAdreno in listOf(GpuProfile.XCLIPSE, GpuProfile.NON_ADRENO)) {
            val rule = ContainerDefaultsResolver.ruleFor(nonAdreno)
            assertEquals("Wrapper-gamenative", rule.graphicsDriver)
            assertEquals("System", rule.wrapperVersion)
            assertEquals("async-1.10.3", rule.dxvkBundledVersion)
            assertEquals(ContainerUtils.DXVK_DEFAULT, rule.dxvkVersion)
            assertEquals("1", rule.asyncCache)
        }
    }

    @Test
    fun recommendedVideoMemorySize_mapsRamTiersToValidEntries() {
        assertEquals("2048", ContainerDefaultsResolver.recommendedVideoMemorySize(0L))
        assertEquals("2048", ContainerDefaultsResolver.recommendedVideoMemorySize(4_096L))
        assertEquals("2048", ContainerDefaultsResolver.recommendedVideoMemorySize(6_999L))
        assertEquals("4096", ContainerDefaultsResolver.recommendedVideoMemorySize(7_000L))
        assertEquals("4096", ContainerDefaultsResolver.recommendedVideoMemorySize(8_192L))
        assertEquals("6144", ContainerDefaultsResolver.recommendedVideoMemorySize(11_000L))
        assertEquals("6144", ContainerDefaultsResolver.recommendedVideoMemorySize(12_288L))
        assertEquals("6144", ContainerDefaultsResolver.recommendedVideoMemorySize(16_384L))
    }

    @Test
    fun buildHardwareBaseline_setsSamsungAdreno740UbwcAndNotOtherDevices() {
        val samsung740 = DeviceProfile(
            gpuRenderer = "Adreno (TM) 740",
            manufacturer = "samsung",
            sdkInt = 34,
            totalRamMb = 12_288L,
            cpuCount = 8,
            defaultScreenSize = Container.DEFAULT_SCREEN_SIZE_16_9,
        )
        val samsungResolved = ContainerDefaultsResolver.buildHardwareBaseline(samsung740)
        assertEquals(GpuProfile.ADRENO_7XX_TURNIP, samsungResolved.gpuProfile)
        assertEquals(Container.DISPLAY_SERVER_GAMESCOPE, samsungResolved.containerData.displayServer)
        assertEquals("6144", samsungResolved.containerData.videoMemorySize)
        assertEquals("6144", KeyValueSet(samsungResolved.containerData.dxwrapperConfig).get("videoMemorySize"))
        assertEquals(ContainerUtils.WRAPPER_TURNIP_CAPABLE, KeyValueSet(samsungResolved.containerData.graphicsDriverConfig).get("version"))
        assertEquals(DefaultVersion.VKD3D, KeyValueSet(samsungResolved.containerData.dxwrapperConfig).get("vkd3dVersion"))
        assertEquals("0,1,2,3,4,5,6,7", samsungResolved.containerData.cpuList)
        assertEquals("4,5,6,7", samsungResolved.containerData.cpuListWoW64)
        assertEquals("enable_tp_ubwc_flag_hint=1", EnvVars(samsungResolved.containerData.envVars).get("FD_DEV_FEATURES"))

        val nonSamsung740 = samsung740.copy(manufacturer = "AYN", sdkInt = 29, totalRamMb = 8_192L)
        val otherResolved = ContainerDefaultsResolver.buildHardwareBaseline(nonSamsung740)
        assertFalse(EnvVars(otherResolved.containerData.envVars).has("FD_DEV_FEATURES"))
        assertEquals(Container.DISPLAY_SERVER_X11, otherResolved.containerData.displayServer)
        assertEquals("4096", otherResolved.containerData.videoMemorySize)
    }

    @Test
    fun buildHardwareBaseline_appliesMetaQuestAndXrFlags() {
        val quest = DeviceProfile(
            gpuRenderer = "Adreno (TM) 740",
            manufacturer = "Oculus",
            sdkInt = 32,
            totalRamMb = 8_192L,
            isXrBuild = true,
            isMetaQuest = true,
        )
        val resolved = ContainerDefaultsResolver.buildHardwareBaseline(quest)
        assertEquals("0", KeyValueSet(resolved.containerData.graphicsDriverConfig).get("adrenotoolsTurnip"))
        assertTrue(resolved.containerData.launchRealSteam)
        assertFalse(resolved.containerData.launchBionicSteam)
        assertTrue(resolved.containerData.touchscreenMode)
    }

    @Test
    fun applyLocalGameSignals_selectsDirectXWrapperAndMergesWincomponentsWithoutDroppingExisting() {
        val profile = DeviceProfile(gpuRenderer = "Adreno (TM) 750", sdkInt = 34, totalRamMb = 12_288L)
        val base = ContainerDefaultsResolver.buildHardwareBaseline(profile).containerData

        val dx12 = ContainerDefaultsResolver.applyLocalGameSignals(
            base = base,
            profile = profile,
            signals = LocalGameSignals(
                directXMajor = 12,
                redistComponents = setOf("vcrun2022", "xaudio", "openal"),
                sdks = setOf("nvidia_physx"),
            ),
        )
        assertEquals("vkd3d", dx12.containerData.dxwrapper)
        val comps = KeyValueSet(dx12.containerData.wincomponents)
        assertEquals("1", comps.get("direct3d"))
        assertEquals("1", comps.get("directsound"))
        assertEquals("1", comps.get("vcrun2010"))
        assertEquals("1", comps.get("vcrun2022"))
        assertEquals("1", comps.get("xaudio"))
        assertEquals("1", comps.get("physx"))
        assertEquals("", comps.get("openal"))

        val dx8 = ContainerDefaultsResolver.applyLocalGameSignals(
            base = base,
            profile = profile,
            signals = LocalGameSignals(directXMajor = 8),
        )
        assertEquals("wined3d", dx8.containerData.dxwrapper)

        val dx11 = ContainerDefaultsResolver.applyLocalGameSignals(
            base = base,
            profile = profile,
            signals = LocalGameSignals(directXMajor = 11),
        )
        assertEquals("dxvk", dx11.containerData.dxwrapper)
    }

    @Test
    fun applyLocalGameSignals_respectsUserCustomizedDxWrapperAndWinComponents() {
        val profile = DeviceProfile(gpuRenderer = "Adreno (TM) 830", sdkInt = 35, totalRamMb = 16_384L)
        val base = ContainerDefaultsResolver.buildHardwareBaseline(profile).containerData.copy(
            dxwrapper = "dxvk",
            wincomponents = Container.DEFAULT_WINCOMPONENTS,
        )

        val resolved = ContainerDefaultsResolver.applyLocalGameSignals(
            base = base,
            profile = profile,
            signals = LocalGameSignals(
                directXMajor = 12,
                redistComponents = setOf("vcrun2022"),
                sdks = setOf("nvidia_physx"),
            ),
            userCustomizedKeys = setOf("dxwrapper", "wincomponents"),
        )

        assertEquals("dxvk", resolved.containerData.dxwrapper)
        assertEquals(Container.DEFAULT_WINCOMPONENTS, resolved.containerData.wincomponents)
    }

    private fun samsungAdreno740Profile() = DeviceProfile(
        gpuRenderer = "Adreno (TM) 740",
        manufacturer = "samsung",
        sdkInt = 34,
        totalRamMb = 12_288L,
    )

    @Test
    fun resolveForNewContainer_preservesBestConfigDxWrapperAndSamsungUbwcOverFallback() {
        val profile = samsungAdreno740Profile()
        val userBase = ContainerDefaultsResolver.buildHardwareBaseline(profile).containerData.copy(
            screenSize = "1920x1080",
        )

        val resolved = ContainerDefaultsResolver.resolveForNewContainer(
            profile = profile,
            userBase = userBase,
            userCustomizedKeys = setOf("screen_size"),
            signals = LocalGameSignals(gameSource = GameSource.STEAM, directXMajor = null),
            bestConfigMap = mapOf(
                "dxwrapper" to "dxvk",
                "envVars" to "WINEESYNC=1",
            ),
            fallbackDirectXMajor = 12,
            drives = "D:/dlE:/stA:/game",
        )
        assertEquals("1920x1080", resolved.containerData.screenSize)
        assertEquals("dxvk", resolved.containerData.dxwrapper)
        assertEquals("D:/dlE:/stA:/game", resolved.containerData.drives)
        assertEquals(
            "enable_tp_ubwc_flag_hint=1",
            EnvVars(resolved.containerData.envVars).get("FD_DEV_FEATURES"),
        )
    }

    @Test
    fun resolveForNewContainer_appliesFallbackDirectXWhenLocalAndBestConfigOmitDxWrapper() {
        val profile = samsungAdreno740Profile()
        val userBase = ContainerDefaultsResolver.buildHardwareBaseline(profile).containerData

        val resolved = ContainerDefaultsResolver.resolveForNewContainer(
            profile = profile,
            userBase = userBase,
            userCustomizedKeys = setOf("screen_size"),
            signals = LocalGameSignals(gameSource = GameSource.STEAM, directXMajor = null),
            bestConfigMap = mapOf("execArgs" to "-windowed"),
            fallbackDirectXMajor = 12,
        )
        assertEquals("vkd3d", resolved.containerData.dxwrapper)
        assertEquals("-windowed", resolved.containerData.execArgs)
    }

    @Test
    fun resolveForNewContainer_prefersLocalDirectXSignalOverSteamFallback() {
        val profile = samsungAdreno740Profile()
        val userBase = ContainerDefaultsResolver.buildHardwareBaseline(profile).containerData

        val resolved = ContainerDefaultsResolver.resolveForNewContainer(
            profile = profile,
            userBase = userBase,
            userCustomizedKeys = emptySet(),
            signals = LocalGameSignals(gameSource = GameSource.STEAM, directXMajor = 11),
            bestConfigMap = null,
            fallbackDirectXMajor = 12,
        )
        assertEquals("dxvk", resolved.containerData.dxwrapper)
    }

    @Test
    fun resolveForNewContainer_allowsBestConfigToOverrideLocalDirectXSignal() {
        val profile = samsungAdreno740Profile()
        val userBase = ContainerDefaultsResolver.buildHardwareBaseline(profile).containerData

        val resolved = ContainerDefaultsResolver.resolveForNewContainer(
            profile = profile,
            userBase = userBase,
            userCustomizedKeys = emptySet(),
            signals = LocalGameSignals(gameSource = GameSource.STEAM, directXMajor = 12),
            bestConfigMap = mapOf("dxwrapper" to "dxvk"),
            fallbackDirectXMajor = null,
        )
        assertEquals("dxvk", resolved.containerData.dxwrapper)
    }

    @Test
    fun resolveForNewContainer_enablesVrFlagsOnXrBuildsForVrGames() {
        val xrProfile = DeviceProfile(
            gpuRenderer = "Adreno (TM) 740",
            sdkInt = 32,
            isXrBuild = true,
            isMetaQuest = true,
        )
        val base = ContainerDefaultsResolver.buildHardwareBaseline(xrProfile).containerData
        val resolved = ContainerDefaultsResolver.resolveForNewContainer(
            profile = xrProfile,
            userBase = base,
            userCustomizedKeys = emptySet(),
            signals = LocalGameSignals(gameSource = GameSource.STEAM, isVrGame = true),
        )
        assertTrue(resolved.containerData.windowsVrEnabled)
        assertTrue(resolved.containerData.openCompositeEnabled)
        assertEquals("0", KeyValueSet(resolved.containerData.graphicsDriverConfig).get("adrenotoolsTurnip"))
    }
}

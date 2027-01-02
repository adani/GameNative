package app.gamenative.utils

import app.gamenative.data.GameSource
import app.gamenative.display.GamescopeSettings
import app.gamenative.neuralscale.NeuralscaleSettings
import com.winlator.box86_64.Box86_64Preset
import com.winlator.container.Container
import com.winlator.container.ContainerData
import com.winlator.core.DefaultVersion
import com.winlator.core.KeyValueSet
import com.winlator.core.WineThemeManager
import com.winlator.core.envvars.EnvVars
import com.winlator.fexcore.FEXCorePreset
import java.util.Locale

enum class GpuProfile {
    ADRENO_6XX,
    ADRENO_710_720_732,
    ADRENO_7XX_TURNIP,
    ADRENO_A12,
    ADRENO_8_ELITE,
    ADRENO_8_ELITE_GEN5,
    ADRENO_85X,
    ADRENO_OTHER,
    XCLIPSE,
    NON_ADRENO,
}

data class DeviceProfile(
    val gpuRenderer: String = "",
    val manufacturer: String = "",
    val sdkInt: Int = 33,
    val totalRamMb: Long = 0L,
    val cpuCount: Int = 8,
    val defaultScreenSize: String = Container.DEFAULT_SCREEN_SIZE_16_9,
    val isXrBuild: Boolean = false,
    val isMetaQuest: Boolean = false,
    val isModernAndroid: Boolean = false,
    val isAdrenoGpuHint: Boolean? = null,
)

data class HardwareProfileRule(
    val containerVariant: String,
    val wineVersion: String,
    val emulator: String,
    val graphicsDriver: String,
    val wrapperVersion: String,
    val dxvkVersion: String,
    val dxvkBundledVersion: String,
    val vkd3dVersion: String,
    val asyncCache: String,
    val steamType: String,
)

data class LocalGameSignals(
    val gameSource: GameSource = GameSource.STEAM,
    val directXMajor: Int? = null,
    val engines: Set<String> = emptySet(),
    val sdks: Set<String> = emptySet(),
    val antiCheats: Set<String> = emptySet(),
    val exeBitness: Int? = null,
    val redistComponents: Set<String> = emptySet(),
    val isVrGame: Boolean = false,
)

data class ResolvedContainerDefaults(
    val containerData: ContainerData,
    val gpuProfile: GpuProfile,
    val appliedRules: List<String>,
)

object ContainerDefaultsResolver {
    const val DEFAULT_PROTON_WINE_VERSION = "proton-12.0-3-arm64ec-12"
    private const val SAMSUNG_ADRENO_740_UBWC_FLAG = "enable_tp_ubwc_flag_hint=1"

    private val REGEX_85X = Regex("\\b85[0-9]\\b")
    private val REGEX_84X = Regex("\\b84[0-9]\\b")
    private val REGEX_83X = Regex("\\b83[0-9]\\b")
    private val REGEX_A12 = Regex("\\ba12\\b")
    private val REGEX_710_720_732 = Regex("\\b(710|720|732)\\b")
    private val REGEX_6XX = Regex("\\b6[0-9]{2}\\b")
    private val REGEX_7XX = Regex("\\b7[0-9]{2}\\b")
    private val REGEX_740 = Regex("\\b740\\b")

    private val ADRENO_PROFILES: Set<GpuProfile> = setOf(
        GpuProfile.ADRENO_6XX,
        GpuProfile.ADRENO_710_720_732,
        GpuProfile.ADRENO_7XX_TURNIP,
        GpuProfile.ADRENO_A12,
        GpuProfile.ADRENO_8_ELITE,
        GpuProfile.ADRENO_8_ELITE_GEN5,
        GpuProfile.ADRENO_85X,
        GpuProfile.ADRENO_OTHER,
    )

    internal val SUPPORTED_REDIST_WINCOMPONENTS: Set<String> = setOf(
        "direct3d",
        "vcrun2005",
        "vcrun2008",
        "vcrun2012",
        "vcrun2013",
        "vcrun2022",
        "xaudio",
        "physx",
    )

    private val HARDWARE_RULES: Map<GpuProfile, HardwareProfileRule> = mapOf(
        GpuProfile.ADRENO_6XX to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = ContainerUtils.WRAPPER_TURNIP_CAPABLE,
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "1.11.1-sarek",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.ADRENO_710_720_732 to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = "System",
            dxvkVersion = "2.4.1-gplasync",
            dxvkBundledVersion = "2.4.1-gplasync",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.ADRENO_7XX_TURNIP to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = ContainerUtils.WRAPPER_TURNIP_CAPABLE,
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "2.4.1-gplasync",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.ADRENO_A12 to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = ContainerUtils.WRAPPER_ADRENO_A12,
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "2.4.1-gplasync",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.ADRENO_8_ELITE to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = ContainerUtils.WRAPPER_ADRENO_8ELITE,
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "2.4.1-gplasync",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.ADRENO_8_ELITE_GEN5 to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = ContainerUtils.WRAPPER_ADRENO_8ELITE_GEN5,
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "2.4.1-gplasync",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.ADRENO_85X to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = ContainerUtils.WRAPPER_ADRENO_85X,
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "2.4.1-gplasync",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.ADRENO_OTHER to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper",
            wrapperVersion = "System",
            dxvkVersion = "async-1.10.3",
            dxvkBundledVersion = "async-1.10.3",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "0",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.XCLIPSE to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper-gamenative",
            wrapperVersion = "System",
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "async-1.10.3",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
        GpuProfile.NON_ADRENO to HardwareProfileRule(
            containerVariant = Container.BIONIC,
            wineVersion = DEFAULT_PROTON_WINE_VERSION,
            emulator = Container.DEFAULT_EMULATOR,
            graphicsDriver = "Wrapper-gamenative",
            wrapperVersion = "System",
            dxvkVersion = ContainerUtils.DXVK_DEFAULT,
            dxvkBundledVersion = "async-1.10.3",
            vkd3dVersion = DefaultVersion.VKD3D,
            asyncCache = "1",
            steamType = Container.STEAM_TYPE_HEADLESS,
        ),
    )

    @Volatile
    var activeProfile: DeviceProfile? = null
        private set

    @Volatile
    var activeHardwareDefaults: ResolvedContainerDefaults? = null
        private set

    fun updateActiveProfile(profile: DeviceProfile): ResolvedContainerDefaults {
        val resolved = buildHardwareBaseline(profile)
        activeProfile = profile
        activeHardwareDefaults = resolved
        return resolved
    }

    fun currentHardwareDefaults(): ContainerData =
        activeHardwareDefaults?.containerData ?: buildHardwareBaseline(DeviceProfile()).containerData

    internal fun resetActiveProfileForTests() {
        activeProfile = null
        activeHardwareDefaults = null
    }

    fun classifyGpu(gpuRenderer: String, isAdrenoGpuHint: Boolean? = null): GpuProfile {
        val lower = gpuRenderer.lowercase(Locale.ENGLISH)
        if (lower.contains("adreno")) {
            return when {
                REGEX_85X.containsMatchIn(lower) -> GpuProfile.ADRENO_85X
                REGEX_84X.containsMatchIn(lower) -> GpuProfile.ADRENO_8_ELITE_GEN5
                REGEX_83X.containsMatchIn(lower) -> GpuProfile.ADRENO_8_ELITE
                REGEX_A12.containsMatchIn(lower) -> GpuProfile.ADRENO_A12
                REGEX_710_720_732.containsMatchIn(lower) -> GpuProfile.ADRENO_710_720_732
                REGEX_6XX.containsMatchIn(lower) -> GpuProfile.ADRENO_6XX
                REGEX_7XX.containsMatchIn(lower) -> GpuProfile.ADRENO_7XX_TURNIP
                else -> GpuProfile.ADRENO_OTHER
            }
        }
        if (lower.contains("xclipse")) return GpuProfile.XCLIPSE
        if (isAdrenoGpuHint == true) return GpuProfile.ADRENO_OTHER
        return GpuProfile.NON_ADRENO
    }

    fun ruleFor(gpuProfile: GpuProfile): HardwareProfileRule =
        HARDWARE_RULES.getValue(gpuProfile)

    fun recommendedVideoMemorySize(totalRamMb: Long): String = when {
        totalRamMb >= 11_000L -> "6144"
        totalRamMb >= 7_000L -> "4096"
        else -> "2048"
    }

    fun buildHardwareBaseline(profile: DeviceProfile): ResolvedContainerDefaults {
        val gpuProfile = classifyGpu(profile.gpuRenderer, profile.isAdrenoGpuHint)
        val rule = ruleFor(gpuProfile)
        val isAdreno = gpuProfile in ADRENO_PROFILES
        val displayServer = defaultDisplayServer(isAdreno, profile.sdkInt)
        val videoMemorySize = recommendedVideoMemorySize(profile.totalRamMb)
        val disableAdrenotoolsTurnip = profile.isXrBuild && profile.isMetaQuest

        val appliedRules = mutableListOf(
            "gpu_profile:${gpuProfile.name.lowercase(Locale.ROOT)}",
            "display_server:$displayServer",
            "vram:$videoMemorySize",
        )

        val graphicsDriverConfig = buildGraphicsDriverConfig(
            wrapperVersion = rule.wrapperVersion,
            disableAdrenotoolsTurnip = disableAdrenotoolsTurnip,
        )
        if (disableAdrenotoolsTurnip) {
            appliedRules.add("guard:meta_quest_turnip_off")
        }

        val dxwrapperConfig = buildDxWrapperConfig(
            dxvkVersion = rule.dxvkVersion,
            asyncCache = rule.asyncCache,
            vkd3dVersion = rule.vkd3dVersion,
            videoMemorySize = videoMemorySize,
        )

        val envVars = if (isSamsungAdreno740(profile)) {
            appliedRules.add("guard:samsung_adreno740_ubwc")
            ensureSamsungAdreno740Ubwc(Container.DEFAULT_ENV_VARS)
        } else {
            Container.DEFAULT_ENV_VARS
        }

        if (profile.isXrBuild) {
            appliedRules.add("profile:xr_build")
        }

        val containerData = ContainerData(
            name = "",
            screenSize = profile.defaultScreenSize,
            unfoldedScreenSize = "",
            envVars = envVars,
            graphicsDriver = rule.graphicsDriver,
            graphicsDriverVersion = "",
            graphicsDriverConfig = graphicsDriverConfig,
            rendererPresentMode = "fifo",
            displayRenderer = Container.DEFAULT_DISPLAY_RENDERER,
            displayServer = displayServer,
            xrRefreshRate = 72,
            xrRenderScale = 100,
            sfCompatMode = true,
            dxwrapper = Container.DEFAULT_DXWRAPPER,
            dxwrapperConfig = dxwrapperConfig,
            audioDriver = Container.DEFAULT_AUDIO_DRIVER,
            pulseaudioLowLatency = false,
            gnaudioLowLatency = false,
            micEnabled = false,
            wincomponents = Container.DEFAULT_WINCOMPONENTS,
            drives = "",
            execArgs = "",
            executablePath = "",
            installPath = "",
            showFPS = false,
            launchRealSteam = profile.isXrBuild,
            launchBionicSteam = false,
            enableAnticheat = false,
            anticheatUserSet = false,
            allowSteamUpdates = false,
            steamType = rule.steamType,
            cpuList = cpuListForCount(profile.cpuCount),
            cpuListWoW64 = cpuListWoW64ForCount(profile.cpuCount),
            wow64Mode = true,
            startupSelection = Container.STARTUP_SELECTION_ESSENTIAL,
            box86Version = DefaultVersion.BOX86,
            box64Version = DefaultVersion.BOX64,
            box86Preset = Box86_64Preset.COMPATIBILITY,
            box64Preset = Box86_64Preset.COMPATIBILITY,
            desktopTheme = WineThemeManager.DEFAULT_DESKTOP_THEME,
            containerVariant = rule.containerVariant,
            wineVersion = rule.wineVersion,
            emulator = rule.emulator,
            fexcoreVersion = DefaultVersion.FEXCORE,
            fexcoreTSOMode = "Fast",
            fexcoreX87Mode = "Fast",
            fexcoreMultiBlock = "Disabled",
            fexcorePreset = FEXCorePreset.INTERMEDIATE,
            renderer = "gl",
            csmt = true,
            videoPciDeviceID = 1728,
            offScreenRenderingMode = "fbo",
            strictShaderMath = true,
            useDRI3 = true,
            hdrEnabled = false,
            gamescopeOutputResolution = GamescopeSettings.OUTPUT_RESOLUTION_DEFAULT,
            gamescopeGuestGl = GamescopeSettings.GUEST_GL_DEFAULT,
            neuralscaleBackend = NeuralscaleSettings.BACKEND_DEFAULT,
            neuralscaleSharpness = NeuralscaleSettings.SHARPNESS_DEFAULT,
            neuralscaleSpoof = NeuralscaleSettings.SPOOF_DEFAULT,
            neuralscalePower = NeuralscaleSettings.POWER_DEFAULT,
            neuralscaleUltraPerf = false,
            neuralscaleGameApis = "",
            videoMemorySize = videoMemorySize,
            mouseWarpOverride = "disable",
            shaderBackend = "glsl",
            useGLSL = "enabled",
            sdlControllerAPI = true,
            fasterExternalLoading = false,
            useSteamInput = false,
            enableXInput = true,
            enableDInput = true,
            dinputMapperType = 1,
            disableMouseInput = false,
            touchscreenMode = profile.isXrBuild,
            shooterMode = true,
            openKeyboardOnGameRequest = true,
            gestureConfig = "",
            shooterConfig = "",
            externalDisplayMode = Container.DEFAULT_EXTERNAL_DISPLAY_MODE,
            externalDisplaySwap = false,
            language = "english",
            forceDlc = false,
            localSavesOnly = false,
            steamOfflineMode = false,
            loadMods = false,
            epicOfflineMode = false,
            disableEpicOverlay = false,
            useLegacyDRM = false,
            unpackFiles = false,
            suspendPolicy = Container.SUSPEND_POLICY_MANUAL,
            portraitMode = false,
            portraitBelowCutout = false,
            sharpnessEffect = "None",
            sharpnessLevel = 100,
            sharpnessDenoise = 100,
            vibrationIntensity = 100,
            inputMap = "",
            renderScale = 0f,
            lsfgEnabled = false,
            windowsVrEnabled = false,
            openCompositeEnabled = false,
        )

        return ResolvedContainerDefaults(
            containerData = containerData,
            gpuProfile = gpuProfile,
            appliedRules = appliedRules,
        )
    }

    fun applyLocalGameSignals(
        base: ContainerData,
        profile: DeviceProfile,
        signals: LocalGameSignals,
        userCustomizedKeys: Set<String> = emptySet(),
    ): ResolvedContainerDefaults {
        val gpuProfile = classifyGpu(profile.gpuRenderer, profile.isAdrenoGpuHint)
        val appliedRules = mutableListOf<String>()
        var current = base

        if ("dxwrapper" !in userCustomizedKeys) {
            val dxWrapper = dxWrapperForDirectXMajor(signals.directXMajor)
            if (dxWrapper != null && dxWrapper != current.dxwrapper) {
                current = current.copy(dxwrapper = dxWrapper)
                appliedRules.add("signal:dx${signals.directXMajor}->$dxWrapper")
            }
        }

        if ("wincomponents" !in userCustomizedKeys) {
            val wanted = linkedSetOf<String>()
            for (component in signals.redistComponents) {
                val normalized = component.lowercase(Locale.ROOT)
                if (normalized in SUPPORTED_REDIST_WINCOMPONENTS) {
                    wanted.add(normalized)
                }
            }
            if ("nvidia_physx" in signals.sdks) {
                wanted.add("physx")
            }
            if (wanted.isNotEmpty()) {
                val merged = mergeEnabledWinComponents(current.wincomponents, wanted)
                if (merged != current.wincomponents) {
                    current = current.copy(wincomponents = merged)
                    appliedRules.add("signal:wincomponents:${wanted.joinToString("+")}")
                }
            }
        }

        current = applyDeviceSafetyGuards(current, profile, isVrGame = signals.isVrGame, appliedRules = appliedRules)

        return ResolvedContainerDefaults(
            containerData = current,
            gpuProfile = gpuProfile,
            appliedRules = appliedRules,
        )
    }

    fun resolveForNewContainer(
        profile: DeviceProfile,
        userBase: ContainerData,
        userCustomizedKeys: Set<String>,
        signals: LocalGameSignals,
        bestConfigMap: Map<String, Any?>? = null,
        fallbackDirectXMajor: Int? = null,
        drives: String? = null,
    ): ResolvedContainerDefaults {
        val gpuProfile = classifyGpu(profile.gpuRenderer, profile.isAdrenoGpuHint)
        val appliedRules = mutableListOf("gpu_profile:${gpuProfile.name.lowercase(Locale.ROOT)}")

        var current = if (drives != null) userBase.copy(drives = drives) else userBase

        val signalResult = applyLocalGameSignals(
            base = current,
            profile = profile,
            signals = signals,
            userCustomizedKeys = userCustomizedKeys,
        )
        current = signalResult.containerData
        appliedRules.addAll(signalResult.appliedRules)

        if (!bestConfigMap.isNullOrEmpty()) {
            current = ContainerUtils.applyBestConfigMapToContainerData(current, bestConfigMap)
            appliedRules.add("best_config:applied")
        }

        if (fallbackDirectXMajor != null &&
            signals.directXMajor == null &&
            bestConfigMap?.containsKey("dxwrapper") != true &&
            "dxwrapper" !in userCustomizedKeys
        ) {
            val fallbackWrapper = dxWrapperForDirectXMajor(fallbackDirectXMajor)
            if (fallbackWrapper != null && fallbackWrapper != current.dxwrapper) {
                current = current.copy(dxwrapper = fallbackWrapper)
                appliedRules.add("fallback_dx:$fallbackDirectXMajor->$fallbackWrapper")
            }
        }

        current = applyDeviceSafetyGuards(current, profile, isVrGame = signals.isVrGame, appliedRules = appliedRules)

        return ResolvedContainerDefaults(
            containerData = current,
            gpuProfile = gpuProfile,
            appliedRules = appliedRules.distinct(),
        )
    }

    internal fun applyDeviceSafetyGuards(
        data: ContainerData,
        profile: DeviceProfile,
        isVrGame: Boolean = false,
        appliedRules: MutableList<String>? = null,
    ): ContainerData {
        var current = data

        if (profile.isXrBuild && profile.isMetaQuest) {
            val kvs = KeyValueSet(current.graphicsDriverConfig)
            if (kvs.get("adrenotoolsTurnip") != "0") {
                kvs.put("adrenotoolsTurnip", "0")
                current = current.copy(graphicsDriverConfig = kvs.toString())
                appliedRules?.add("guard:meta_quest_turnip_off")
            }
        }

        if (profile.isXrBuild) {
            if (!current.launchRealSteam || current.launchBionicSteam || current.steamType != Container.STEAM_TYPE_HEADLESS) {
                current = current.copy(
                    launchRealSteam = true,
                    launchBionicSteam = false,
                    steamType = Container.STEAM_TYPE_HEADLESS,
                )
                appliedRules?.add("guard:xr_steam_headless")
            }
            if (isVrGame && (!current.windowsVrEnabled || !current.openCompositeEnabled)) {
                current = current.copy(windowsVrEnabled = true, openCompositeEnabled = true)
                appliedRules?.add("guard:xr_vr_game")
            }
        }

        if (isSamsungAdreno740(profile)) {
            val updatedEnv = ensureSamsungAdreno740Ubwc(current.envVars)
            if (updatedEnv != current.envVars) {
                current = current.copy(envVars = updatedEnv)
                appliedRules?.add("guard:samsung_adreno740_ubwc")
            }
        }

        return current
    }

    private fun defaultDisplayServer(isAdreno: Boolean, sdkInt: Int): String =
        if (isAdreno && sdkInt >= Container.GAMESCOPE_MIN_SDK) {
            Container.DISPLAY_SERVER_GAMESCOPE
        } else {
            Container.DISPLAY_SERVER_X11
        }

    private fun dxWrapperForDirectXMajor(directXMajor: Int?): String? = when {
        directXMajor == 12 -> "vkd3d"
        directXMajor != null && directXMajor in 1..8 -> "wined3d"
        else -> null
    }

    private fun isSamsungAdreno740(profile: DeviceProfile): Boolean {
        if (!profile.manufacturer.equals("samsung", ignoreCase = true)) return false
        val lower = profile.gpuRenderer.lowercase(Locale.ENGLISH)
        return lower.contains("adreno") && REGEX_740.containsMatchIn(lower)
    }

    private fun ensureSamsungAdreno740Ubwc(envVars: String): String {
        val ev = EnvVars(envVars)
        if (!ev.has("FD_DEV_FEATURES")) {
            ev.put("FD_DEV_FEATURES", SAMSUNG_ADRENO_740_UBWC_FLAG)
        }
        return ev.toString()
    }

    private fun buildGraphicsDriverConfig(
        wrapperVersion: String,
        disableAdrenotoolsTurnip: Boolean,
    ): String {
        val kvs = KeyValueSet()
            .put("vulkanVersion", "1.3")
            .put("version", wrapperVersion)
            .put("blacklistedExtensions", "")
            .put("maxDeviceMemory", "0")
            .put("presentMode", "mailbox")
            .put("syncFrame", "0")
            .put("disablePresentWait", "0")
            .put("resourceType", "auto")
            .put("bcnEmulation", "auto")
            .put("bcnEmulationType", "compute")
            .put("bcnEmulationCache", "1")
            .put("gpuName", "Device")
        if (disableAdrenotoolsTurnip) {
            kvs.put("adrenotoolsTurnip", "0")
        }
        return kvs.toString()
    }

    private fun buildDxWrapperConfig(
        dxvkVersion: String,
        asyncCache: String,
        vkd3dVersion: String,
        videoMemorySize: String,
    ): String = KeyValueSet()
        .put("version", dxvkVersion)
        .put("framerate", "0")
        .put("maxDeviceMemory", "0")
        .put("async", DefaultVersion.ASYNC)
        .put("asyncCache", asyncCache)
        .put("vkd3dVersion", vkd3dVersion)
        .put("vkd3dLevel", "12_1")
        .put("ddrawrapper", Container.DEFAULT_DDRAWRAPPER)
        .put("csmt", "3")
        .put("gpuName", "NVIDIA GeForce GTX 480")
        .put("videoMemorySize", videoMemorySize)
        .put("strict_shader_math", "1")
        .put("OffscreenRenderingMode", "fbo")
        .put("renderer", "gl")
        .toString()

    private fun mergeEnabledWinComponents(existing: String, components: Set<String>): String {
        val kvs = KeyValueSet(existing)
        for (component in components) {
            kvs.put(component, "1")
        }
        return kvs.toString()
    }

    internal fun cpuListForCount(cpuCount: Int): String {
        val count = cpuCount.coerceAtLeast(1)
        return (0 until count).joinToString(",")
    }

    internal fun cpuListWoW64ForCount(cpuCount: Int): String {
        val count = cpuCount.coerceAtLeast(1)
        val start = count / 2
        return (start until count).joinToString(",")
    }
}

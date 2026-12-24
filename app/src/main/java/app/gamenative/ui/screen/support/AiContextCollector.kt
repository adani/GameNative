package app.gamenative.ui.screen.support

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import app.gamenative.api.AiAgentModels
import app.gamenative.data.GameSource
import app.gamenative.service.SteamService
import app.gamenative.service.amazon.AmazonService
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGService
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.HardwareUtils
import com.winlator.container.Container
import com.winlator.core.GPUHelper
import com.winlator.core.GPUInformation
import com.winlator.core.KeyValueSet
import org.json.JSONObject

object AiContextCollector {

    fun storeNameOf(source: GameSource): String = when (source) {
        GameSource.STEAM -> "steam"
        GameSource.GOG -> "gog"
        GameSource.EPIC -> "epic"
        GameSource.AMAZON -> "amazon"
        GameSource.EA -> "ea"
        GameSource.UBISOFT -> "ubisoft"
        GameSource.CUSTOM_GAME -> "custom"
    }

    private fun JSONObject.optClean(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").trim().takeIf { it.isNotEmpty() }
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    private fun emulatorVersionOf(emulator: String?, fexcoreVersion: String?, box64Version: String?): String? =
        when {
            emulator.equals("box64", ignoreCase = true) -> box64Version.clean()
            emulator.equals("fexcore", ignoreCase = true) -> fexcoreVersion.clean()
            else -> fexcoreVersion.clean() ?: box64Version.clean()
        }

    fun containerInfoFromConfigs(containerId: String?, configs: JSONObject?): AiAgentModels.ContainerInfo? {
        if (configs == null) return null
        val emulator = configs.optClean("emulator")
        val driverConfig = KeyValueSet(configs.optClean("graphicsDriverConfig"))
        val dxConfig = KeyValueSet(configs.optClean("dxwrapperConfig"))
        val info = AiAgentModels.ContainerInfo(
            id = containerId.clean(),
            wineVersion = configs.optClean("wineVersion"),
            emulator = emulator,
            emulatorVersion = emulatorVersionOf(
                emulator = emulator,
                fexcoreVersion = configs.optClean("fexcoreVersion"),
                box64Version = configs.optClean("box64Version"),
            ),
            graphicsDriver = configs.optClean("graphicsDriver"),
            graphicsDriverVersion = driverConfig.get("version").clean() ?: configs.optClean("graphicsDriverVersion"),
            dxWrapper = configs.optClean("dxwrapper"),
            dxWrapperVersion = dxConfig.get("version").clean(),
            vkd3dVersion = dxConfig.get("vkd3dVersion").clean(),
            screenSize = configs.optClean("screenSize"),
        )
        return info.takeUnless { it.isEmpty }
    }

    private fun liveContainerOf(context: Context?, appId: String?): Container? {
        if (context == null || appId.isNullOrBlank()) return null
        return runCatching {
            if (ContainerUtils.hasContainer(context, appId)) ContainerUtils.getContainer(context, appId) else null
        }.getOrNull()
    }

    fun containerInfo(context: Context?, appId: String?, report: JSONObject?): AiAgentModels.ContainerInfo? {
        val live = liveContainerOf(context, appId)
        if (live != null) {
            val emulator = live.emulator.clean()
            val driverConfig = KeyValueSet(live.graphicsDriverConfig)
            val dxConfig = KeyValueSet(live.getDXWrapperConfig())
            val info = AiAgentModels.ContainerInfo(
                id = appId.clean(),
                wineVersion = live.wineVersion.clean(),
                emulator = emulator,
                emulatorVersion = emulatorVersionOf(
                    emulator = emulator,
                    fexcoreVersion = live.getFEXCoreVersion(),
                    box64Version = live.box64Version,
                ),
                graphicsDriver = live.graphicsDriver.clean(),
                graphicsDriverVersion = driverConfig.get("version").clean() ?: live.graphicsDriverVersion.clean(),
                dxWrapper = live.getDXWrapper().clean(),
                dxWrapperVersion = dxConfig.get("version").clean(),
                vkd3dVersion = dxConfig.get("vkd3dVersion").clean(),
                screenSize = live.screenSize.clean(),
            )
            if (!info.isEmpty) return info
        }
        return containerInfoFromConfigs(appId, report?.optJSONObject("configs"))
    }

    fun liveConfigsReport(context: Context?, appId: String?, gameName: String): JSONObject? {
        val live = liveContainerOf(context, appId) ?: return null
        val configs = runCatching { JSONObject(live.containerJson) }.getOrNull() ?: return null
        if (configs.length() == 0) return null
        return JSONObject().apply {
            if (!appId.isNullOrBlank()) put("appId", appId)
            if (gameName.isNotBlank()) put("gameName", gameName)
            put("configs", configs)
        }
    }

    fun deviceInfo(context: Context?): AiAgentModels.DeviceInfo {
        val gpu = context?.let { runCatching { GPUInformation.getRenderer(it) }.getOrNull() }.clean() ?: "Unknown GPU"
        val machine = runCatching { HardwareUtils.getMachineName() }.getOrNull().clean() ?: Build.MODEL.orEmpty()
        val soc = runCatching { HardwareUtils.getSOCName() }.getOrNull().clean()
        val apiLevel = Build.VERSION.SDK_INT.takeIf { it > 0 }
        val ramMb = context?.let { ctx ->
            runCatching {
                val memInfo = ActivityManager.MemoryInfo()
                (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memInfo)
                (memInfo.totalMem / (1024L * 1024L)).toInt().takeIf { it > 0 }
            }.getOrNull()
        }
        val abi = runCatching { Build.SUPPORTED_ABIS.firstOrNull().clean() }.getOrNull()
        val gpuDriver = context?.let { runCatching { GPUInformation.getVersion(it) }.getOrNull().clean() }
        // Use GPUHelper.vkGetApiVersion() to match SessionReport; never call the crashing native GPUInformation.getVulkanVersion().
        val vulkanVersion = runCatching {
            val api = GPUHelper.vkGetApiVersion()
            if (api != 0) {
                "${GPUHelper.vkVersionMajor(api)}.${GPUHelper.vkVersionMinor(api)}.${api and 0xFFF}"
            } else {
                null
            }
        }.getOrNull()
        val display = context?.let { ctx ->
            runCatching {
                val d = (ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                    ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return@runCatching null
                val mode = d.mode
                val width = mode.physicalWidth
                val height = mode.physicalHeight
                if (width <= 0 || height <= 0) return@runCatching null
                val maxRefresh = (d.supportedModes.maxOfOrNull { it.refreshRate } ?: mode.refreshRate)
                    .toDouble()
                    .takeIf { it > 0.0 && it.isFinite() }
                AiAgentModels.DisplayInfo(width = width, height = height, refreshHz = maxRefresh)
            }.getOrNull()
        }
        return AiAgentModels.DeviceInfo(
            name = machine,
            model = Build.MODEL.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            soc = soc,
            gpu = gpu,
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            apiLevel = apiLevel,
            ramMb = ramMb,
            abi = abi,
            gpuDriver = gpuDriver,
            vulkanVersion = vulkanVersion,
            display = display,
        )
    }

    fun gameInfo(
        context: Context?,
        appId: String?,
        gameName: String,
        report: JSONObject?,
    ): AiAgentModels.GameInfo {
        val cleanAppId = appId.clean()
        val source = cleanAppId?.let { GameSource.fromContainerId(it) }
        val store = source?.let { storeNameOf(it) }
        var storeAppId = if (cleanAppId != null && source != null) source.idOf(cleanAppId).clean() else null
        var version: String? = null
        var buildId: String? = null
        var branch: String? = null
        var storeLanguage: String? = null
        var storeExecutable: String? = null
        var installSize: Long? = null
        var dlc: List<AiAgentModels.DlcItem> = emptyList()

        if (cleanAppId != null && source != null) {
            val numericId = runCatching { ContainerUtils.extractGameIdFromContainerId(cleanAppId) }.getOrNull()
            when (source) {
                GameSource.STEAM -> if (numericId != null && numericId > 0) {
                    val steamApp = runCatching { SteamService.getAppInfoOf(numericId) }.getOrNull()
                    val installed = runCatching { SteamService.getInstalledApp(numericId) }.getOrNull()
                    branch = installed?.branch.clean()
                    buildId = branch?.let { b ->
                        steamApp?.branches?.get(b)?.buildId?.takeIf { it > 0L }?.toString()
                    }
                    installSize = installed?.recoveredInstallSizeBytes?.takeIf { it > 0L }
                    val installedDlcIds = installed?.dlcDepots.orEmpty().toSet()
                    val allDlcIds = (steamApp?.dlcAppIds.orEmpty() + installedDlcIds).distinct()
                    if (allDlcIds.isNotEmpty()) {
                        val dlcNames = runCatching {
                            SteamService.findSteamAppWithAppIds(allDlcIds)
                                ?.associate { it.id to it.name }
                                .orEmpty()
                        }.getOrDefault(emptyMap())
                        dlc = allDlcIds.map { id ->
                            AiAgentModels.DlcItem(
                                id = id.toString(),
                                name = dlcNames[id].clean(),
                                installed = id in installedDlcIds,
                            )
                        }
                    }
                }
                GameSource.GOG -> if (storeAppId != null) {
                    val gogGame = runCatching { GOGService.getGOGGameOf(storeAppId!!) }.getOrNull()
                    if (gogGame != null) {
                        installSize = gogGame.installSize.takeIf { it > 0L }
                        storeLanguage = gogGame.languages.firstOrNull().clean()
                        dlc = gogGame.installedDlcIds
                            .mapNotNull { it.clean() }
                            .map { AiAgentModels.DlcItem(id = it, installed = true) }
                    }
                }
                GameSource.EPIC -> if (numericId != null) {
                    val epicGame = runCatching { EpicService.getEpicGameOf(numericId) }.getOrNull()
                    if (epicGame != null) {
                        storeAppId = epicGame.catalogId.clean() ?: storeAppId
                        version = epicGame.version.clean()
                        storeExecutable = epicGame.executable.clean()
                        installSize = epicGame.installSize.takeIf { it > 0L }
                    }
                }
                GameSource.AMAZON -> if (numericId != null) {
                    val amazonGame = runCatching { AmazonService.getAmazonGameByAppId(numericId) }.getOrNull()
                    if (amazonGame != null) {
                        storeAppId = amazonGame.productId.clean() ?: storeAppId
                        version = amazonGame.versionId.clean()
                        installSize = amazonGame.installSize.takeIf { it > 0L }
                    }
                }
                GameSource.EA, GameSource.UBISOFT, GameSource.CUSTOM_GAME -> Unit
            }
        }

        val liveContainer = liveContainerOf(context, cleanAppId)
        val configs = report?.optJSONObject("configs")
        val language = liveContainer?.language.clean() ?: configs?.optClean("language") ?: storeLanguage
        val executable = liveContainer?.executablePath.clean() ?: configs?.optClean("executablePath") ?: storeExecutable
        val launchArgs = liveContainer?.execArgs.clean() ?: configs?.optClean("execArgs")

        return AiAgentModels.GameInfo(
            appId = cleanAppId,
            name = gameName,
            store = store,
            storeAppId = storeAppId,
            version = version,
            buildId = buildId,
            branch = branch,
            language = language,
            executable = executable,
            launchArgs = launchArgs,
            installSize = installSize,
            dlc = dlc,
        )
    }
}

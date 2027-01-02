package app.gamenative.ui.screen.support

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import app.gamenative.api.AiAgentModels
import app.gamenative.data.AmazonGame
import app.gamenative.data.AppInfo
import app.gamenative.data.EpicGame
import app.gamenative.data.GOGGame
import app.gamenative.data.GameSource
import app.gamenative.data.SteamApp
import app.gamenative.data.StoreGame
import app.gamenative.data.forBranch
import app.gamenative.data.windowsLaunchEntries
import app.gamenative.enums.ControllerSupport
import app.gamenative.enums.OS
import app.gamenative.enums.OSArch
import app.gamenative.enums.PathType
import app.gamenative.filedetect.GameFileDetection
import app.gamenative.service.SteamService
import app.gamenative.service.amazon.AmazonService
import app.gamenative.service.epic.EpicInstallState
import app.gamenative.service.epic.EpicService
import app.gamenative.service.gog.GOGManifestUtils
import app.gamenative.service.gog.GOGService
import app.gamenative.service.store.StoreGames
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.CustomGameScanner
import app.gamenative.utils.DepotManifestFiles
import app.gamenative.utils.GameMetadataManager
import app.gamenative.utils.HardwareUtils
import app.gamenative.utils.PeVersionReader
import com.winlator.container.Container
import com.winlator.core.GPUHelper
import com.winlator.core.GPUInformation
import com.winlator.core.KeyValueSet
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import org.json.JSONObject

object AiContextCollector {

    private val EPIC_SECRET_ARG_PREFIXES = listOf(
        "-auth_password=",
        "-auth_login=",
        "-auth_type=",
        "-epicusername=",
        "-epicuserid=",
        "-epicovt=",
    )

    internal data class StoreGameContext(
        val storeAppId: String? = null,
        val version: String? = null,
        val buildId: String? = null,
        val branch: String? = null,
        val language: String? = null,
        val executable: String? = null,
        val installSize: Long? = null,
        val dlc: List<AiAgentModels.DlcItem> = emptyList(),
        val installDir: String? = null,
        val developers: List<String> = emptyList(),
        val publishers: List<String> = emptyList(),
        val releaseDate: String? = null,
        val osList: List<String> = emptyList(),
        val controllerSupport: String? = null,
        val launchOptions: List<AiAgentModels.GameLaunchOption> = emptyList(),
        val depots: List<AiAgentModels.GameDepotInfo> = emptyList(),
        val installScripts: List<String> = emptyList(),
        val prerequisites: List<String> = emptyList(),
        val cloudSaves: AiAgentModels.GameCloudSaveInfo? = null,
        val drmHints: List<String> = emptyList(),
    )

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

    private fun String?.normalizeRelPath(): String? =
        clean()?.replace('\\', '/')?.removePrefix("./")?.trimStart('/')?.takeIf { it.isNotEmpty() }

    internal fun sanitizeInstallDirName(raw: String?): String? {
        val trimmed = raw.clean()?.replace('\\', '/') ?: return null
        if (trimmed.startsWith("/") || trimmed.contains(':') || trimmed.contains("..")) return null
        return trimmed.trimEnd('/').takeIf { it.isNotEmpty() }
    }

    internal fun formatEpochDate(epoch: Long?): String? {
        if (epoch == null || epoch <= 0L) return null
        val seconds = if (epoch > 100_000_000_000L) epoch / 1000L else epoch
        return runCatching {
            Instant.ofEpochSecond(seconds).atOffset(ZoneOffset.UTC).toLocalDate().toString()
        }.getOrNull()
    }

    internal fun stripEpicRuntimeSecrets(rawArgs: String?): String? {
        val trimmed = rawArgs.clean() ?: return null
        val kept = trimmed.split(Regex("\\s+")).filter { token ->
            val lower = token.lowercase(Locale.ROOT)
            EPIC_SECRET_ARG_PREFIXES.none { lower.startsWith(it) }
        }
        return kept.joinToString(" ").clean()
    }

    internal fun peArchName(info: PeVersionReader.Info): String? = when {
        info.hybrid -> "arm64ec"
        info.machine == PeVersionReader.MACHINE_AMD64 -> "x64"
        info.machine == PeVersionReader.MACHINE_I386 -> "x86"
        info.machine == PeVersionReader.MACHINE_ARM64 -> "arm64"
        else -> null
    }

    internal fun peVersionString(info: PeVersionReader.Info): String? {
        info.strings["FileVersion"].clean()?.let { return it }
        info.strings["ProductVersion"].clean()?.let { return it }
        val packed = info.fileVersion?.takeIf { it != 0L } ?: return null
        val a = (packed ushr 48) and 0xFFFF
        val b = (packed ushr 32) and 0xFFFF
        val c = (packed ushr 16) and 0xFFFF
        val d = packed and 0xFFFF
        return "$a.$b.$c.$d"
    }

    internal fun parseDetectedTech(jsonText: String?): AiAgentModels.ClientDetectedTech? {
        val text = jsonText.clean() ?: return null
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return null
        fun readStrings(vararg keys: String): List<String> {
            for (key in keys) {
                val arr = obj.optJSONArray(key) ?: continue
                val items = buildList {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).clean()?.let(::add)
                    }
                }
                if (items.isNotEmpty()) return items
            }
            return emptyList()
        }
        val bitness = if (obj.has("bitness") && !obj.isNull("bitness")) {
            obj.optInt("bitness", 0).takeIf { it > 0 }
        } else {
            null
        }
        val tech = AiAgentModels.ClientDetectedTech(
            engines = readStrings("engines"),
            antiCheats = readStrings("anticheat", "anti_cheats"),
            sdks = readStrings("sdks"),
            launchers = readStrings("launchers"),
            emulators = readStrings("emulators"),
            bitness = bitness,
        )
        return tech.takeUnless { it.isEmpty }
    }

    internal fun resolveExeInside(installDir: File, executable: String): File? {
        val raw = executable.clean() ?: return null
        if (ContainerUtils.isAbsoluteWindowsPath(raw) || raw.startsWith("/")) return null
        val segments = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        var current = installDir
        for (segment in segments) {
            val exact = File(current, segment)
            current = if (exact.exists()) {
                exact
            } else {
                current.listFiles()?.firstOrNull { it.name.equals(segment, ignoreCase = true) } ?: return null
            }
        }
        if (!current.isFile) return null
        val rootCanonical = runCatching { installDir.canonicalPath }.getOrNull() ?: return null
        val fileCanonical = runCatching { current.canonicalPath }.getOrNull() ?: return null
        return current.takeIf { fileCanonical.startsWith(rootCanonical + File.separator) }
    }

    internal fun collectSteamContext(
        steamApp: SteamApp?,
        installed: AppInfo?,
        installedManifests: Map<Int, ULong>,
        dlcNames: Map<Int, String> = emptyMap(),
    ): StoreGameContext {
        val branch = installed?.branch.clean()
        val effectiveBranch = branch ?: "public"
        val buildId = steamApp?.branches?.get(effectiveBranch)?.buildId?.takeIf { it > 0L }?.toString()
            ?: steamApp?.branches?.get("public")?.buildId?.takeIf { it > 0L }?.toString()
        val installDirName = sanitizeInstallDirName(
            steamApp?.config?.installDir.clean() ?: steamApp?.installDir.clean(),
        )

        val eligibleLaunches = steamApp?.config?.launch.orEmpty().forBranch { effectiveBranch }
        val launchOptions = eligibleLaunches.mapNotNull { entry ->
            val exe = entry.executable.normalizeRelPath() ?: return@mapNotNull null
            val osListStr = entry.configOS
                .filter { it != OS.none }
                .takeIf { it.isNotEmpty() }
                ?.joinToString(",") { it.name.lowercase(Locale.ROOT) }
            AiAgentModels.GameLaunchOption(
                id = entry.option.takeIf { it >= 0 }?.toString(),
                description = entry.description.clean(),
                executable = exe,
                arguments = entry.arguments.clean(),
                workingDir = entry.workingDir.normalizeRelPath(),
                type = entry.type.clean(),
                osList = osListStr,
                osArch = entry.configArch.takeIf { it != OSArch.Unknown }?.keyValName,
            )
        }
        val fallbackExe = steamApp?.config?.launch.orEmpty()
            .windowsLaunchEntries { effectiveBranch }
            .firstOrNull()
            ?.executable
            .normalizeRelPath()

        val installedDepotIds = installedManifests.keys + installed?.downloadedDepots.orEmpty().toSet()
        val seenDepots = linkedSetOf<Int>()
        val depots = buildList {
            steamApp?.depots.orEmpty().entries.sortedBy { it.key }.forEach { (depotId, info) ->
                seenDepots += depotId
                val mi = info.manifests[effectiveBranch]
                    ?: info.encryptedManifests[effectiveBranch]
                    ?: info.manifests["public"]
                    ?: info.encryptedManifests["public"]
                val gidStr = installedManifests[depotId]?.toString()
                    ?: mi?.gid?.takeIf { it != 0L }?.toULong()?.toString()
                val osListStr = info.osList
                    .filter { it != OS.none }
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(",") { it.name.lowercase(Locale.ROOT) }
                add(
                    AiAgentModels.GameDepotInfo(
                        depotId = depotId.toString(),
                        manifestGid = gidStr,
                        size = mi?.size?.takeIf { it > 0L },
                        download = mi?.download?.takeIf { it > 0L },
                        osList = osListStr,
                        osArch = info.osArch.takeIf { it != OSArch.Unknown }?.keyValName,
                        language = info.language.clean(),
                        dlcAppId = info.dlcAppId.takeIf { it != SteamService.INVALID_APP_ID && it > 0 }?.toString(),
                        depotFromApp = info.depotFromApp.takeIf { it != SteamService.INVALID_APP_ID && it > 0 }?.toString(),
                        sharedInstall = info.sharedInstall.takeIf { it },
                        installed = depotId in installedDepotIds,
                    ),
                )
            }
            installedManifests.entries.sortedBy { it.key }.forEach { (depotId, gid) ->
                if (depotId !in seenDepots) {
                    add(
                        AiAgentModels.GameDepotInfo(
                            depotId = depotId.toString(),
                            manifestGid = gid.toString(),
                            installed = true,
                        ),
                    )
                }
            }
        }

        val installedDepotSizeSum = depots
            .filter { it.installed == true }
            .sumOf { it.size ?: 0L }
            .takeIf { it > 0L }
        val installSize = installed?.recoveredInstallSizeBytes?.takeIf { it > 0L } ?: installedDepotSizeSum

        val savePaths = steamApp?.ufs?.saveFilePatterns.orEmpty().mapNotNull { pattern ->
            val savePath = AiAgentModels.GameSavePath(
                root = pattern.root.takeIf { it != PathType.None }?.name,
                path = pattern.path.replace('\\', '/').clean(),
                pattern = pattern.pattern.clean(),
                recursive = if (pattern.recursive != 0) true else null,
            )
            savePath.takeUnless { it.isEmpty }
        }
        val cloudSaves = savePaths.takeIf { it.isNotEmpty() }?.let { AiAgentModels.GameCloudSaveInfo(it) }

        val installedDlcIds = installed?.dlcDepots.orEmpty().toSet()
        val allDlcIds = (steamApp?.dlcAppIds.orEmpty() + installedDlcIds).distinct()
        val dlc = allDlcIds.map { id ->
            AiAgentModels.DlcItem(
                id = id.toString(),
                name = dlcNames[id].clean(),
                installed = id in installedDlcIds,
            )
        }

        val osList = steamApp?.osList.orEmpty()
            .filter { it != OS.none }
            .map { it.name.lowercase(Locale.ROOT) }
        val controllerSupport = steamApp?.controllerSupport
            ?.takeIf { it != ControllerSupport.none }
            ?.name
            ?.lowercase(Locale.ROOT)

        return StoreGameContext(
            buildId = buildId,
            branch = branch,
            executable = fallbackExe,
            installSize = installSize,
            dlc = dlc,
            installDir = installDirName,
            developers = steamApp?.developer.clean()?.let(::listOf).orEmpty(),
            publishers = steamApp?.publisher.clean()?.let(::listOf).orEmpty(),
            releaseDate = formatEpochDate(steamApp?.releaseDate),
            osList = osList,
            controllerSupport = controllerSupport,
            launchOptions = launchOptions,
            depots = depots,
            installScripts = steamApp?.installScript.normalizeRelPath()?.let(::listOf).orEmpty(),
            cloudSaves = cloudSaves,
            drmHints = if (steamApp?.thirdPartyCdKey == true) listOf("third_party_cd_key") else emptyList(),
        )
    }

    internal fun collectGogContext(
        gogGame: GOGGame?,
        installDir: File?,
        storeAppId: String?,
    ): StoreGameContext {
        val manifest = installDir?.let { runCatching { GOGManifestUtils.readLocalManifest(it) }.getOrNull() }
        val infoFiles = installDir?.listFiles()?.filter { GOGManifestUtils.isInfoFile(it) }.orEmpty()
        val baseInfoFile = GOGManifestUtils.selectBaseInfoFile(infoFiles, storeAppId ?: gogGame?.id)
        val baseInfoJson = baseInfoFile?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

        var primaryExe: String? = null
        val launchOptions = buildList {
            val playTasks = baseInfoJson?.optJSONArray("playTasks") ?: return@buildList
            for (i in 0 until playTasks.length()) {
                val task = playTasks.optJSONObject(i) ?: continue
                if (task.optString("type").equals("URLTask", ignoreCase = true)) continue
                val exe = task.optClean("path").normalizeRelPath() ?: continue
                val isPrimary = task.optBoolean("isPrimary", false)
                if (isPrimary && primaryExe == null) primaryExe = exe
                add(
                    AiAgentModels.GameLaunchOption(
                        id = if (isPrimary) "primary" else i.toString(),
                        description = task.optClean("name"),
                        executable = exe,
                        arguments = task.optClean("arguments"),
                        workingDir = task.optClean("workingDir").normalizeRelPath(),
                        type = task.optClean("category") ?: task.optClean("type"),
                    ),
                )
            }
        }
        val fallbackExe = primaryExe ?: launchOptions.firstOrNull()?.executable

        val baseId = storeAppId ?: gogGame?.id?.clean()
        val diskDlcIds = installDir?.let { runCatching { GOGManifestUtils.infoFileProductIds(it) }.getOrNull() }
            .orEmpty()
            .filter { it != baseId }
        val dlcIds = (gogGame?.installedDlcIds.orEmpty().mapNotNull { it.clean() } + diskDlcIds).distinct()
        val dlc = dlcIds.map { AiAgentModels.DlcItem(id = it, installed = true) }

        val prerequisites = installDir?.let { runCatching { GOGManifestUtils.readDependencies(it) }.getOrNull() }.orEmpty()

        return StoreGameContext(
            version = manifest?.optClean("versionName"),
            buildId = manifest?.optClean(GOGManifestUtils.KEY_BUILD_ID),
            branch = manifest?.optClean(GOGManifestUtils.KEY_BRANCH),
            language = manifest?.optClean("language") ?: gogGame?.languages?.firstOrNull().clean(),
            executable = fallbackExe,
            installSize = gogGame?.installSize?.takeIf { it > 0L },
            dlc = dlc,
            developers = gogGame?.developer.clean()?.let(::listOf).orEmpty(),
            publishers = gogGame?.publisher.clean()?.let(::listOf).orEmpty(),
            releaseDate = gogGame?.releaseDate.clean(),
            launchOptions = launchOptions,
            prerequisites = prerequisites,
        )
    }

    internal fun collectEpicContext(
        epicGame: EpicGame?,
        installDir: File?,
        installState: EpicInstallState?,
        localDlcs: List<EpicGame> = emptyList(),
    ): StoreGameContext {
        val launchExe = installDir?.let { installState?.launchExecutable(it) }.normalizeRelPath()
            ?: installState?.launchExe.normalizeRelPath()
            ?: epicGame?.executable.normalizeRelPath()
        val staticArgs = stripEpicRuntimeSecrets(installState?.launchCommand)
        val launchOptions = if (launchExe != null) {
            listOf(AiAgentModels.GameLaunchOption(executable = launchExe, arguments = staticArgs))
        } else {
            emptyList()
        }

        val prerequisites = (installState?.prereqIds.orEmpty() + listOfNotNull(installState?.prereqName.clean()))
            .mapNotNull { it.clean() }
            .distinct()

        val cloudSaves = epicGame?.saveFolder?.replace('\\', '/').clean()?.let { folder ->
            AiAgentModels.GameCloudSaveInfo(listOf(AiAgentModels.GameSavePath(path = folder)))
        }

        val drmHints = buildList {
            if (epicGame != null) {
                if (epicGame.requiresOT) add("requires_online_token")
                if (!epicGame.canRunOffline) add("offline_unsupported")
                epicGame.thirdPartyManagedApp.clean()?.let { add("third_party_managed:$it") }
                if (epicGame.isEAManaged) add("ea_managed")
                if (epicGame.requiresOrigin) add("requires_origin")
                if (epicGame.requiresUbisoft) add("requires_ubisoft")
                if (epicGame.eosAppId.isNotBlank()) add("eos_sdk")
            }
        }

        val dlcById = linkedMapOf<String, AiAgentModels.DlcItem>()
        installState?.dlcVersions?.keys.orEmpty().forEach { id ->
            id.clean()?.let { dlcById[it] = AiAgentModels.DlcItem(id = it, installed = true) }
        }
        localDlcs.forEach { row ->
            val id = row.catalogId.clean() ?: row.appName.clean() ?: return@forEach
            val existing = dlcById[id]
            dlcById[id] = AiAgentModels.DlcItem(
                id = id,
                name = row.title.clean() ?: existing?.name,
                installed = existing?.installed == true || row.isInstalled,
            )
        }

        return StoreGameContext(
            storeAppId = epicGame?.catalogId.clean(),
            version = epicGame?.version.clean(),
            buildId = installState?.buildVersion.clean(),
            language = installState?.language.clean(),
            executable = launchExe,
            installSize = epicGame?.installSize?.takeIf { it > 0L },
            dlc = dlcById.values.toList(),
            developers = epicGame?.developer.clean()?.let(::listOf).orEmpty(),
            publishers = epicGame?.publisher.clean()?.let(::listOf).orEmpty(),
            releaseDate = epicGame?.releaseDate.clean(),
            launchOptions = launchOptions,
            installScripts = installState?.prereqPath.normalizeRelPath()?.let(::listOf).orEmpty(),
            prerequisites = prerequisites,
            cloudSaves = cloudSaves,
            drmHints = drmHints,
        )
    }

    internal fun collectAmazonContext(
        amazonGame: AmazonGame?,
        installDir: File?,
    ): StoreGameContext {
        val fuelJson = installDir?.let { dir ->
            val file = File(dir, "fuel.json")
            if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrNull() else null
        }
        val main = fuelJson?.optJSONObject("Main")
        val fuelCmd = main?.optClean("Command").normalizeRelPath()
        val fuelArgs = main?.optJSONArray("Args")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).clean() }.joinToString(" ").clean()
        }
        val fuelWorkDir = main?.optClean("WorkingSubdirOverride").normalizeRelPath()
        val launchOptions = if (fuelCmd != null) {
            listOf(
                AiAgentModels.GameLaunchOption(
                    executable = fuelCmd,
                    arguments = fuelArgs,
                    workingDir = fuelWorkDir,
                ),
            )
        } else {
            emptyList()
        }

        return StoreGameContext(
            storeAppId = amazonGame?.productId.clean(),
            version = amazonGame?.versionId.clean(),
            executable = fuelCmd,
            installSize = amazonGame?.installSize?.takeIf { it > 0L },
            developers = amazonGame?.developer.clean()?.let(::listOf).orEmpty(),
            publishers = amazonGame?.publisher.clean()?.let(::listOf).orEmpty(),
            releaseDate = amazonGame?.releaseDate.clean(),
            launchOptions = launchOptions,
        )
    }

    internal fun collectStoreGameContext(
        storeGame: StoreGame?,
        executable: String?,
    ): StoreGameContext = StoreGameContext(
        storeAppId = storeGame?.productId.clean(),
        version = storeGame?.installedVersion.clean() ?: storeGame?.latestVersion.clean(),
        executable = executable.normalizeRelPath(),
        installSize = storeGame?.installSize?.takeIf { it > 0L },
        developers = storeGame?.developer.clean()?.let(::listOf).orEmpty(),
        releaseDate = storeGame?.releaseDate.clean(),
    )

    internal fun collectCustomGameContext(
        installDir: File?,
        launchExecutable: String? = null,
    ): StoreGameContext {
        val metadata = installDir?.let { runCatching { GameMetadataManager.read(it) }.getOrNull() }
        val fallbackExe = launchExecutable.normalizeRelPath()
            ?: installDir?.let { runCatching { CustomGameScanner.findUniqueExeRelativeToFolder(it) }.getOrNull() }.normalizeRelPath()
        return StoreGameContext(
            executable = fallbackExe,
            releaseDate = formatEpochDate(metadata?.releaseDate),
        )
    }

    internal fun enrichFromLocalDisk(
        base: AiAgentModels.GameInfo,
        installDir: File?,
        fileDetectionJson: String?,
    ): AiAgentModels.GameInfo {
        var version = base.version.clean()
        var exeArch = base.exeArch.clean()

        val exeRel = base.executable.clean()
        if (installDir != null && installDir.isDirectory && exeRel != null) {
            val exeFile = resolveExeInside(installDir, exeRel)
            val peInfo = exeFile?.let { runCatching { PeVersionReader.read(it) }.getOrNull() }
            if (peInfo != null) {
                if (version == null) version = peVersionString(peInfo)
                if (exeArch == null) exeArch = peArchName(peInfo)
            }
        }

        val detectedTech = base.detectedTech?.takeUnless { it.isEmpty } ?: parseDetectedTech(fileDetectionJson)
        if (exeArch == null) {
            exeArch = when (detectedTech?.bitness) {
                64 -> "x64"
                32 -> "x86"
                else -> null
            }
        }

        return base.copy(
            version = version,
            exeArch = exeArch,
            detectedTech = detectedTech,
        )
    }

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
        val initialStoreAppId = if (cleanAppId != null && source != null) source.idOf(cleanAppId).clean() else null
        val liveContainer = liveContainerOf(context, cleanAppId)
        var resolvedInstallDir = if (context != null && cleanAppId != null) {
            runCatching { SupportGameFiles.installRoot(context, cleanAppId) }.getOrNull()
        } else {
            null
        }

        val storeCtx = if (cleanAppId != null && source != null) {
            val numericId = runCatching { ContainerUtils.extractGameIdFromContainerId(cleanAppId) }.getOrNull()
            when (source) {
                GameSource.STEAM -> if (numericId != null && numericId > 0) {
                    val steamApp = runCatching { SteamService.getAppInfoOf(numericId) }.getOrNull()
                    val installed = runCatching { SteamService.getInstalledApp(numericId) }.getOrNull()
                    val steamDir = resolvedInstallDir
                        ?: runCatching { SteamService.getAppDirPath(numericId) }.getOrNull()
                            ?.takeIf { it.isNotEmpty() }
                            ?.let(::File)
                            ?.takeIf { it.isDirectory }
                    resolvedInstallDir = steamDir
                    val manifests = steamDir?.let { dir ->
                        runCatching { DepotManifestFiles.installedManifests(dir.absolutePath) }.getOrDefault(emptyMap())
                    }.orEmpty()
                    val allDlcIds = (steamApp?.dlcAppIds.orEmpty() + installed?.dlcDepots.orEmpty()).distinct()
                    val dlcNames = if (allDlcIds.isNotEmpty()) {
                        runCatching {
                            SteamService.findSteamAppWithAppIds(allDlcIds)
                                ?.associate { it.id to it.name }
                                .orEmpty()
                        }.getOrDefault(emptyMap())
                    } else {
                        emptyMap()
                    }
                    collectSteamContext(steamApp, installed, manifests, dlcNames)
                } else {
                    StoreGameContext()
                }
                GameSource.GOG -> if (initialStoreAppId != null) {
                    val gogGame = runCatching { GOGService.getGOGGameOf(initialStoreAppId) }.getOrNull()
                    val gogDir = resolvedInstallDir
                        ?: gogGame?.installPath?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory }
                    resolvedInstallDir = gogDir
                    collectGogContext(gogGame, gogDir, initialStoreAppId)
                } else {
                    StoreGameContext()
                }
                GameSource.EPIC -> if (numericId != null) {
                    val epicGame = runCatching { EpicService.getEpicGameOf(numericId) }.getOrNull()
                    val epicDir = resolvedInstallDir
                        ?: epicGame?.installPath?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory }
                    resolvedInstallDir = epicDir
                    val installState = epicDir?.let { runCatching { EpicInstallState.read(it.absolutePath) }.getOrNull() }
                    val localDlcs = runCatching { EpicService.getDLCForGame(numericId) }.getOrDefault(emptyList())
                    collectEpicContext(epicGame, epicDir, installState, localDlcs)
                } else {
                    StoreGameContext()
                }
                GameSource.AMAZON -> if (numericId != null) {
                    val amazonGame = runCatching { AmazonService.getAmazonGameByAppId(numericId) }.getOrNull()
                    val amazonDir = resolvedInstallDir
                        ?: amazonGame?.installPath?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory }
                    resolvedInstallDir = amazonDir
                    collectAmazonContext(amazonGame, amazonDir)
                } else {
                    StoreGameContext()
                }
                GameSource.EA, GameSource.UBISOFT -> if (numericId != null) {
                    val storeGame = runCatching { StoreGames.game(numericId) }.getOrNull()
                    if (resolvedInstallDir == null) {
                        resolvedInstallDir = storeGame?.installPath
                            ?.takeIf { it.isNotEmpty() }
                            ?.let(::File)
                            ?.takeIf { it.isDirectory }
                    }
                    val exe = runCatching { StoreGames.executable(numericId) }.getOrNull()
                    collectStoreGameContext(storeGame, exe)
                } else {
                    StoreGameContext()
                }
                GameSource.CUSTOM_GAME -> {
                    val customDir = resolvedInstallDir
                        ?: runCatching { CustomGameScanner.getFolderPathFromAppId(cleanAppId) }.getOrNull()
                            ?.takeIf { it.isNotEmpty() }
                            ?.let(::File)
                            ?.takeIf { it.isDirectory }
                    resolvedInstallDir = customDir
                    val customExe = liveContainer?.let {
                        runCatching { CustomGameScanner.getLaunchExecutable(it) }.getOrNull()
                    }
                    collectCustomGameContext(customDir, customExe)
                }
            }
        } else {
            StoreGameContext()
        }

        val configs = report?.optJSONObject("configs")
        val language = liveContainer?.language.clean() ?: configs?.optClean("language") ?: storeCtx.language
        val executable = liveContainer?.executablePath.clean() ?: configs?.optClean("executablePath") ?: storeCtx.executable
        val launchArgs = liveContainer?.execArgs.clean() ?: configs?.optClean("execArgs")

        val base = AiAgentModels.GameInfo(
            appId = cleanAppId,
            name = gameName,
            store = store,
            storeAppId = storeCtx.storeAppId ?: initialStoreAppId,
            version = storeCtx.version,
            buildId = storeCtx.buildId,
            branch = storeCtx.branch,
            language = language,
            executable = executable,
            launchArgs = launchArgs,
            installSize = storeCtx.installSize,
            dlc = storeCtx.dlc,
            installDir = storeCtx.installDir,
            developers = storeCtx.developers,
            publishers = storeCtx.publishers,
            releaseDate = storeCtx.releaseDate,
            osList = storeCtx.osList,
            controllerSupport = storeCtx.controllerSupport,
            launchOptions = storeCtx.launchOptions,
            depots = storeCtx.depots,
            installScripts = storeCtx.installScripts,
            prerequisites = storeCtx.prerequisites,
            cloudSaves = storeCtx.cloudSaves,
            drmHints = storeCtx.drmHints,
        )

        val detectionJson = liveContainer?.getSessionMetadata(GameFileDetection.METADATA_KEY).clean()
            ?: liveContainer?.rootDir?.let { root ->
                runCatching { File(root, "file_detection.json").takeIf(File::isFile)?.readText() }.getOrNull()
            }.clean()

        return enrichFromLocalDisk(base, resolvedInstallDir, detectionJson)
    }
}

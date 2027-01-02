package app.gamenative.ui.screen.support

import android.app.Application
import app.gamenative.api.AiAgentModels
import app.gamenative.data.AmazonGame
import app.gamenative.data.AppInfo
import app.gamenative.data.BranchInfo
import app.gamenative.data.ConfigInfo
import app.gamenative.data.DepotInfo
import app.gamenative.data.EpicGame
import app.gamenative.data.GOGGame
import app.gamenative.data.LaunchInfo
import app.gamenative.data.ManifestInfo
import app.gamenative.data.SaveFilePattern
import app.gamenative.data.SteamApp
import app.gamenative.data.StoreGame
import app.gamenative.data.UFS
import app.gamenative.enums.ControllerSupport
import app.gamenative.enums.OS
import app.gamenative.enums.OSArch
import app.gamenative.enums.PathType
import app.gamenative.service.SteamService
import app.gamenative.service.epic.EpicInstallState
import app.gamenative.service.gog.GOGManifestUtils
import app.gamenative.utils.GameMetadata
import app.gamenative.utils.GameMetadataManager
import app.gamenative.utils.PeVersionReader
import app.gamenative.utils.SyntheticPe
import `in`.dragonbra.javasteam.enums.EDepotFileFlag
import `in`.dragonbra.javasteam.types.ChunkData
import `in`.dragonbra.javasteam.types.DepotManifest
import `in`.dragonbra.javasteam.types.FileData
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.EnumSet
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GameInventoryCollectorTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("gn-game-inv-test").toFile()
        GameInventoryCollector.clearCacheForTest()
    }

    @After
    fun tearDown() {
        GameInventoryCollector.clearCacheForTest()
        tempDir.deleteRecursively()
    }

    @Test
    fun sanitizeRelativePathNormalizesSlashesAndRejectsUnsafeOrHostPaths() {
        assertEquals("Game/eldenring.exe", GameInventoryCollector.sanitizeRelativePath("Game\\eldenring.exe"))
        assertEquals("bin/x64/game.exe", GameInventoryCollector.sanitizeRelativePath("/bin/x64/game.exe"))

        assertNull(GameInventoryCollector.sanitizeRelativePath(""))
        assertNull(GameInventoryCollector.sanitizeRelativePath("   "))
        assertNull(GameInventoryCollector.sanitizeRelativePath("../escape.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("Game/../escape.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("./game.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("Game//game.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("/storage/emulated/0/Games/foo.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("/data/user/0/app.gamenative/files/foo.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("C:\\Games\\foo.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("Game/bad\u0000name.exe"))
        assertNull(GameInventoryCollector.sanitizeRelativePath(".gamenative-patch/backup.dll"))
        assertNull(GameInventoryCollector.sanitizeRelativePath(".DepotDownloader/completed/1_2.manifest"))
        assertNull(GameInventoryCollector.sanitizeRelativePath("a".repeat(513)))
    }

    @Test
    fun collectFromSteamManifestsReadsDecryptedCompletedManifestsAndSkipsDirectories() {
        val completed = File(tempDir, ".DepotDownloader/completed").apply { mkdirs() }
        val manifest = DepotManifest().apply {
            depotID = 1245621
            manifestGID = 987654321L
            files = ArrayList(
                listOf(
                    FileData(
                        "Game",
                        ByteArray(20),
                        mutableListOf<ChunkData>(),
                        EnumSet.of(EDepotFileFlag.Directory),
                        0L,
                        ByteArray(20),
                        "",
                    ),
                    FileData(
                        "Game\\eldenring.exe",
                        ByteArray(20),
                        mutableListOf<ChunkData>(),
                        EnumSet.of(EDepotFileFlag.Executable),
                        95123456L,
                        ByteArray(20),
                        "",
                    ),
                    FileData(
                        "Game\\oo2core_6_win64.dll",
                        ByteArray(20),
                        mutableListOf<ChunkData>(),
                        EnumSet.noneOf(EDepotFileFlag::class.java),
                        1024000L,
                        ByteArray(20),
                        "",
                    ),
                ),
            )
        }
        manifest.saveToFile(File(completed, "1245621_987654321.manifest").absolutePath)

        val inv = GameInventoryCollector.collectFromSteamManifests(
            installDir = tempDir,
            appId = "1245620",
            buildId = "14820311",
            branch = "public",
        )
        assertNotNull(inv)
        assertEquals(GameInventoryCollector.SOURCE_STEAM_MANIFEST, inv!!.source)
        assertEquals("steam", inv.store)
        assertEquals("1245620", inv.appId)
        assertEquals("14820311", inv.buildId)
        assertEquals("public", inv.branch)
        assertEquals(2, inv.totalFiles)
        assertFalse(inv.truncated)
        assertEquals(1, inv.depots.size)
        assertEquals("1245621", inv.depots.single().depotId)
        assertEquals("987654321", inv.depots.single().manifestGid)
        assertEquals(2, inv.depots.single().fileCount)

        val exeEntry = inv.files.first { it.path == "Game/eldenring.exe" }
        assertEquals(95123456L, exeEntry.size)
        assertEquals("1245621", exeEntry.depotId)
        assertEquals(EDepotFileFlag.Executable.code(), exeEntry.flags)
    }

    @Test
    fun collectFromGogFilesReadsRecordedListWithoutStatingFilesAndSanitizes() {
        GOGManifestUtils.writeRecordedFiles(
            installDir = tempDir,
            buildId = "54321098",
            generation = 2,
            language = "en-US",
            productIds = setOf("1207658924"),
            files = listOf(
                "bin\\x64\\witcher3.exe",
                "content/patch0/bundles/blob0.bundle",
                "../outside.dll",
                "/storage/emulated/0/secret.txt",
            ),
        )

        val inv = GameInventoryCollector.collectFromGogFiles(tempDir, appId = "1207658924")
        assertNotNull(inv)
        assertEquals(GameInventoryCollector.SOURCE_GOG_MANIFEST, inv!!.source)
        assertEquals("gog", inv.store)
        assertEquals("54321098", inv.buildId)
        assertEquals(2, inv.totalFiles)
        assertFalse(inv.truncated)
        assertEquals(listOf("bin/x64/witcher3.exe", "content/patch0/bundles/blob0.bundle"), inv.files.map { it.path })
        assertTrue(inv.files.all { it.size == null })
    }

    @Test
    fun collectFromAmazonManifestFileParsesProtobufPathsAndSizes() {
        val protoFile = File(tempDir, "amzn1.adg.product.test.proto").apply {
            writeBytes(
                buildAmazonManifest(
                    listOf(
                        "bin\\game.exe" to 4096L,
                        "data\\levels.pak" to 8192L,
                    ),
                ),
            )
        }

        val inv = GameInventoryCollector.collectFromAmazonManifestFile(protoFile, appId = "amzn1.adg.product.test")
        assertNotNull(inv)
        assertEquals(GameInventoryCollector.SOURCE_AMAZON_MANIFEST, inv!!.source)
        assertEquals("amazon", inv.store)
        assertEquals(2, inv.totalFiles)
        assertFalse(inv.truncated)
        assertEquals("bin/game.exe", inv.files[0].path)
        assertEquals(4096L, inv.files[0].size)
        assertEquals("data/levels.pak", inv.files[1].path)
        assertEquals(8192L, inv.files[1].size)
    }

    @Test
    fun scanInstallDirectoryEnforcesCapDepthExclusionsAndGzipRoundTrip() {
        File(tempDir, "Game.exe").writeBytes(ByteArray(128))
        File(tempDir, "bin/core.dll").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(64)) }
        File(tempDir, "a/b/c/d/e/f/too_deep.txt").apply { parentFile!!.mkdirs(); writeText("deep") }
        File(tempDir, ".gamenative-patch/hidden.dll").apply { parentFile!!.mkdirs(); writeText("skip") }
        File(tempDir, ".DepotDownloader/completed/1_2.manifest").apply { parentFile!!.mkdirs(); writeText("skip") }
        val targetOutside = Files.createTempFile("gn-outside-", ".txt").toFile().apply { deleteOnExit() }
        runCatching { Files.createSymbolicLink(File(tempDir, "link.txt").toPath(), targetOutside.toPath()) }

        val full = GameInventoryCollector.scanInstallDirectory(
            installDir = tempDir,
            store = "epic",
            appId = "catalog-1",
            maxDepth = 3,
        )
        assertNotNull(full)
        assertEquals(GameInventoryCollector.SOURCE_INSTALL_DIR_SCAN, full!!.source)
        assertEquals(listOf("Game.exe", "bin/core.dll"), full.files.map { it.path })
        assertFalse(full.truncated)

        // Verify truncation cap
        val capped = GameInventoryCollector.scanInstallDirectory(
            installDir = tempDir,
            store = "epic",
            appId = "catalog-1",
            maxFiles = 1,
            maxDepth = 3,
        )!!
        assertTrue(capped.truncated)
        assertEquals(1, capped.files.size)
        assertTrue(capped.totalFiles >= 2)

        // Verify gzip atomic write & JSON wire contract
        val gzOut = File(tempDir, "out/game_files.json.gz")
        GameInventoryCollector.writeGzipInventory(full, gzOut)
        assertTrue(gzOut.isFile && gzOut.length() > 0L)
        val decoded = GZIPInputStream(gzOut.inputStream()).use {
            JSONObject(it.readBytes().toString(StandardCharsets.UTF_8))
        }
        assertEquals("install_dir_scan", decoded.getString("source"))
        assertEquals("epic", decoded.getString("store"))
        assertEquals("catalog-1", decoded.getString("app_id"))
        assertEquals(2, decoded.getInt("total_files"))
        assertFalse(decoded.getBoolean("truncated"))
        assertEquals(2, decoded.getJSONArray("files").length())
        assertEquals("Game.exe", decoded.getJSONArray("files").getJSONObject(0).getString("path"))
    }

    @Test
    fun collectSteamContextExtractsRichMetadataDepotsLaunchesAndCloudSaves() {
        val steamApp = SteamApp(
            id = 1245620,
            name = "ELDEN RING",
            osList = EnumSet.of(OS.windows),
            releaseDate = 1645747200L,
            controllerSupport = ControllerSupport.full,
            developer = "FromSoftware, Inc.",
            publisher = "Bandai Namco Entertainment",
            dlcAppIds = listOf(2778580),
            installScript = "installscript.vdf",
            thirdPartyCdKey = true,
            branches = mapOf("public" to BranchInfo(name = "public", buildId = 14820311L, pwdRequired = false, timeUpdated = java.util.Date(0))),
            depots = mapOf(
                1245621 to DepotInfo(
                    depotId = 1245621,
                    dlcAppId = SteamService.INVALID_APP_ID,
                    depotFromApp = SteamService.INVALID_APP_ID,
                    sharedInstall = false,
                    osList = EnumSet.of(OS.windows),
                    osArch = OSArch.Arch64,
                    manifests = mapOf("public" to ManifestInfo("public", 111L, 50_000_000_000L, 30_000_000_000L)),
                    encryptedManifests = emptyMap(),
                    language = "english",
                ),
            ),
            config = ConfigInfo(
                installDir = "ELDEN RING",
                launch = listOf(
                    LaunchInfo(
                        executable = "Game\\start_protected_game.exe",
                        workingDir = "Game",
                        description = "Play ELDEN RING",
                        type = "default",
                        configOS = EnumSet.of(OS.windows),
                        configArch = OSArch.Arch64,
                        arguments = "-eac-launcher",
                        option = 0,
                    ),
                    LaunchInfo(
                        executable = "Game\\beta.exe",
                        workingDir = "Game",
                        description = "Beta only",
                        type = "default",
                        configOS = EnumSet.of(OS.windows),
                        configArch = OSArch.Arch64,
                        option = 1,
                        betaKey = "internal-beta",
                    ),
                ),
            ),
            ufs = UFS(
                saveFilePatterns = listOf(
                    SaveFilePattern(
                        root = PathType.WinAppDataRoaming,
                        path = "EldenRing\\{64BitSteamID}",
                        pattern = "*.sl2",
                        recursive = 1,
                    ),
                ),
            ),
        )
        val installed = AppInfo(
            id = 1245620,
            isDownloaded = true,
            downloadedDepots = listOf(1245621),
            dlcDepots = listOf(2778580),
            branch = "public",
            recoveredInstallSizeBytes = 0L,
        )

        val ctx = AiContextCollector.collectSteamContext(
            steamApp = steamApp,
            installed = installed,
            installedManifests = mapOf(1245621 to 999UL),
            dlcNames = mapOf(2778580 to "Shadow of the Erdtree"),
        )

        assertEquals("14820311", ctx.buildId)
        assertEquals("public", ctx.branch)
        assertEquals("ELDEN RING", ctx.installDir)
        assertEquals(listOf("FromSoftware, Inc."), ctx.developers)
        assertEquals(listOf("Bandai Namco Entertainment"), ctx.publishers)
        assertEquals("2022-02-25", ctx.releaseDate)
        assertEquals(listOf("windows"), ctx.osList)
        assertEquals("full", ctx.controllerSupport)
        assertEquals(listOf("installscript.vdf"), ctx.installScripts)
        assertEquals(listOf("third_party_cd_key"), ctx.drmHints)
        assertEquals(50_000_000_000L, ctx.installSize)
        assertEquals(1, ctx.launchOptions.size)
        assertEquals("Game/start_protected_game.exe", ctx.launchOptions.single().executable)
        assertEquals("Game/start_protected_game.exe", ctx.executable)
        assertEquals("999", ctx.depots.single().manifestGid)
        assertEquals(true, ctx.depots.single().installed)
        assertEquals("WinAppDataRoaming", ctx.cloudSaves!!.savePaths.single().root)
        assertEquals(true, ctx.cloudSaves!!.savePaths.single().recursive)
        assertEquals("Shadow of the Erdtree", ctx.dlc.single().name)
    }

    @Test
    fun collectGogEpicAmazonStoreAndCustomContextsExtractMetadataWithoutSecrets() {
        // GOG
        val gogDir = File(tempDir, "gog").apply { mkdirs() }
        File(gogDir, GOGManifestUtils.MANIFEST_FILE_NAME).writeText(
            JSONObject()
                .put("versionName", "4.04")
                .put("buildId", "5748921")
                .put("branch", "master")
                .put("language", "en-US")
                .put("dependencies", JSONArray(listOf("MSVC2019", "DirectX")))
                .toString(),
        )
        File(gogDir, "goggame-1207658924.info").writeText(
            JSONObject()
                .put("gameId", "1207658924")
                .put("rootGameId", "1207658924")
                .put(
                    "playTasks",
                    JSONArray().put(
                        JSONObject()
                            .put("isPrimary", true)
                            .put("name", "The Witcher 3")
                            .put("path", "bin\\x64\\witcher3.exe")
                            .put("arguments", "-skipintro")
                            .put("workingDir", "bin\\x64")
                            .put("category", "game")
                            .put("type", "FileTask"),
                    ),
                )
                .toString(),
        )
        File(gogDir, "goggame-1495134320.info").writeText("""{"gameId":"1495134320","rootGameId":"1207658924"}""")
        val gogCtx = AiContextCollector.collectGogContext(
            gogGame = GOGGame(
                id = "1207658924",
                developer = "CD PROJEKT RED",
                publisher = "CD PROJEKT RED",
                releaseDate = "2015-05-18",
                installSize = 55_000_000_000L,
                installedDlcIds = listOf("1495134320"),
            ),
            installDir = gogDir,
            storeAppId = "1207658924",
        )
        assertEquals("4.04", gogCtx.version)
        assertEquals("5748921", gogCtx.buildId)
        assertEquals("master", gogCtx.branch)
        assertEquals("en-US", gogCtx.language)
        assertEquals("bin/x64/witcher3.exe", gogCtx.executable)
        assertEquals(listOf("MSVC2019", "DirectX"), gogCtx.prerequisites)
        assertEquals(listOf("1495134320"), gogCtx.dlc.map { it.id })

        // Epic (verifies runtime auth tokens are stripped from launchCommand)
        val epicDir = File(tempDir, "epic").apply { mkdirs() }
        File(epicDir, "Binaries/Win64/Game.exe").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(32)) }
        val epicState = EpicInstallState(
            buildVersion = "1.2.3-CL999",
            language = "en",
            prereqIds = listOf("UE4Prereq"),
            prereqName = "UE4 Prerequisites",
            prereqPath = "Engine\\Extras\\Redist\\UE4PrereqSetup_x64.exe",
            launchExe = "Binaries\\Win64\\Game.exe",
            launchCommand = "-dx12 -AUTH_PASSWORD=secret -epicuserid=u123 -epicovt=tok -windowed",
            dlcVersions = mapOf("dlc-cat-1" to "1.0"),
        )
        EpicInstallState.write(epicDir.absolutePath, epicState)
        val epicCtx = AiContextCollector.collectEpicContext(
            epicGame = EpicGame(
                id = 7,
                catalogId = "cat-epic-7",
                developer = "Epic Dev",
                publisher = "Epic Pub",
                version = "1.2.3",
                releaseDate = "2023-10-01",
                installSize = 12_000_000_000L,
                requiresOT = true,
                canRunOffline = false,
                saveFolder = "{AppData}/MyGame/Saved",
                eosAppId = "eos-app-1",
            ),
            installDir = epicDir,
            installState = EpicInstallState.read(epicDir.absolutePath),
            localDlcs = listOf(EpicGame(catalogId = "dlc-cat-1", title = "Bonus Pack", isDLC = true, isInstalled = true)),
        )
        assertEquals("cat-epic-7", epicCtx.storeAppId)
        assertEquals("1.2.3-CL999", epicCtx.buildId)
        assertEquals("Binaries/Win64/Game.exe", epicCtx.executable)
        assertEquals("-dx12 -windowed", epicCtx.launchOptions.single().arguments)
        assertFalse(epicCtx.launchOptions.single().arguments!!.contains("secret"))
        assertTrue("requires_online_token" in epicCtx.drmHints)
        assertTrue("offline_unsupported" in epicCtx.drmHints)
        assertTrue("eos_sdk" in epicCtx.drmHints)
        assertEquals("Bonus Pack", epicCtx.dlc.single().name)
        assertEquals("{AppData}/MyGame/Saved", epicCtx.cloudSaves!!.savePaths.single().path)

        // Amazon (verifies fuel.json parsed and entitlementId never present)
        val amazonDir = File(tempDir, "amazon").apply { mkdirs() }
        File(amazonDir, "fuel.json").writeText(
            JSONObject().put(
                "Main",
                JSONObject()
                    .put("Command", "Bin\\AmazonGame.exe")
                    .put("Args", JSONArray(listOf("-nolauncher", "-dx11")))
                    .put("WorkingSubdirOverride", "Bin"),
            ).toString(),
        )
        val amazonCtx = AiContextCollector.collectAmazonContext(
            amazonGame = AmazonGame(
                appId = 9,
                productId = "amzn1.adg.product.abc",
                entitlementId = "DO-NOT-LEAK-ENTITLEMENT",
                developer = "Indie Studio",
                publisher = "Prime Gaming",
                releaseDate = "2021-06-10",
                versionId = "v2",
                installSize = 2_000_000_000L,
            ),
            installDir = amazonDir,
        )
        assertEquals("amzn1.adg.product.abc", amazonCtx.storeAppId)
        assertEquals("v2", amazonCtx.version)
        assertEquals("Bin/AmazonGame.exe", amazonCtx.executable)
        assertEquals("-nolauncher -dx11", amazonCtx.launchOptions.single().arguments)
        assertEquals("Bin", amazonCtx.launchOptions.single().workingDir)

        // EA / Ubisoft StoreGame
        val storeCtx = AiContextCollector.collectStoreGameContext(
            storeGame = StoreGame(
                appId = 12,
                source = "EA",
                productId = "Origin.OFR.50.0001",
                developer = "Respawn",
                releaseDate = "2023-04-28",
                installSize = 100_000_000_000L,
                installedVersion = "1.0.9",
            ),
            executable = "SwGame\\Binaries\\Win64\\JediSurvivor.exe",
        )
        assertEquals("Origin.OFR.50.0001", storeCtx.storeAppId)
        assertEquals("1.0.9", storeCtx.version)
        assertEquals("SwGame/Binaries/Win64/JediSurvivor.exe", storeCtx.executable)

        // Custom game
        val customDir = File(tempDir, "custom").apply { mkdirs() }
        File(customDir, "MyCustomGame.exe").writeBytes(ByteArray(32))
        GameMetadataManager.write(customDir, GameMetadata(appId = 555, releaseDate = 1704067200L))
        val customCtx = AiContextCollector.collectCustomGameContext(customDir)
        assertEquals("2024-01-01", customCtx.releaseDate)
        assertEquals("MyCustomGame.exe", customCtx.executable)
    }

    @Test
    fun enrichFromLocalDiskReadsPeHeaderAndFileDetectionJson() {
        val gameDir = File(tempDir, "pe_game").apply { mkdirs() }
        File(gameDir, "Bin/Game.exe").apply {
            parentFile!!.mkdirs()
            writeBytes(
                SyntheticPe.build(
                    machine = PeVersionReader.MACHINE_AMD64,
                    version = intArrayOf(1, 5, 2, 0),
                    strings = mapOf("FileVersion" to "1.5.2.0"),
                    hybrid = true,
                ),
            )
        }
        val detectionJson = JSONObject()
            .put("rv", "1")
            .put("engines", JSONArray(listOf("Engine.Unreal")))
            .put("anticheat", JSONArray(listOf("AntiCheat.EasyAntiCheat")))
            .put("sdks", JSONArray(listOf("SDK.EOS")))
            .put("launchers", JSONArray(listOf("Launcher.Epic")))
            .put("emulators", JSONArray(listOf("Emulator.DOSBox")))
            .put("bitness", 64)
            .toString()

        val enriched = AiContextCollector.enrichFromLocalDisk(
            base = AiAgentModels.GameInfo(
                appId = "CUSTOM_GAME_1",
                name = "PE Game",
                store = "custom",
                executable = "Bin/Game.exe",
            ),
            installDir = gameDir,
            fileDetectionJson = detectionJson,
        )
        assertEquals("1.5.2.0", enriched.version)
        assertEquals("arm64ec", enriched.exeArch)
        assertNotNull(enriched.detectedTech)
        assertEquals(listOf("Engine.Unreal"), enriched.detectedTech!!.engines)
        assertEquals(listOf("AntiCheat.EasyAntiCheat"), enriched.detectedTech!!.antiCheats)
        assertEquals(listOf("SDK.EOS"), enriched.detectedTech!!.sdks)
        assertEquals(listOf("Launcher.Epic"), enriched.detectedTech!!.launchers)
        assertEquals(listOf("Emulator.DOSBox"), enriched.detectedTech!!.emulators)
        assertEquals(64, enriched.detectedTech!!.bitness)

        // Fallback exeArch from bitness when no PE file exists on disk
        val bitnessFallback = AiContextCollector.enrichFromLocalDisk(
            base = AiAgentModels.GameInfo(name = "No PE", executable = "missing.exe"),
            installDir = gameDir,
            fileDetectionJson = JSONObject().put("bitness", 32).toString(),
        )
        assertEquals("x86", bitnessFallback.exeArch)
    }

    private fun buildAmazonManifest(entries: List<Pair<String, Long>>): ByteArray {
        fun varint(value: Long): ByteArray {
            var remaining = value
            val out = ArrayList<Byte>()
            while (true) {
                if ((remaining and 0x7FL.inv()) == 0L) {
                    out.add(remaining.toByte())
                    break
                }
                out.add(((remaining and 0x7F) or 0x80).toByte())
                remaining = remaining ushr 7
            }
            return out.toByteArray()
        }

        fun msg(build: MutableList<Byte>.() -> Unit): ByteArray = buildList { build() }.toByteArray()
        fun MutableList<Byte>.field(num: Int, wireType: Int, data: ByteArray) {
            addAll(varint(((num shl 3) or wireType).toLong()).toList())
            if (wireType == 2) addAll(varint(data.size.toLong()).toList())
            addAll(data.toList())
        }

        val header = msg {
            field(1, 2, msg { field(1, 0, byteArrayOf(0x00)) })
        }
        val pkg = msg {
            field(1, 2, "base".toByteArray(StandardCharsets.UTF_8))
            for ((path, size) in entries) {
                field(
                    2,
                    2,
                    msg {
                        field(1, 2, path.toByteArray(StandardCharsets.UTF_8))
                        field(3, 0, varint(size))
                    },
                )
            }
        }
        val body = msg { field(1, 2, pkg) }
        val sz = header.size
        val prefix = byteArrayOf(
            ((sz ushr 24) and 0xFF).toByte(),
            ((sz ushr 16) and 0xFF).toByte(),
            ((sz ushr 8) and 0xFF).toByte(),
            (sz and 0xFF).toByte(),
        )
        return prefix + header + body
    }
}

package app.gamenative.api

import android.app.Application
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
class HttpAiAgentTransportTest {

    private lateinit var server: MockWebServer
    private lateinit var transport: HttpAiAgentTransport

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        AiServerConfig.resetTestOverrides()
        AiServerConfig.testUseMockOverride = false
        AiServerConfig.testBaseUrlOverride = server.url("").toString().trimEnd('/')
        transport = HttpAiAgentTransport(OkHttpClient())
    }

    @After
    fun tearDown() {
        AiServerConfig.resetTestOverrides()
        server.shutdown()
    }

    private fun sampleRequest(
        turnType: String = AiAgentModels.TURN_MESSAGE,
        text: String = "hello",
        game: AiAgentModels.GameInfo = AiAgentModels.GameInfo(appId = "STEAM_123", name = "Test Game"),
        device: AiAgentModels.DeviceInfo = AiAgentModels.DeviceInfo("Dev", "Model", "Mfg", "SoC", "GPU", "15"),
        container: AiAgentModels.ContainerInfo? = null,
        report: JSONObject? = if (turnType == AiAgentModels.TURN_REPORT) JSONObject().put("gameName", "Test Game") else null,
    ): AiAgentModels.HandoffRequest = AiAgentModels.HandoffRequest(
        conversationId = "conv-1",
        turnId = "turn-1",
        turnType = turnType,
        appVersion = "1.4.2",
        features = SupportApi.FEATURES.split(','),
        game = game,
        device = device,
        container = container,
        messageText = text,
        report = report,
    )

    @Test
    fun healthSendsOptionalBearerAndParsesCapabilities() = runBlocking {
        AiServerConfig.testApiKeyOverride = "dev-key"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok":true,"service":"mock","version":"1.0","agent":"test-agent","capabilities":["handoff","patches"]}"""),
        )
        val result = transport.health()
        assertTrue(result is ApiResult.Success)
        val data = (result as ApiResult.Success).data
        assertTrue(data.ok)
        assertEquals("test-agent", data.agent)
        val recorded = server.takeRequest()
        assertEquals("/v1/health", recorded.path)
        assertEquals("Bearer dev-key", recorded.getHeader("Authorization"))
        assertEquals(SupportApi.FEATURES, recorded.getHeader(SupportApi.FEATURES_HEADER))
    }

    @Test
    fun healthWithEmptyApiKeyOverrideOmitsStoredBearerHeader() = runBlocking {
        AiServerConfig.testApiKeyOverride = "stored-secret"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok":true,"service":"mock","version":"1.0"}"""),
        )
        val result = transport.health(
            baseUrlOverride = server.url("").toString().trimEnd('/'),
            apiKeyOverride = "",
        )
        assertTrue(result is ApiResult.Success)
        val recorded = server.takeRequest()
        assertEquals("/v1/health", recorded.path)
        assertNull(recorded.getHeader("Authorization"))
    }

    @Test
    fun multipartAsyncHandoffAndPollingResolveSuggestionAndAttachmentAndNeedsCpuRun() = runBlocking {
        val logFile = File.createTempFile("gn-log-", ".gz").apply {
            writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 0x08))
            deleteOnExit()
        }
        val originalReport = JSONObject().put("gameName", "Test Game")
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(
                    """
                    {
                      "job_id": "job-42",
                      "status": "queued",
                      "poll_after_ms": 1500,
                      "progress": {"stage": "queued", "position": 0, "eta_seconds": 10}
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "job_id": "job-42",
                      "status": "completed",
                      "needs_cpu_run": true,
                      "reply": {
                        "text": "Found a fix",
                        "attachments": [{"filename": "notes.txt", "size": 5, "url": "/v1/artifacts/notes.txt"}],
                        "suggestion": {
                          "v": 1,
                          "changes": [{"key": "envVars", "name": "DXVK_HUD", "op": "set", "to": "fps"}],
                          "rerun": true
                        }
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val handoff = transport.handoff(
            sampleRequest(AiAgentModels.TURN_REPORT, report = originalReport),
            attachments = AiAgentModels.DiagnosticAttachments.of(AiAgentModels.DiagnosticAttachmentKind.LOG to logFile),
        )
        assertTrue(handoff is ApiResult.Success)
        val accepted = (handoff as ApiResult.Success).data
        assertEquals("job-42", accepted.jobId)
        assertTrue(accepted.isActive)
        assertFalse(originalReport.has("attached"))
        val sent = server.takeRequest()
        val bodyText = sent.body.readUtf8()
        assertTrue(sent.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        assertTrue(bodyText.contains("name=\"log\""))
        assertTrue(bodyText.contains("\"attached\":[\"log\"]"))

        val polled = transport.pollJob("job-42")
        assertTrue(polled is ApiResult.Success)
        val done = (polled as ApiResult.Success).data
        assertEquals(AiAgentModels.STATUS_COMPLETED, done.status)
        assertTrue(done.needsCpuRun)
        val reply = done.replies.single()
        assertEquals("Found a fix", reply.text)
        assertNotNull(reply.suggestionJson)
        assertTrue(reply.attachments.single().url!!.endsWith("/v1/artifacts/notes.txt"))
    }

    @Test
    fun fullV1PayloadSerializesExtendedContextAndOmitsBlankOptionals() {
        val fullReq = sampleRequest(
            turnType = AiAgentModels.TURN_REPORT,
            game = AiAgentModels.GameInfo(
                appId = "STEAM_1145350",
                name = "Example Action RPG",
                store = "steam",
                storeAppId = "1145350",
                version = "1.0.8",
                buildId = "16042198",
                branch = "public",
                language = "english",
                executable = "Bin/Game.exe",
                launchArgs = "-dx11",
                installSize = 9823412000L,
                dlc = listOf(
                    AiAgentModels.DlcItem(id = "1145351", name = "Expansion", installed = true, enabled = true),
                    AiAgentModels.DlcItem(id = "1145352", name = " ", installed = false),
                ),
            ),
            device = AiAgentModels.DeviceInfo(
                name = "Galaxy S24 Ultra",
                model = "SM-S928B",
                manufacturer = "samsung",
                soc = "Snapdragon 8 Gen 3",
                gpu = "Adreno 750",
                androidVersion = "15",
                apiLevel = 35,
                ramMb = 12288,
                abi = "arm64-v8a",
                gpuDriver = "Qualcomm 0800.32",
                vulkanVersion = "1.3.284",
                display = AiAgentModels.DisplayInfo(width = 3120, height = 1440, refreshHz = 120.0),
            ),
            container = AiAgentModels.ContainerInfo(
                id = "STEAM_1145350",
                wineVersion = "proton-9.0-arm64ec",
                emulator = "FEXCore",
                emulatorVersion = "2412",
                graphicsDriver = "turnip",
                graphicsDriverVersion = "turnip-25.0.0",
                dxWrapper = "dxvk",
                dxWrapperVersion = "dxvk-2.4.1",
                vkd3dVersion = "vkd3d-proton-2.13",
                screenSize = "1280x720",
            ),
            report = JSONObject()
                .put("gameName", "Example Action RPG")
                .put("intent", AiAgentModels.INTENT_OPTIMIZE)
                .put("goals", JSONArray(listOf("performance", "frame_pacing")))
                .put("symptoms", JSONArray(listOf("stutter")))
                .put("attached", JSONArray(listOf("perf", "container_log"))),
        ).toJson()

        val game = fullReq.getJSONObject("game")
        assertEquals("steam", game.getString("store"))
        assertEquals("1145350", game.getString("store_app_id"))
        assertEquals("1.0.8", game.getString("version"))
        assertEquals("16042198", game.getString("build_id"))
        assertEquals("public", game.getString("branch"))
        assertEquals("english", game.getString("language"))
        assertEquals("Bin/Game.exe", game.getString("executable"))
        assertEquals("-dx11", game.getString("launch_args"))
        assertEquals(9823412000L, game.getLong("install_size"))
        assertEquals(2, game.getJSONArray("dlc").length())
        assertEquals("Expansion", game.getJSONArray("dlc").getJSONObject(0).getString("name"))
        assertFalse(game.getJSONArray("dlc").getJSONObject(1).has("name"))
        assertFalse(game.getJSONArray("dlc").getJSONObject(1).has("enabled"))

        val device = fullReq.getJSONObject("device")
        assertEquals(35, device.getInt("api_level"))
        assertEquals(12288, device.getInt("ram_mb"))
        assertEquals("arm64-v8a", device.getString("abi"))
        assertEquals("Qualcomm 0800.32", device.getString("gpu_driver"))
        assertEquals("1.3.284", device.getString("vulkan_version"))
        assertEquals(3120, device.getJSONObject("display").getInt("width"))
        assertEquals(1440, device.getJSONObject("display").getInt("height"))
        assertEquals(120.0, device.getJSONObject("display").getDouble("refresh_hz"), 0.001)

        val container = fullReq.getJSONObject("container")
        assertEquals("proton-9.0-arm64ec", container.getString("wine_version"))
        assertEquals("FEXCore", container.getString("emulator"))
        assertEquals("2412", container.getString("emulator_version"))
        assertEquals("turnip-25.0.0", container.getString("graphics_driver_version"))
        assertEquals("dxvk-2.4.1", container.getString("dx_wrapper_version"))
        assertEquals("vkd3d-proton-2.13", container.getString("vkd3d_version"))
        assertEquals("1280x720", container.getString("screen_size"))

        val report = fullReq.getJSONObject("report")
        assertEquals("optimize", report.getString("intent"))
        assertEquals("performance", report.getJSONArray("goals").getString(0))
        assertEquals("stutter", report.getJSONArray("symptoms").getString(0))
        assertEquals("perf", report.getJSONArray("attached").getString(0))

        // Verify blank/null optional fields and empty container are omitted.
        val sparseReq = sampleRequest(
            game = AiAgentModels.GameInfo(appId = " ", name = "Sparse", store = "", launchArgs = "  ", installSize = 0L),
            device = AiAgentModels.DeviceInfo("Dev", "Model", "Mfg", "  ", "GPU", "15", apiLevel = 0, gpuDriver = ""),
            container = AiAgentModels.ContainerInfo(wineVersion = " "),
        ).toJson()
        val sparseGame = sparseReq.getJSONObject("game")
        assertFalse(sparseGame.has("app_id"))
        assertFalse(sparseGame.has("store"))
        assertFalse(sparseGame.has("launch_args"))
        assertFalse(sparseGame.has("install_size"))
        assertFalse(sparseGame.has("dlc"))
        val sparseDevice = sparseReq.getJSONObject("device")
        assertFalse(sparseDevice.has("soc"))
        assertFalse(sparseDevice.has("api_level"))
        assertFalse(sparseDevice.has("gpu_driver"))
        assertFalse(sparseDevice.has("display"))
        assertFalse(sparseReq.has("container"))
    }

    @Test
    fun multipartUploadSendsAllDiagnosticPartsIncludingGameFilesAndMatchesReportAttached() = runBlocking {
        val tempFiles = AiAgentModels.DiagnosticAttachmentKind.entries.associateWith { kind ->
            File.createTempFile("gn-${kind.partName}-", ".tmp").apply {
                writeText("data-${kind.partName}")
                deleteOnExit()
            }
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"job_id":"j-all","status":"completed","reply":{"text":"ok"}}"""),
        )
        val result = transport.handoff(
            sampleRequest(AiAgentModels.TURN_REPORT, report = JSONObject().put("gameName", "Test Game")),
            attachments = AiAgentModels.DiagnosticAttachments(tempFiles),
        )
        assertTrue(result is ApiResult.Success)
        val recorded = server.takeRequest()
        val rawBody = recorded.body.readUtf8()
        assertTrue(AiAgentModels.DiagnosticAttachmentKind.GAME_FILES in AiAgentModels.DiagnosticAttachmentKind.entries)
        AiAgentModels.DiagnosticAttachmentKind.entries.forEach { kind ->
            assertTrue("missing part ${kind.partName}", rawBody.contains("name=\"${kind.partName}\""))
            assertTrue("missing filename ${kind.filename}", rawBody.contains("filename=\"${kind.filename}\""))
        }
        val expectedAttached = AiAgentModels.DiagnosticAttachmentKind.entries.joinToString(",") { "\"${it.partName}\"" }
        assertTrue("expected attached=[$expectedAttached] in $rawBody", rawBody.contains("\"attached\":[$expectedAttached]"))
    }

    @Test
    fun gameInfoExtensionFieldsSerializeExactWireKeysAndOmitEmptyObjects() {
        val richGame = AiAgentModels.GameInfo(
            appId = "STEAM_1245620",
            name = "ELDEN RING",
            store = "steam",
            storeAppId = "1245620",
            version = "1.16.0",
            buildId = "14820311",
            branch = "public",
            language = "english",
            executable = "Game/eldenring.exe",
            launchArgs = "-fullscreen",
            installSize = 68000000000L,
            installDir = "ELDEN RING",
            developers = listOf("FromSoftware, Inc."),
            publishers = listOf("Bandai Namco Entertainment"),
            releaseDate = "2022-02-25",
            osList = listOf("windows"),
            exeArch = "x64",
            controllerSupport = "full",
            launchOptions = listOf(
                AiAgentModels.GameLaunchOption(
                    id = "0",
                    description = "Play ELDEN RING",
                    executable = "Game/start_protected_game.exe",
                    arguments = "-eac-launcher",
                    workingDir = "Game",
                    type = "default",
                    osList = "windows",
                    osArch = "64",
                ),
                AiAgentModels.GameLaunchOption(executable = " "),
            ),
            depots = listOf(
                AiAgentModels.GameDepotInfo(
                    depotId = "1245621",
                    manifestGid = "123456789",
                    size = 50000000000L,
                    download = 30000000000L,
                    osList = "windows",
                    osArch = "64",
                    language = "english",
                    dlcAppId = "2778580",
                    depotFromApp = "1245620",
                    sharedInstall = true,
                    installed = true,
                ),
            ),
            installScripts = listOf("installscript.vdf"),
            prerequisites = listOf("VC++ 2022"),
            cloudSaves = AiAgentModels.GameCloudSaveInfo(
                savePaths = listOf(
                    AiAgentModels.GameSavePath(
                        root = "WinAppDataRoaming",
                        path = "EldenRing",
                        pattern = "*.sl2",
                        osList = "windows",
                        recursive = true,
                    ),
                ),
            ),
            drmHints = listOf("third_party_cd_key"),
            detectedTech = AiAgentModels.ClientDetectedTech(
                engines = listOf("Engine.Custom"),
                antiCheats = listOf("AntiCheat.EasyAntiCheat"),
                sdks = listOf("SDK.Steamworks"),
                launchers = listOf("Launcher.EAC"),
                emulators = listOf("Emulator.None"),
                bitness = 64,
            ),
        )

        val json = richGame.toJson()
        assertEquals("ELDEN RING", json.getString("install_dir"))
        assertEquals("FromSoftware, Inc.", json.getJSONArray("developers").getString(0))
        assertEquals("Bandai Namco Entertainment", json.getJSONArray("publishers").getString(0))
        assertEquals("2022-02-25", json.getString("release_date"))
        assertEquals("windows", json.getJSONArray("os_list").getString(0))
        assertEquals("x64", json.getString("exe_arch"))
        assertEquals("full", json.getString("controller_support"))

        val launches = json.getJSONArray("launch_options")
        assertEquals(1, launches.length())
        val launch0 = launches.getJSONObject(0)
        assertEquals("0", launch0.getString("id"))
        assertEquals("Play ELDEN RING", launch0.getString("description"))
        assertEquals("Game/start_protected_game.exe", launch0.getString("executable"))
        assertEquals("-eac-launcher", launch0.getString("arguments"))
        assertEquals("Game", launch0.getString("working_dir"))
        assertEquals("default", launch0.getString("type"))
        assertEquals("windows", launch0.getString("os_list"))
        assertEquals("64", launch0.getString("os_arch"))

        val depot0 = json.getJSONArray("depots").getJSONObject(0)
        assertEquals("1245621", depot0.getString("depot_id"))
        assertEquals("123456789", depot0.getString("manifest_gid"))
        assertEquals(50000000000L, depot0.getLong("size"))
        assertEquals(30000000000L, depot0.getLong("download"))
        assertEquals("windows", depot0.getString("os_list"))
        assertEquals("64", depot0.getString("os_arch"))
        assertEquals("english", depot0.getString("language"))
        assertEquals("2778580", depot0.getString("dlc_app_id"))
        assertEquals("1245620", depot0.getString("depot_from_app"))
        assertTrue(depot0.getBoolean("shared_install"))
        assertTrue(depot0.getBoolean("installed"))

        assertEquals("installscript.vdf", json.getJSONArray("install_scripts").getString(0))
        assertEquals("VC++ 2022", json.getJSONArray("prerequisites").getString(0))
        val save0 = json.getJSONObject("cloud_saves").getJSONArray("save_paths").getJSONObject(0)
        assertEquals("WinAppDataRoaming", save0.getString("root"))
        assertEquals("EldenRing", save0.getString("path"))
        assertEquals("*.sl2", save0.getString("pattern"))
        assertEquals("windows", save0.getString("os_list"))
        assertTrue(save0.getBoolean("recursive"))

        assertEquals("third_party_cd_key", json.getJSONArray("drm_hints").getString(0))
        val tech = json.getJSONObject("detected_tech")
        assertEquals("Engine.Custom", tech.getJSONArray("engines").getString(0))
        assertEquals("AntiCheat.EasyAntiCheat", tech.getJSONArray("anti_cheats").getString(0))
        assertEquals("SDK.Steamworks", tech.getJSONArray("sdks").getString(0))
        assertEquals("Launcher.EAC", tech.getJSONArray("launchers").getString(0))
        assertEquals("Emulator.None", tech.getJSONArray("emulators").getString(0))
        assertEquals(64, tech.getInt("bitness"))

        val emptyExt = AiAgentModels.GameInfo(
            name = "Minimal",
            developers = listOf("  "),
            cloudSaves = AiAgentModels.GameCloudSaveInfo(listOf(AiAgentModels.GameSavePath())),
            detectedTech = AiAgentModels.ClientDetectedTech(engines = listOf(" "), bitness = 0),
        ).toJson()
        for (key in listOf(
            "install_dir",
            "developers",
            "publishers",
            "release_date",
            "os_list",
            "exe_arch",
            "controller_support",
            "launch_options",
            "depots",
            "install_scripts",
            "prerequisites",
            "cloud_saves",
            "drm_hints",
            "detected_tech",
        )) {
            assertFalse("expected $key to be omitted", emptyExt.has(key))
        }
    }

    @Test
    fun syncJsonHandoffAndFileUploadAndDownloadWork() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"job_id":"j1","status":"completed","reply":{"text":"Sync reply"}}"""),
        )
        val syncRes = transport.handoff(sampleRequest(AiAgentModels.TURN_MESSAGE, "hi"))
        assertTrue(syncRes is ApiResult.Success)
        assertEquals("Sync reply", (syncRes as ApiResult.Success).data.replies.single().text)
        val syncReq = server.takeRequest()
        assertTrue(syncReq.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        assertNull(syncReq.getHeader("Authorization"))

        val content = "artifact-bytes".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
        val tmp = File.createTempFile("gn-up-", ".bin").apply {
            writeBytes(content)
            deleteOnExit()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"file_id":"f1","put_url":"/v1/files/blob/f1","method":"PUT"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"file_id":"f1"}"""))
        val begin = transport.beginFileUpload("conv-1", "req-1", "crash.dmp", content.size.toLong(), sha)
        assertTrue(begin is ApiResult.Success)
        server.takeRequest()
        val upload = transport.uploadFile((begin as ApiResult.Success).data, tmp, content.size.toLong(), sha)
        assertTrue(upload is ApiResult.Success)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/v1/files/blob/f1", putReq.path)
        assertEquals(sha, putReq.getHeader("X-Sha256"))

        val dest = File.createTempFile("gn-dl-", ".bin").apply { deleteOnExit() }
        server.enqueue(MockResponse().setResponseCode(200).setBody("artifact-bytes"))
        val dl = transport.downloadArtifact("/v1/artifacts/f1", dest)
        assertTrue(dl is ApiResult.Success)
        assertEquals(sha, (dl as ApiResult.Success).data)
        assertEquals("artifact-bytes", dest.readText())
    }

    @Test
    fun unconfiguredReturnsNotConfiguredError() = runBlocking {
        AiServerConfig.testBaseUrlOverride = ""
        val result = transport.health()
        assertTrue(result is ApiResult.HttpError)
        assertEquals(SupportApi.REASON_NOT_CONFIGURED, (result as ApiResult.HttpError).message)
    }

    @Test
    fun httpErrorExtractsEnvelopeMessage() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody("""{"error":{"code":"boom","message":"Backend crashed"}}"""),
        )
        val result = transport.pollJob("missing")
        assertTrue(result is ApiResult.HttpError)
        val err = result as ApiResult.HttpError
        assertEquals(500, err.code)
        assertEquals("Backend crashed", err.message)
    }
}

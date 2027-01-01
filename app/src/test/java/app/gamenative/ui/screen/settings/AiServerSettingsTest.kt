package app.gamenative.ui.screen.settings

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.gamenative.PrefManager
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiAgentTransport
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.LocalMockAiAgentTransport
import app.gamenative.ui.screen.support.LocalSupportRepository
import app.gamenative.ui.screen.support.LocalSupportStore
import app.gamenative.ui.theme.PluviaTheme
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.AlgorithmParameters
import java.security.Key
import java.security.KeyStore
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.CipherSpi
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29], qualifiers = "w480dp-h900dp-xhdpi")
class AiServerSettingsTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var tempDir: File
    private lateinit var store: LocalSupportStore

    @Before
    fun setUp() {
        PrefManager.init(ApplicationProvider.getApplicationContext())
        tempDir = Files.createTempDirectory("gn-ai-server-settings-test").toFile()
        store = LocalSupportStore(tempDir)
        AiServerConfig.resetTestOverrides()
        AiServerConfig.testDevOptionsAllowedOverride = true
        LocalSupportRepository.installForTest(store, null)

        compose.mainClock.autoAdvance = false
        PrefManager.aiUseBuiltInMock = false
        PrefManager.aiServerBaseUrl = ""
        PrefManager.aiServerApiKey = ""
        awaitUntil {
            !PrefManager.aiUseBuiltInMock &&
                PrefManager.aiServerBaseUrl.isEmpty() &&
                PrefManager.aiServerApiKey.isEmpty()
        }
    }

    @After
    fun tearDown() {
        AiServerConfig.resetTestOverrides()
        LocalSupportRepository.resetForTest()
        if (::tempDir.isInitialized) {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun settingsGroupHidesTestConnectionAndShowsMockToggleInDebug() {
        AiServerConfig.testDevOptionsAllowedOverride = true
        compose.setContent {
            PluviaTheme {
                SettingsGroupAiServer()
            }
        }
        pump()
        compose.onNodeWithText("Built-in mock agent").assertIsDisplayed()
        compose.onNode(hasText("Test connection")).assertDoesNotExist()
    }

    @Test
    fun settingsGroupHidesTestConnectionAndMockToggleInRelease() {
        AiServerConfig.testDevOptionsAllowedOverride = false
        compose.setContent {
            PluviaTheme {
                SettingsGroupAiServer()
            }
        }
        pump()
        compose.onNode(hasText("Built-in mock agent")).assertDoesNotExist()
        compose.onNode(hasText("Test connection")).assertDoesNotExist()
    }

    @Test
    fun dialogInReleaseHidesMockAndEmulatorAndTestConnectionAndShowsReleasePlaceholder() {
        AiServerConfig.testDevOptionsAllowedOverride = false
        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(onDismiss = {})
            }
        }
        pump()
        compose.onNode(hasText("Built-in mock agent")).assertDoesNotExist()
        compose.onNode(hasText("Use emulator URL (10.0.2.2:8787)")).assertDoesNotExist()
        compose.onNode(hasText("Test connection")).assertDoesNotExist()

        compose.onNodeWithText("Server base URL").performClick()
        compose.mainClock.advanceTimeBy(300L)
        pump()
        compose.onNodeWithText("https://ai.example.com", useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("https://ai.example.com or http://10.0.2.2:8787"), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun dialogInDebugShowsMockAndEmulatorAndHidesTestConnection() {
        AiServerConfig.testDevOptionsAllowedOverride = true
        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(onDismiss = {})
            }
        }
        pump()
        compose.onNodeWithText("Built-in mock agent").assertIsDisplayed()
        compose.onNodeWithText("Use emulator URL (10.0.2.2:8787)").assertIsDisplayed()
        compose.onNode(hasText("Test connection")).assertDoesNotExist()
    }

    @Test
    fun saveWithHealthyServerNormalizesUrlTrimsKeyPersistsAndDismisses() {
        val transport = RecordingHealthTransport {
            ApiResult.Success(healthyResponse())
        }
        LocalSupportRepository.installForTest(store, transport)
        var saved = 0
        var dismissed = 0

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(
                    onDismiss = { dismissed++ },
                    onSaved = { saved++ },
                )
            }
        }
        pump()

        compose.onNodeWithText("Server base URL").performTextReplacement("  https://ai.example.com/  ")
        compose.onNodeWithText("API key (optional)").performTextReplacement("  secret-key  ")
        pump()
        compose.onNodeWithText("Save").performClick()

        awaitUiUntil { dismissed == 1 }
        assertEquals(1, transport.healthCalls.size)
        assertEquals("https://ai.example.com", transport.healthCalls.single().baseUrlOverride)
        assertEquals("secret-key", transport.healthCalls.single().apiKeyOverride)
        assertEquals(1, saved)
        assertEquals(1, dismissed)

        awaitUntil {
            PrefManager.aiServerBaseUrl == "https://ai.example.com" &&
                PrefManager.aiServerApiKey == "secret-key" &&
                !PrefManager.aiUseBuiltInMock
        }
        assertEquals("https://ai.example.com", PrefManager.aiServerBaseUrl)
        assertEquals("secret-key", PrefManager.aiServerApiKey)
        assertFalse(PrefManager.aiUseBuiltInMock)
    }

    @Test
    fun saveWithHttpErrorShowsFailureAndSaveAnywayPersistsOnConfirm() {
        PrefManager.aiServerBaseUrl = "https://old.example.com"
        awaitUntil { PrefManager.aiServerBaseUrl == "https://old.example.com" }

        val transport = RecordingHealthTransport {
            ApiResult.HttpError(500, "boom")
        }
        LocalSupportRepository.installForTest(store, transport)
        var saved = 0
        var dismissed = 0

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(
                    onDismiss = { dismissed++ },
                    onSaved = { saved++ },
                )
            }
        }
        pump()

        compose.onNodeWithText("Server base URL").performTextReplacement("https://new.example.com/")
        pump()
        compose.onNodeWithText("Save").performClick()

        awaitUiUntil { transport.healthCalls.size == 1 }
        pump()
        assertEquals(0, saved)
        assertEquals(0, dismissed)
        assertEquals("https://old.example.com", PrefManager.aiServerBaseUrl)
        compose.onNodeWithText("Connection failed: HTTP 500 boom").assertIsDisplayed()
        compose.onNodeWithText("Save anyway").assertIsDisplayed()

        compose.onNodeWithText("Save anyway").performClick()
        awaitUiUntil { dismissed == 1 }
        awaitUntil { PrefManager.aiServerBaseUrl == "https://new.example.com" }
        assertEquals(1, saved)
        assertEquals(1, dismissed)
        assertEquals("https://new.example.com", PrefManager.aiServerBaseUrl)
    }

    @Test
    fun saveWithUnhealthyResponseShowsFailureAndSaveAnywayPersistsOnConfirm() {
        PrefManager.aiServerBaseUrl = "https://old.example.com"
        awaitUntil { PrefManager.aiServerBaseUrl == "https://old.example.com" }

        val transport = RecordingHealthTransport {
            ApiResult.Success(healthyResponse(ok = false))
        }
        LocalSupportRepository.installForTest(store, transport)
        var saved = 0
        var dismissed = 0

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(
                    onDismiss = { dismissed++ },
                    onSaved = { saved++ },
                )
            }
        }
        pump()

        compose.onNodeWithText("Server base URL").performTextReplacement("https://unhealthy.example.com/")
        pump()
        compose.onNodeWithText("Save").performClick()

        awaitUiUntil { transport.healthCalls.size == 1 }
        pump()
        assertEquals(0, saved)
        assertEquals(0, dismissed)
        assertEquals("https://old.example.com", PrefManager.aiServerBaseUrl)
        compose.onNodeWithText("Connection failed: Server reported unhealthy status").assertIsDisplayed()
        compose.onNodeWithText("Save anyway").assertIsDisplayed()

        compose.onNodeWithText("Save anyway").performClick()
        awaitUiUntil { dismissed == 1 }
        awaitUntil { PrefManager.aiServerBaseUrl == "https://unhealthy.example.com" }
        assertEquals(1, saved)
        assertEquals(1, dismissed)
        assertEquals("https://unhealthy.example.com", PrefManager.aiServerBaseUrl)
    }

    @Test
    fun editingUrlOrApiKeyAfterFailureClearsErrorAndHidesSaveAnyway() {
        val transport = RecordingHealthTransport {
            ApiResult.HttpError(500, "boom")
        }
        LocalSupportRepository.installForTest(store, transport)

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(onDismiss = {})
            }
        }
        pump()

        compose.onNodeWithText("Server base URL").performTextReplacement("https://failing.example.com")
        pump()
        compose.onNodeWithText("Save").performClick()
        awaitUiUntil { transport.healthCalls.size == 1 }
        pump()
        compose.onNodeWithText("Connection failed: HTTP 500 boom").assertIsDisplayed()
        compose.onNodeWithText("Save anyway").assertIsDisplayed()

        compose.onNodeWithText("Server base URL").performTextReplacement("https://changed.example.com")
        pump()
        compose.onNode(hasText("Connection failed: HTTP 500 boom")).assertDoesNotExist()
        compose.onNode(hasText("Save anyway")).assertDoesNotExist()

        compose.onNodeWithText("Save").performClick()
        awaitUiUntil { transport.healthCalls.size == 2 }
        pump()
        compose.onNodeWithText("Connection failed: HTTP 500 boom").assertIsDisplayed()
        compose.onNodeWithText("Save anyway").assertIsDisplayed()

        compose.onNodeWithText("API key (optional)").performTextReplacement("updated-key")
        pump()
        compose.onNode(hasText("Connection failed: HTTP 500 boom")).assertDoesNotExist()
        compose.onNode(hasText("Save anyway")).assertDoesNotExist()
    }

    @Test
    fun saveWithInvalidUrlShowsErrorWithoutCallingTransportOrShowingSaveAnyway() {
        val transport = RecordingHealthTransport {
            ApiResult.Success(healthyResponse())
        }
        LocalSupportRepository.installForTest(store, transport)
        var saved = 0
        var dismissed = 0

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(
                    onDismiss = { dismissed++ },
                    onSaved = { saved++ },
                )
            }
        }
        pump()

        compose.onNodeWithText("Server base URL").performTextReplacement("not-a-url")
        pump()
        compose.onNodeWithText("Save").performClick()
        pump()

        assertTrue(transport.healthCalls.isEmpty())
        assertEquals(0, saved)
        assertEquals(0, dismissed)
        compose.onNodeWithText("Enter a valid http:// or https:// base URL without query or fragment.")
            .assertIsDisplayed()
        compose.onNode(hasText("Save anyway")).assertDoesNotExist()
    }

    @Test
    fun saveWithEmptyUrlClearsStoredUrlWithoutCallingTransport() {
        PrefManager.aiServerBaseUrl = "https://old.example.com"
        awaitUntil { PrefManager.aiServerBaseUrl == "https://old.example.com" }

        val transport = RecordingHealthTransport {
            ApiResult.HttpError(500, "should not be called")
        }
        LocalSupportRepository.installForTest(store, transport)
        var saved = 0
        var dismissed = 0

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(
                    onDismiss = { dismissed++ },
                    onSaved = { saved++ },
                )
            }
        }
        pump()

        compose.onNodeWithText("Server base URL").performTextClearance()
        pump()
        compose.onNodeWithText("Save").performClick()

        awaitUiUntil { dismissed == 1 }
        assertTrue(transport.healthCalls.isEmpty())
        assertEquals(1, saved)
        assertEquals(1, dismissed)
        awaitUntil { PrefManager.aiServerBaseUrl.isEmpty() }
        assertEquals("", PrefManager.aiServerBaseUrl)
    }

    @Test
    fun saveWithBuiltInMockPreservesExistingBaseUrl() {
        PrefManager.aiServerBaseUrl = "https://saved.example.com"
        awaitUntil { PrefManager.aiServerBaseUrl == "https://saved.example.com" }

        val transport = RecordingHealthTransport {
            ApiResult.Success(healthyResponse())
        }
        LocalSupportRepository.installForTest(store, transport)
        var saved = 0
        var dismissed = 0

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(
                    onDismiss = { dismissed++ },
                    onSaved = { saved++ },
                )
            }
        }
        pump()

        compose.onNode(isToggleable()).performClick()
        pump()
        compose.onNodeWithText("Save").performClick()

        awaitUiUntil { dismissed == 1 }
        assertEquals(1, transport.healthCalls.size)
        assertEquals(null, transport.healthCalls.single().baseUrlOverride)
        assertEquals(1, saved)
        awaitUntil { PrefManager.aiUseBuiltInMock && PrefManager.aiServerBaseUrl == "https://saved.example.com" }
        assertTrue(PrefManager.aiUseBuiltInMock)
        assertEquals("https://saved.example.com", PrefManager.aiServerBaseUrl)
    }

    @Test
    fun cancelDuringVerificationShowsVerifyingAndDoesNotPersist() {
        PrefManager.aiServerBaseUrl = "https://old.example.com"
        awaitUntil { PrefManager.aiServerBaseUrl == "https://old.example.com" }

        val gate = CompletableDeferred<ApiResult<AiAgentModels.HealthResponse>>()
        val transport = RecordingHealthTransport { gate.await() }
        LocalSupportRepository.installForTest(store, transport)
        var saved = 0
        var dismissed = 0

        compose.setContent {
            PluviaTheme {
                AiServerConfigDialogContent(
                    onDismiss = { dismissed++ },
                    onSaved = { saved++ },
                )
            }
        }
        pump()

        compose.onNodeWithText("Server base URL").performTextReplacement("https://pending.example.com")
        pump()
        compose.onNodeWithText("Save").performClick()
        awaitUiUntil { transport.healthCalls.size == 1 }
        pump()

        compose.onNodeWithText("Verifying…").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        pump()

        gate.complete(ApiResult.Success(healthyResponse()))
        pump()

        assertEquals(0, saved)
        assertEquals(1, dismissed)
        assertEquals("https://old.example.com", PrefManager.aiServerBaseUrl)
    }

    private fun healthyResponse(ok: Boolean = true): AiAgentModels.HealthResponse =
        AiAgentModels.HealthResponse(
            ok = ok,
            service = "test-service",
            version = "1.0.0",
            agent = "test-agent",
            capabilities = emptyList(),
        )

    private fun pump(frames: Int = 4) {
        repeat(frames) {
            compose.mainClock.advanceTimeByFrame()
        }
        compose.waitForIdle()
    }

    private fun awaitUiUntil(timeoutMs: Long = 2_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            if (!condition()) {
                Thread.sleep(10L)
            }
        }
        assertTrue("UI condition not met within ${timeoutMs}ms", condition())
    }

    private fun awaitUntil(timeoutMs: Long = 2_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", condition())
    }

    private data class HealthCall(
        val baseUrlOverride: String?,
        val apiKeyOverride: String?,
    )

    private class RecordingHealthTransport(
        private val respond: suspend () -> ApiResult<AiAgentModels.HealthResponse>,
    ) : AiAgentTransport by LocalMockAiAgentTransport(stageDelayMs = 0L) {
        val healthCalls = mutableListOf<HealthCall>()

        override suspend fun health(
            baseUrlOverride: String?,
            apiKeyOverride: String?,
        ): ApiResult<AiAgentModels.HealthResponse> {
            healthCalls += HealthCall(baseUrlOverride, apiKeyOverride)
            return respond()
        }
    }

    @Suppress("DEPRECATION")
    class TestAndroidKeyStoreProvider(
        installKeyStore: Boolean,
        installPkcs7Cipher: Boolean,
    ) : Provider("TestAndroidKeyStore", 1.0, "In-memory AndroidKeyStore for Robolectric tests") {
        init {
            if (installKeyStore) {
                put("KeyStore.AndroidKeyStore", TestAndroidKeyStoreSpi::class.java.name)
            }
            if (installPkcs7Cipher) {
                put("Cipher.AES/CBC/PKCS7Padding", TestAesPkcs7CipherSpi::class.java.name)
            }
        }
    }

    class TestAndroidKeyStoreSpi : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key? =
            alias?.let { keyEntries[it]?.secretKey }

        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null

        override fun engineGetCertificate(alias: String?): Certificate? = null

        override fun engineGetCreationDate(alias: String?): Date? = Date(0L)

        override fun engineSetKeyEntry(
            alias: String?,
            key: Key?,
            password: CharArray?,
            chain: Array<Certificate>?,
        ) {
            if (alias != null && key is SecretKey) {
                keyEntries[alias] = KeyStore.SecretKeyEntry(key)
            }
        }

        override fun engineSetKeyEntry(
            alias: String?,
            key: ByteArray?,
            chain: Array<Certificate>?,
        ) = Unit

        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit

        override fun engineDeleteEntry(alias: String?) {
            if (alias != null) keyEntries.remove(alias)
        }

        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keyEntries.keys)

        override fun engineContainsAlias(alias: String?): Boolean =
            alias != null && keyEntries.containsKey(alias)

        override fun engineSize(): Int = keyEntries.size

        override fun engineIsKeyEntry(alias: String?): Boolean =
            alias != null && keyEntries.containsKey(alias)

        override fun engineIsCertificateEntry(alias: String?): Boolean = false

        override fun engineGetCertificateAlias(cert: Certificate?): String? = null

        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit

        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit

        override fun engineGetEntry(
            alias: String?,
            protParam: KeyStore.ProtectionParameter?,
        ): KeyStore.Entry? = alias?.let { keyEntries[it] }
    }

    class TestAesPkcs7CipherSpi : CipherSpi() {
        private val delegate = Cipher.getInstance("AES/CBC/PKCS5Padding")

        override fun engineSetMode(mode: String?) = Unit

        override fun engineSetPadding(padding: String?) = Unit

        override fun engineGetBlockSize(): Int = delegate.blockSize

        override fun engineGetOutputSize(inputLen: Int): Int = delegate.getOutputSize(inputLen)

        override fun engineGetIV(): ByteArray? = delegate.iv

        override fun engineGetParameters(): AlgorithmParameters? = delegate.parameters

        override fun engineInit(opmode: Int, key: Key?, random: SecureRandom?) {
            delegate.init(opmode, key, random)
        }

        override fun engineInit(
            opmode: Int,
            key: Key?,
            params: AlgorithmParameterSpec?,
            random: SecureRandom?,
        ) {
            delegate.init(opmode, key, params, random)
        }

        override fun engineInit(
            opmode: Int,
            key: Key?,
            params: AlgorithmParameters?,
            random: SecureRandom?,
        ) {
            delegate.init(opmode, key, params, random)
        }

        override fun engineUpdate(input: ByteArray?, inputOffset: Int, inputLen: Int): ByteArray? =
            delegate.update(input, inputOffset, inputLen)

        override fun engineUpdate(
            input: ByteArray?,
            inputOffset: Int,
            inputLen: Int,
            output: ByteArray?,
            outputOffset: Int,
        ): Int = delegate.update(input, inputOffset, inputLen, output, outputOffset)

        override fun engineDoFinal(input: ByteArray?, inputOffset: Int, inputLen: Int): ByteArray? =
            delegate.doFinal(input, inputOffset, inputLen)

        override fun engineDoFinal(
            input: ByteArray?,
            inputOffset: Int,
            inputLen: Int,
            output: ByteArray?,
            outputOffset: Int,
        ): Int = delegate.doFinal(input, inputOffset, inputLen, output, outputOffset)
    }

    companion object {
        private val keyEntries = ConcurrentHashMap<String, KeyStore.SecretKeyEntry>()

        @BeforeClass
        @JvmStatic
        fun installTestSecurityProvidersIfNeeded() {
            val needKeyStore = runCatching { KeyStore.getInstance("AndroidKeyStore") }.isFailure
            val needPkcs7 = runCatching { Cipher.getInstance("AES/CBC/PKCS7Padding") }.isFailure
            if (needKeyStore) {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                keyEntries["pluvia_secret"] = KeyStore.SecretKeyEntry(key)
            }
            if ((needKeyStore || needPkcs7) && Security.getProvider("TestAndroidKeyStore") == null) {
                Security.addProvider(TestAndroidKeyStoreProvider(needKeyStore, needPkcs7))
            }
        }
    }
}

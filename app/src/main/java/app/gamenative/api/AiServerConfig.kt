package app.gamenative.api

import androidx.annotation.VisibleForTesting
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object AiServerConfig {

    const val EMULATOR_DEFAULT_URL = "http://10.0.2.2:8787"
    const val DEBUG_SYSPROP = "debug.gamenative.ai_server_url"
    const val BUILT_IN_MOCK_LABEL = "Built-in mock agent"

    @VisibleForTesting
    internal var testBaseUrlOverride: String? = null

    @VisibleForTesting
    internal var testApiKeyOverride: String? = null

    @VisibleForTesting
    internal var testUseMockOverride: Boolean? = null

    @VisibleForTesting
    internal var testDevOptionsAllowedOverride: Boolean? = null

    @VisibleForTesting
    internal fun resetTestOverrides() {
        testBaseUrlOverride = null
        testApiKeyOverride = null
        testUseMockOverride = null
        testDevOptionsAllowedOverride = null
    }

    fun devOptionsAllowed(): Boolean = testDevOptionsAllowedOverride ?: BuildConfig.DEBUG

    fun normalizeBaseUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val url = trimmed.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" && url.scheme != "https") return null
        if (url.host.isBlank()) return null
        if (url.query != null || url.fragment != null) return null
        return url.toString().trimEnd('/')
    }

    private fun debugSyspropUrl(): String? = if (BuildConfig.DEBUG) {
        runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            cls.getMethod("get", String::class.java).invoke(null, DEBUG_SYSPROP) as? String
        }.getOrNull()
    } else {
        null
    }

    fun effectiveBaseUrl(): String? {
        testBaseUrlOverride?.let { return normalizeBaseUrl(it) }
        val fromPrefs = runCatching { PrefManager.aiServerBaseUrl }.getOrNull()
        normalizeBaseUrl(fromPrefs)?.let { return it }
        normalizeBaseUrl(BuildConfig.AI_SERVER_BASE_URL)?.let { return it }
        return normalizeBaseUrl(debugSyspropUrl())
    }

    fun useBuiltInMock(): Boolean {
        if (!devOptionsAllowed()) return false
        testUseMockOverride?.let { return it }
        return runCatching { PrefManager.aiUseBuiltInMock }.getOrDefault(false)
    }

    fun isConfigured(): Boolean = useBuiltInMock() || effectiveBaseUrl() != null

    fun displayLabel(): String? {
        if (useBuiltInMock()) return BUILT_IN_MOCK_LABEL
        val url = effectiveBaseUrl()?.toHttpUrlOrNull() ?: return null
        val defaultPort = HttpUrl.defaultPort(url.scheme)
        return if (url.port == defaultPort) url.host else "${url.host}:${url.port}"
    }

    fun apiKeyOrNull(): String? {
        testApiKeyOverride?.let { return it.trim().takeIf { key -> key.isNotEmpty() } }
        return runCatching { PrefManager.aiServerApiKey.trim().takeIf { it.isNotEmpty() } }.getOrNull()
    }

    fun resolveEndpoint(pathOrUrl: String, baseUrl: String? = effectiveBaseUrl()): String? {
        val value = pathOrUrl.trim()
        if (value.isEmpty()) return null
        if (value.startsWith("/")) {
            if (value.startsWith("//") || value.contains("..")) return null
            val base = normalizeBaseUrl(baseUrl) ?: return null
            return "$base$value".takeIf { it.toHttpUrlOrNull() != null }
        }
        val parsed = value.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        return parsed.toString()
    }

    fun isSameOrigin(url: String, baseUrl: String? = effectiveBaseUrl()): Boolean {
        val base = normalizeBaseUrl(baseUrl)?.toHttpUrlOrNull() ?: return false
        val target = resolveEndpoint(url, base.toString().trimEnd('/'))?.toHttpUrlOrNull() ?: return false
        return base.scheme == target.scheme &&
            base.host.equals(target.host, ignoreCase = true) &&
            base.port == target.port
    }

    fun isAllowedArtifactUrl(url: String, baseUrl: String? = null): Boolean {
        val value = url.trim()
        if (value.isEmpty()) return false
        if (value.startsWith("https://")) {
            return value.toHttpUrlOrNull() != null
        }
        if (value.startsWith("/")) {
            if (baseUrl == null) return false
            return resolveEndpoint(value, baseUrl) != null
        }
        if (value.startsWith("http://")) {
            if (baseUrl == null) return false
            return isSameOrigin(value, baseUrl)
        }
        return false
    }
}

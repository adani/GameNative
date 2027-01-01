package app.gamenative.api

import android.app.Application
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AiServerConfigTest {

    private val sha = "a".repeat(64)

    @After
    fun tearDown() {
        AiServerConfig.resetTestOverrides()
    }

    @Test
    fun normalizesValidBaseUrlsAndRejectsInvalidOnes() {
        assertEquals("https://ai.example.com", AiServerConfig.normalizeBaseUrl("  https://ai.example.com/  "))
        assertEquals("http://10.0.2.2:8787", AiServerConfig.normalizeBaseUrl("http://10.0.2.2:8787///"))
        assertNull(AiServerConfig.normalizeBaseUrl(""))
        assertNull(AiServerConfig.normalizeBaseUrl("   "))
        assertNull(AiServerConfig.normalizeBaseUrl("ftp://ai.example.com"))
        assertNull(AiServerConfig.normalizeBaseUrl("https://ai.example.com?foo=bar"))
        assertNull(AiServerConfig.normalizeBaseUrl("https://ai.example.com#section"))
        assertNull(AiServerConfig.normalizeBaseUrl("not-a-url"))
    }

    @Test
    fun originAndArtifactUrlValidationRespectsSameOrigin() {
        val base = "http://10.0.2.2:8787"
        assertTrue(AiServerConfig.isSameOrigin("http://10.0.2.2:8787/v1/handoff", base))
        assertTrue(AiServerConfig.isSameOrigin("/v1/artifacts/a.zip", base))
        assertFalse(AiServerConfig.isSameOrigin("http://10.0.2.2:9000/v1/artifacts/a.zip", base))
        assertFalse(AiServerConfig.isSameOrigin("https://cdn.example.com/a.zip", base))

        assertTrue(AiServerConfig.isAllowedArtifactUrl("https://cdn.example.com/a.zip", null))
        assertFalse(AiServerConfig.isAllowedArtifactUrl("http://10.0.2.2:8787/v1/artifacts/a.zip", null))
        assertFalse(AiServerConfig.isAllowedArtifactUrl("/v1/artifacts/a.zip", null))

        assertTrue(AiServerConfig.isAllowedArtifactUrl("http://10.0.2.2:8787/v1/artifacts/a.zip", base))
        assertTrue(AiServerConfig.isAllowedArtifactUrl("/v1/artifacts/a.zip", base))
        assertFalse(AiServerConfig.isAllowedArtifactUrl("http://other.example.com/a.zip", base))
        assertFalse(AiServerConfig.isAllowedArtifactUrl("//evil.example.com/a.zip", base))
        assertFalse(AiServerConfig.isAllowedArtifactUrl("/v1/../secret", base))
        assertEquals("http://10.0.2.2:8787/v1/artifacts/a.zip", AiServerConfig.resolveEndpoint("/v1/artifacts/a.zip", base))
    }

    @Test
    fun supportPatchAndComponentResolveRelativeAndSameOriginUrlsWithBaseUrl() {
        val base = "http://10.0.2.2:8787"
        val patchJson = JSONObject(
            """
            {
              "v": 1,
              "patchsetId": "patch-1",
              "ops": [
                {
                  "path": "a.ini",
                  "op": "replace",
                  "originalSha256": "$sha",
                  "sha256": "$sha",
                  "size": 12,
                  "artifactUrl": "/v1/artifacts/a.ini"
                }
              ]
            }
            """.trimIndent(),
        )
        assertFalse(SupportPatch.parse(patchJson)!!.applicable)
        val parsedPatch = SupportPatch.parse(patchJson, baseUrl = base)!!
        assertTrue(parsedPatch.applicable)
        assertEquals("http://10.0.2.2:8787/v1/artifacts/a.ini", parsedPatch.ops.single().artifactUrl)

        val compJson = JSONObject(
            """
            {
              "v": 1,
              "componentId": "comp-1",
              "component": {
                "type": "turnip",
                "packageFormat": "adrenotools-zip",
                "versionName": "turnip-mock-1",
                "artifactUrl": "/v1/artifacts/turnip-mock-1.zip",
                "sha256": "$sha",
                "size": 123
              },
              "apply": {
                "key": "graphicsDriverConfig.version",
                "value": "turnip-mock-1"
              }
            }
            """.trimIndent(),
        )
        assertNull(SupportComponent.parse(compJson))
        val parsedComp = SupportComponent.parse(compJson, baseUrl = base)
        assertNotNull(parsedComp)
        assertEquals("http://10.0.2.2:8787/v1/artifacts/turnip-mock-1.zip", parsedComp?.artifactUrl)

        val foreignHttpComp = JSONObject(compJson.toString()).apply {
            getJSONObject("component").put("artifactUrl", "http://evil.example.com/a.zip")
        }
        assertNull(SupportComponent.parse(foreignHttpComp, baseUrl = base))
    }

    @Test
    fun displayLabelReflectsMockAndBaseUrl() {
        AiServerConfig.testUseMockOverride = true
        assertTrue(AiServerConfig.isConfigured())
        assertEquals(AiServerConfig.BUILT_IN_MOCK_LABEL, AiServerConfig.displayLabel())

        AiServerConfig.testUseMockOverride = false
        AiServerConfig.testBaseUrlOverride = "http://10.0.2.2:8787/"
        assertTrue(AiServerConfig.isConfigured())
        assertEquals("10.0.2.2:8787", AiServerConfig.displayLabel())
    }

    @Test
    fun releaseDisablesBuiltInMockEvenWhenMockOverrideIsTrue() {
        AiServerConfig.testDevOptionsAllowedOverride = false
        AiServerConfig.testUseMockOverride = true
        AiServerConfig.testBaseUrlOverride = ""

        assertFalse(AiServerConfig.devOptionsAllowed())
        assertFalse(AiServerConfig.useBuiltInMock())
        assertFalse(AiServerConfig.isConfigured())
        assertNull(AiServerConfig.displayLabel())
    }
}

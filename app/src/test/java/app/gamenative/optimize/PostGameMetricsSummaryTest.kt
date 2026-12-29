package app.gamenative.optimize

import app.gamenative.optimize.PostGameMetricsSummary.IssueFlag
import app.gamenative.optimize.PostGameMetricsSummary.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PostGameMetricsSummaryTest {

    @Test
    fun smoothSessionAtFpsLimiterWithCoolBatteryIsOk() {
        val m = Metrics(
            gameplaySec = 900,
            steadyFps = 59.4,
            fpsP5 = 54.2,
            stutterShare = 0.005,
            fpsCap = 60,
            refreshHz = 120.0,
            batteryTempStartC = 33,
            batteryTempC = 37,
            cpuTempMax = 68,
            gpuTempMax = 64,
            thermalPeak = 1,
        )
        val s = PostGameMetricsSummary.fromMetrics(m)
        assertEquals(59, s.avgFps)
        assertEquals(60, s.targetFps)
        assertTrue(s.targetFromLimiter)
        assertEquals(54, s.lowFps)
        assertEquals(5, s.lowFpsPercentile)
        assertEquals(37, s.batteryTempC)
        assertEquals(4, s.batteryTempDeltaC)
        assertEquals(Severity.OK, s.overallSeverity)
        assertTrue(s.flags.isEmpty())
    }

    @Test
    fun averageFpsFarBelowLimiterTargetIsFlaggedCritical() {
        val m = Metrics(
            gameplaySec = 600,
            steadyFps = 34.0,
            fpsP5 = 20.0,
            fpsCap = 60,
            refreshHz = 60.0,
            stutterShare = 0.01,
        )
        val s = PostGameMetricsSummary.fromMetrics(m)
        assertEquals(34, s.avgFps)
        assertEquals(60, s.targetFps)
        assertEquals(Severity.CRITICAL, s.avgFpsSeverity)
        assertEquals(Severity.CRITICAL, s.lowFpsSeverity)
        assertTrue(IssueFlag.AVG_FPS_BELOW_TARGET in s.flags)
        assertTrue(IssueFlag.LOW_P5_FPS in s.flags)
    }

    @Test
    fun lowP5FpsIsFlaggedEvenWhenAverageFpsLooksCloseToTarget() {
        val m = Metrics(
            gameplaySec = 600,
            steadyFps = 56.0,
            fpsP5 = 15.0,
            fpsCap = 60,
            refreshHz = 60.0,
        )
        val s = PostGameMetricsSummary.fromMetrics(m)
        assertEquals(Severity.OK, s.avgFpsSeverity)
        assertEquals(Severity.CRITICAL, s.lowFpsSeverity)
        assertFalse(IssueFlag.AVG_FPS_BELOW_TARGET in s.flags)
        assertTrue(IssueFlag.LOW_P5_FPS in s.flags)
    }

    @Test
    fun fallsBackToFpsP10WhenFpsP5IsMissingFromOlderRuns() {
        val m = Metrics(
            gameplaySec = 600,
            steadyFps = 45.0,
            fpsP10 = 26.4,
            fpsCap = 60,
        )
        val s = PostGameMetricsSummary.fromMetrics(m)
        assertEquals(26, s.lowFps)
        assertEquals(10, s.lowFpsPercentile)
        assertEquals(Severity.CRITICAL, s.lowFpsSeverity)
    }

    @Test
    fun respectsCustomHighFpsLimiterUpToRefreshRate() {
        val m = Metrics(
            gameplaySec = 600,
            steadyFps = 62.0,
            fpsCap = 90,
            refreshHz = 120.0,
        )
        val s = PostGameMetricsSummary.fromMetrics(m)
        assertEquals(90, s.targetFps)
        assertTrue(s.targetFromLimiter)
        assertEquals(Severity.WARN, s.avgFpsSeverity)
        assertTrue(IssueFlag.AVG_FPS_BELOW_TARGET in s.flags)
    }

    @Test
    fun missingContainerLimiterDefaultsTo30FpsWhileDisabledLimiterUsesDisplayTarget() {
        val smoothAtDefault30 = PostGameMetricsSummary.fromMetrics(
            Metrics(
                gameplaySec = 600,
                steadyFps = 29.0,
                fpsP5 = 24.0,
                refreshHz = 60.0,
            ),
        )
        assertEquals(30, smoothAtDefault30.targetFps)
        assertFalse(smoothAtDefault30.targetFromLimiter)
        assertEquals(Severity.OK, smoothAtDefault30.avgFpsSeverity)
        assertEquals(Severity.OK, smoothAtDefault30.lowFpsSeverity)

        val belowDefault30 = PostGameMetricsSummary.fromMetrics(
            Metrics(
                gameplaySec = 600,
                steadyFps = 19.0,
                refreshHz = 60.0,
            ),
        )
        assertEquals(30, belowDefault30.targetFps)
        assertEquals(Severity.CRITICAL, belowDefault30.avgFpsSeverity)
        assertTrue(IssueFlag.AVG_FPS_BELOW_TARGET in belowDefault30.flags)

        val limiterDisabled = PostGameMetricsSummary.fromMetrics(
            Metrics(
                gameplaySec = 600,
                steadyFps = 35.0,
                fpsCap = 0,
                refreshHz = 60.0,
            ),
        )
        assertEquals(60, limiterDisabled.targetFps)
        assertFalse(limiterDisabled.targetFromLimiter)
        assertEquals(Severity.CRITICAL, limiterDisabled.avgFpsSeverity)

        val noMetrics = PostGameMetricsSummary.fromMetrics(null, trigger = PostGameMetricsSummary.TRIGGER_NO_WINDOW)
        assertNull(noMetrics.targetFps)
    }

    @Test
    fun hotBatteryAndThermalThrottlingAreFlaggedCritical() {
        val m = Metrics(
            gameplaySec = 900,
            steadyFps = 52.0,
            fpsCap = 60,
            batteryTempStartC = 34,
            batteryTempC = 44,
            skinTempMax = 46,
            cpuTempMax = 84,
            gpuTempMax = 81,
            thermalPeak = 3,
            throttleOnsetSec = 420,
            cls = "thermal_gpu",
        )
        val s = PostGameMetricsSummary.fromMetrics(m)
        assertEquals(Severity.CRITICAL, s.thermalSeverity)
        assertEquals(7, s.throttleOnsetMin)
        assertEquals(10, s.batteryTempDeltaC)
        assertTrue(IssueFlag.DEVICE_HOT in s.flags)
        assertTrue(IssueFlag.THERMAL_THROTTLED in s.flags)
    }

    @Test
    fun suddenCrashAndFreezeTriggersDistinguishFromNormalQuit() {
        val normalQuit = Metrics(
            gameplaySec = 1500,
            sessionLengthSec = 1620,
            steadyFps = 58.0,
            exitReason = "processes_exited",
            windowSeen = true,
        )
        assertNull(PostGameMetricsSummary.detectCrashTrigger(normalQuit, windowSeen = true, sessionLengthMs = 1_620_000L, shortSessionMs = 90_000L))

        val lateCrash = Metrics(
            gameplaySec = 1500,
            sessionLengthSec = 1620,
            steadyFps = 55.0,
            exitReason = "guest_terminated",
            crashKind = "exception",
            crashCode = "c0000005",
            windowSeen = true,
        )
        assertEquals(
            PostGameMetricsSummary.TRIGGER_SUDDEN_CRASH,
            PostGameMetricsSummary.detectCrashTrigger(lateCrash, windowSeen = true, sessionLengthMs = 1_620_000L, shortSessionMs = 90_000L),
        )
        val crashSummary = PostGameMetricsSummary.fromMetrics(lateCrash, trigger = PostGameMetricsSummary.TRIGGER_SUDDEN_CRASH)
        assertTrue(crashSummary.isCrashLike)
        assertEquals("exception: c0000005", crashSummary.crashSignature)
        assertEquals(Severity.CRITICAL, crashSummary.crashSeverity)
        assertTrue(IssueFlag.SUDDEN_CRASH in crashSummary.flags)

        val frozen = Metrics(
            gameplaySec = 400,
            exitReason = "quick_menu",
            framesStoppedSec = 45,
            mainWindowMapped = true,
            windowSeen = true,
        )
        assertEquals(
            PostGameMetricsSummary.TRIGGER_FROZEN,
            PostGameMetricsSummary.detectCrashTrigger(frozen, windowSeen = true, sessionLengthMs = 400_000L, shortSessionMs = 90_000L),
        )

        val cleanQuitAt100s = Metrics(
            gameplaySec = 0,
            sessionLengthSec = 100,
            steadyFps = 55.0,
            exitReason = "guest_terminated",
            windowSeen = true,
        )
        assertNull(
            PostGameMetricsSummary.detectCrashTrigger(
                cleanQuitAt100s,
                windowSeen = true,
                sessionLengthMs = 100_000L,
                shortSessionMs = 90_000L,
            ),
        )

        val noWindow = PostGameMetricsSummary.detectCrashTrigger(null, windowSeen = false, sessionLengthMs = 15_000L, shortSessionMs = 90_000L)
        assertEquals(PostGameMetricsSummary.TRIGGER_NO_WINDOW, noWindow)
    }

    @Test
    fun toMetricsJsonContainsStructuredFieldsForAiAgent() {
        val m = Metrics(
            gameplaySec = 420,
            steadyFps = 31.0,
            fpsP5 = 14.0,
            stutterShare = 0.06,
            fpsCap = 60,
            batteryTempC = 43,
            cpuTempMax = 83,
            exitReason = "guest_terminated",
            crashKind = "device_lost",
            crashCode = "vk_error_device_lost",
        )
        val json = PostGameMetricsSummary.fromMetrics(m, trigger = PostGameMetricsSummary.TRIGGER_SUDDEN_CRASH).toMetricsJson()
        assertEquals(31, json.getInt("avg_fps"))
        assertEquals(60, json.getInt("target_fps"))
        assertEquals(14, json.getInt("fps_p5"))
        assertEquals(6, json.getInt("stutter_pct"))
        assertEquals(43, json.getInt("battery_temp_c"))
        assertEquals(83, json.getInt("cpu_temp_max_c"))
        assertEquals("device_lost", json.getString("crash_kind"))
        assertEquals("vk_error_device_lost", json.getString("crash_code"))
        assertTrue(json.getJSONArray("issues").length() >= 4)
    }
}

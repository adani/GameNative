package app.gamenative.optimize

import app.gamenative.utils.SessionReport
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PostGameTelemetryTest {

    @After
    fun tearDown() {
        SessionReport.clearLastExitSnapshots()
    }

    @Test
    fun metricsFromRunAndJsonRoundTripPreservesPostGameStats() {
        val containerConfig = JSONObject().put(
            "extraData",
            JSONObject()
                .put(OptimizeFiles.FPS_LIMITER_ENABLED_EXTRA, "true")
                .put(OptimizeFiles.FPS_LIMITER_TARGET_EXTRA, "45"),
        )
        val run = JSONObject()
            .put("session_length", 420)
            .put("total_frames", 14200L)
            .put("avg_fps", 33.8)
            .put("stutter_share", 0.042)
            .put("frame_p50_ms", 29.0)
            .put("frame_p99_ms", 64.0)
            .put("battery_temp_start_c", 35)
            .put("battery_temp_c", 44)
            .put("thermal_peak", 3)
            .put("throttle_onset_s", 240)
            .put("exit_reason", "guest_terminated")
            .put("main_window_class", "GameWindow")
            .put("container_config", containerConfig.toString())
            .put(
                "perf_by_5min",
                JSONArray()
                    .put(JSONObject().put("cpu_temp_max", 78).put("gpu_temp_max", 75).put("skin_temp_max", 43))
                    .put(JSONObject().put("cpu_temp_max", 86).put("gpu_temp_max", 82).put("skin_temp_max", 46)),
            )
            .put(
                "perf_verdict",
                JSONObject()
                    .put("gameplay_s", 300)
                    .put("fps_p5", 16.5)
                    .put("fps_p10", 21.0)
                    .put("refresh_hz", 60.0),
            )

        val parsed = Metrics.fromRun(run)
        assertEquals(300, parsed.gameplaySec)
        assertEquals(420, parsed.sessionLengthSec)
        assertEquals(14200L, parsed.totalFrames)
        assertEquals(16.5, parsed.fpsP5!!, 1e-6)
        assertEquals(21.0, parsed.fpsP10!!, 1e-6)
        assertEquals(45, parsed.fpsCap)
        assertEquals(44, parsed.batteryTempC)
        assertEquals(35, parsed.batteryTempStartC)
        assertEquals(46, parsed.skinTempMax)
        assertEquals(86, parsed.cpuTempMax)
        assertEquals(82, parsed.gpuTempMax)

        val roundTrip = Metrics.fromJson(JSONObject(parsed.toJson().toString()))!!
        assertEquals(parsed, roundTrip)
    }

    @Test
    fun fpsCapReadsDisabledLimiterAsZeroAndDefaultsMissingContainerLimiterTo30() {
        val disabledLimiter = JSONObject()
            .put("session_length", 120)
            .put(
                "container_config",
                JSONObject().put(
                    "extraData",
                    JSONObject().put(OptimizeFiles.FPS_LIMITER_ENABLED_EXTRA, "false"),
                ).toString(),
            )
        assertEquals(0, Metrics.fromRun(disabledLimiter).fpsCap)

        val missingLimiterInContainer = JSONObject()
            .put("session_length", 120)
            .put(
                "container_config",
                JSONObject().put("extraData", JSONObject()).toString(),
            )
        assertEquals(30, Metrics.fromRun(missingLimiterInContainer).fpsCap)

        val containerMissingLimiterWithConfiguredFallback = JSONObject()
            .put("session_length", 120)
            .put("fps_cap_configured", 45)
            .put(
                "container_config",
                JSONObject().put("extraData", JSONObject()).toString(),
            )
        assertEquals(45, Metrics.fromRun(containerMissingLimiterWithConfiguredFallback).fpsCap)

        val powerTargetOnly = JSONObject()
            .put("session_length", 120)
            .put("fps_cap_configured", 40)
        assertEquals(40, Metrics.fromRun(powerTargetOnly).fpsCap)

        val noCapData = JSONObject().put("session_length", 120)
        assertNull(Metrics.fromRun(noCapData).fpsCap)
    }

    @Test
    fun lastExitSnapshotIsImmediatelyAvailableByAppId() {
        SessionReport.recordLastExit(
            "STEAM_1234",
            mapOf(
                "session_length" to 38,
                "avg_fps" to 19.5,
                "exit_reason" to "guest_terminated",
                "battery_temp_c" to 43,
            ),
            recordedAtMs = 1_000L,
        )
        val snap = SessionReport.latestExitSnapshotJson("STEAM_1234", minRecordedAtMs = 500L)!!
        assertEquals(38, snap.getInt("session_length"))
        assertEquals(19.5, snap.getDouble("avg_fps"), 1e-6)
        assertEquals("guest_terminated", snap.getString("exit_reason"))
        assertEquals(43, snap.getInt("battery_temp_c"))
        assertNull(SessionReport.latestExitSnapshotJson("STEAM_1234", minRecordedAtMs = 2_000L))
        assertNull(SessionReport.latestExitSnapshotJson("STEAM_OTHER"))

        SessionReport.clearLastExit("STEAM_1234")
        assertNull(SessionReport.latestExitSnapshotJson("STEAM_1234"))
    }
}

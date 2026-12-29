package app.gamenative.optimize

import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure domain summary of a finished or crashed game session for post-game dialogs and BYO AI handoffs.
 * Evaluates actual measured FPS vs target, low-percentile dips, stutter, battery/device temperatures,
 * and sudden crash/freeze signals against explicit thresholds.
 */
data class PostGameMetricsSummary(
    val avgFps: Int? = null,
    val targetFps: Int? = null,
    val targetFromLimiter: Boolean = false,
    val lowFps: Int? = null,
    val lowFpsPercentile: Int? = null,
    val stutterPct: Int? = null,
    val frameP99Ms: Int? = null,
    val batteryTempC: Int? = null,
    val batteryTempDeltaC: Int? = null,
    val skinTempMaxC: Int? = null,
    val cpuTempMaxC: Int? = null,
    val gpuTempMaxC: Int? = null,
    val thermalPeak: Int? = null,
    val throttleOnsetMin: Int? = null,
    val durationSec: Int = 0,
    val totalFrames: Long? = null,
    val exitReason: String? = null,
    val crashKind: String? = null,
    val crashCode: String? = null,
    val framesStoppedSec: Int? = null,
    val windowSeen: Boolean = true,
    val trigger: String? = null,
    val flags: Set<IssueFlag> = emptySet(),
    val avgFpsSeverity: Severity = Severity.OK,
    val lowFpsSeverity: Severity = Severity.OK,
    val stutterSeverity: Severity = Severity.OK,
    val thermalSeverity: Severity = Severity.OK,
    val crashSeverity: Severity = Severity.OK,
) {
    enum class Severity { OK, WARN, CRITICAL }

    enum class IssueFlag {
        SUDDEN_CRASH,
        FROZEN,
        NO_WINDOW,
        EARLY_EXIT,
        AVG_FPS_BELOW_TARGET,
        LOW_P5_FPS,
        HIGH_STUTTER,
        DEVICE_HOT,
        THERMAL_THROTTLED,
    }

    val overallSeverity: Severity
        get() = listOf(crashSeverity, thermalSeverity, avgFpsSeverity, lowFpsSeverity, stutterSeverity)
            .maxByOrNull { it.ordinal } ?: Severity.OK

    val isCrashLike: Boolean
        get() = IssueFlag.SUDDEN_CRASH in flags ||
            IssueFlag.FROZEN in flags ||
            IssueFlag.NO_WINDOW in flags ||
            IssueFlag.EARLY_EXIT in flags

    val hasThermalData: Boolean
        get() = batteryTempC != null || skinTempMaxC != null || cpuTempMaxC != null ||
            gpuTempMaxC != null || (thermalPeak != null && thermalPeak > 0) || throttleOnsetMin != null

    val hasAnyStats: Boolean
        get() = avgFps != null || lowFps != null || stutterPct != null || frameP99Ms != null ||
            hasThermalData || isCrashLike || durationSec > 0 || crashKind != null

    /** Compact crash fingerprint label such as `exception: c0000005`, or null if none was captured. */
    val crashSignature: String?
        get() = listOfNotNull(crashKind?.takeIf { it.isNotBlank() }, crashCode?.takeIf { it.isNotBlank() })
            .joinToString(": ")
            .ifBlank { null }

    /** Structured JSON payload embedded into BYO AI handoff reports so agents can read exact metrics directly. */
    fun toMetricsJson(): JSONObject = JSONObject().apply {
        avgFps?.let { put("avg_fps", it) }
        targetFps?.let { put("target_fps", it) }
        if (targetFps != null) put("target_from_limiter", targetFromLimiter)
        lowFps?.let {
            put(if (lowFpsPercentile == 5) "fps_p5" else "fps_p10", it)
            put("low_fps", it)
            put("low_fps_percentile", lowFpsPercentile)
        }
        stutterPct?.let { put("stutter_pct", it) }
        frameP99Ms?.let { put("frame_p99_ms", it) }
        batteryTempC?.let { put("battery_temp_c", it) }
        batteryTempDeltaC?.let { put("battery_temp_delta_c", it) }
        skinTempMaxC?.let { put("skin_temp_max_c", it) }
        cpuTempMaxC?.let { put("cpu_temp_max_c", it) }
        gpuTempMaxC?.let { put("gpu_temp_max_c", it) }
        thermalPeak?.let { put("thermal_peak", it) }
        throttleOnsetMin?.let { put("throttle_onset_min", it) }
        if (durationSec > 0) put("duration_s", durationSec)
        totalFrames?.let { put("total_frames", it) }
        exitReason?.let { put("exit_reason", it) }
        crashKind?.let { put("crash_kind", it) }
        crashCode?.let { put("crash_code", it) }
        framesStoppedSec?.let { put("frames_stopped_s", it) }
        put("window_seen", windowSeen)
        trigger?.let { put("trigger", it) }
        if (flags.isNotEmpty()) put("issues", JSONArray(flags.map { it.name.lowercase() }))
    }

    companion object {
        const val TRIGGER_NO_WINDOW = "no_window"
        const val TRIGGER_SHORT_SESSION = "short_session"
        const val TRIGGER_SUDDEN_CRASH = "sudden_crash"
        const val TRIGGER_FROZEN = "frozen"

        // FPS & stutter thresholds
        const val AVG_FPS_WARN_SHARE = 0.85
        const val AVG_FPS_CRITICAL_SHARE = 0.65
        const val AVG_FPS_WARN_ABS = 30
        const val AVG_FPS_CRITICAL_ABS = 24

        const val LOW_FPS_WARN_SHARE = 0.60
        const val LOW_FPS_CRITICAL_SHARE = 0.45
        const val LOW_FPS_DIP_RATIO = 0.65
        const val LOW_FPS_WARN_ABS = 25
        const val LOW_FPS_CRITICAL_ABS = 18

        const val STUTTER_WARN_PCT = 2
        const val STUTTER_CRITICAL_PCT = 5

        // Thermal thresholds (°C and Android PowerManager.THERMAL_STATUS_*)
        const val BATTERY_WARN_C = 40
        const val BATTERY_CRITICAL_C = 42
        const val SKIN_WARN_C = 42
        const val SKIN_CRITICAL_C = 45
        const val CHIP_WARN_C = 75
        const val CHIP_CRITICAL_C = 80
        const val THERMAL_STATUS_MODERATE = 2
        const val THERMAL_STATUS_SEVERE = 3

        private val SELF_EXITS = setOf("guest_terminated", "processes_exited")
        private const val DEFAULT_SHORT_CRASH_SEC = 90
        const val DEFAULT_MISSING_LIMITER_FPS = 30

        /**
         * True when the session shows concrete crash evidence: a fatal guest crash fingerprint
         * (`exception`, `assert`, `device_lost`, non-syscall `unimplemented`), a force-close before
         * reaching gameplay, or a very short `guest_terminated` exit under [shortSessionSec].
         * Clean in-game quits past [shortSessionSec] without a fatal fingerprint return false.
         */
        fun isFatalCrash(metrics: Metrics, shortSessionSec: Int = DEFAULT_SHORT_CRASH_SEC): Boolean {
            if (metrics.exitReason in SELF_EXITS && OptimizeJudge.fatalFingerprint(metrics.crashKind, metrics.crashCode)) {
                return true
            }
            if (metrics.exitReason == "force_close" && OptimizeJudge.failedStart(metrics)) {
                return true
            }
            val duration = maxOf(metrics.sessionLengthSec ?: 0, metrics.gameplaySec)
            return metrics.exitReason == "guest_terminated" && duration in 1 until shortSessionSec
        }

        /**
         * Single source of truth for deciding whether a finished session should trigger the post-game crash dialog.
         * Normal user exits (quick menu or clean in-game quit without a fatal fingerprint) return null.
         */
        fun detectCrashTrigger(
            metrics: Metrics?,
            windowSeen: Boolean,
            sessionLengthMs: Long,
            shortSessionMs: Long,
        ): String? {
            val shortSec = (shortSessionMs / 1000L).toInt().coerceAtLeast(1)
            return when {
                !windowSeen -> TRIGGER_NO_WINDOW
                metrics != null && OptimizeJudge.frozen(metrics) -> TRIGGER_FROZEN
                metrics != null && isFatalCrash(metrics, shortSec) -> TRIGGER_SUDDEN_CRASH
                sessionLengthMs in 1 until shortSessionMs -> TRIGGER_SHORT_SESSION
                else -> null
            }
        }

        fun fromMetrics(
            metrics: Metrics?,
            trigger: String? = null,
            fallbackDurationSec: Int? = null,
            fallbackFpsCap: Int? = null,
        ): PostGameMetricsSummary {
            val avgFps = metrics?.steadyFps?.roundToInt()?.takeIf { it > 0 }
            val effectiveCap = metrics?.fpsCap ?: fallbackFpsCap
            val refresh = metrics?.refreshHz?.takeIf { it > 0 }
            val targetFromLimiter = effectiveCap != null && effectiveCap > 0
            val targetFps: Int? = when {
                targetFromLimiter -> {
                    val cap = effectiveCap!!.toDouble()
                    (if (refresh != null) minOf(refresh, cap) else cap).roundToInt().takeIf { it > 0 }
                }
                effectiveCap == 0 -> refresh?.let { OptimizeTarget.fpsTarget(it, 0).roundToInt().takeIf { v -> v > 0 } }
                metrics != null -> (if (refresh != null) minOf(refresh, DEFAULT_MISSING_LIMITER_FPS.toDouble()) else DEFAULT_MISSING_LIMITER_FPS.toDouble())
                    .roundToInt()
                    .takeIf { it > 0 }
                else -> null
            }

            val p5 = metrics?.fpsP5?.roundToInt()?.takeIf { it > 0 }
            val p10 = metrics?.fpsP10?.roundToInt()?.takeIf { it > 0 }
            val lowFps = p5 ?: p10
            val lowPct = when {
                p5 != null -> 5
                p10 != null -> 10
                else -> null
            }

            val stutterPct = metrics?.stutterShare?.let { (it * 100.0).roundToInt().coerceAtLeast(0) }
            val frameP99Ms = metrics?.frameTimeP99Ms?.roundToInt()?.takeIf { it > 0 }

            val batteryTempC = metrics?.batteryTempC?.takeIf { it > 0 }
            val batteryDelta = if (batteryTempC != null && metrics.batteryTempStartC != null && metrics.batteryTempStartC > 0) {
                (batteryTempC - metrics.batteryTempStartC).takeIf { it > 0 }
            } else {
                null
            }
            val skinTempMaxC = metrics?.skinTempMax?.takeIf { it > 0 }
            val cpuTempMaxC = metrics?.cpuTempMax?.takeIf { it > 0 }
            val gpuTempMaxC = metrics?.gpuTempMax?.takeIf { it > 0 }
            val thermalPeak = metrics?.thermalPeak?.takeIf { it >= 0 }
            val throttleOnsetMin = metrics?.throttleOnsetSec?.let { (it / 60).coerceAtLeast(1) }

            val durationSec = maxOf(
                metrics?.gameplaySec ?: 0,
                metrics?.sessionLengthSec ?: 0,
                fallbackDurationSec ?: 0,
            )
            val windowSeen = if (trigger == TRIGGER_NO_WINDOW) false else (metrics?.windowSeen ?: true)

            val frozen = trigger == TRIGGER_FROZEN || (metrics != null && OptimizeJudge.frozen(metrics))
            val suddenCrash = trigger == TRIGGER_SUDDEN_CRASH || (metrics != null && isFatalCrash(metrics) && !frozen)
            val noWindow = !windowSeen
            val earlyExit = trigger == TRIGGER_SHORT_SESSION && !suddenCrash && !frozen && !noWindow

            val avgSev = evaluateAvgFpsSeverity(avgFps, targetFps)
            val lowSev = evaluateLowFpsSeverity(lowFps, avgFps, targetFps)
            val stutterSev = evaluateStutterSeverity(stutterPct)
            val thermalSev = evaluateThermalSeverity(batteryTempC, skinTempMaxC, cpuTempMaxC, gpuTempMaxC, thermalPeak, throttleOnsetMin, metrics?.cls)
            val crashSev = when {
                suddenCrash || frozen || noWindow -> Severity.CRITICAL
                earlyExit -> Severity.WARN
                else -> Severity.OK
            }

            val flags = buildSet {
                if (suddenCrash) add(IssueFlag.SUDDEN_CRASH)
                if (frozen) add(IssueFlag.FROZEN)
                if (noWindow) add(IssueFlag.NO_WINDOW)
                if (earlyExit) add(IssueFlag.EARLY_EXIT)
                if (avgSev != Severity.OK) add(IssueFlag.AVG_FPS_BELOW_TARGET)
                if (lowSev != Severity.OK) add(IssueFlag.LOW_P5_FPS)
                if (stutterSev != Severity.OK) add(IssueFlag.HIGH_STUTTER)
                if ((batteryTempC ?: 0) >= BATTERY_WARN_C ||
                    (skinTempMaxC ?: 0) >= SKIN_WARN_C ||
                    (cpuTempMaxC ?: 0) >= CHIP_WARN_C ||
                    (gpuTempMaxC ?: 0) >= CHIP_WARN_C ||
                    (thermalPeak ?: 0) >= THERMAL_STATUS_MODERATE
                ) {
                    add(IssueFlag.DEVICE_HOT)
                }
                if (throttleOnsetMin != null || (thermalPeak ?: 0) >= THERMAL_STATUS_MODERATE || metrics?.cls == "thermal_gpu") {
                    add(IssueFlag.THERMAL_THROTTLED)
                }
            }

            return PostGameMetricsSummary(
                avgFps = avgFps,
                targetFps = targetFps,
                targetFromLimiter = targetFromLimiter,
                lowFps = lowFps,
                lowFpsPercentile = lowPct,
                stutterPct = stutterPct,
                frameP99Ms = frameP99Ms,
                batteryTempC = batteryTempC,
                batteryTempDeltaC = batteryDelta,
                skinTempMaxC = skinTempMaxC,
                cpuTempMaxC = cpuTempMaxC,
                gpuTempMaxC = gpuTempMaxC,
                thermalPeak = thermalPeak,
                throttleOnsetMin = throttleOnsetMin,
                durationSec = durationSec,
                totalFrames = metrics?.totalFrames,
                exitReason = metrics?.exitReason,
                crashKind = metrics?.crashKind,
                crashCode = metrics?.crashCode,
                framesStoppedSec = metrics?.framesStoppedSec,
                windowSeen = windowSeen,
                trigger = trigger,
                flags = flags,
                avgFpsSeverity = avgSev,
                lowFpsSeverity = lowSev,
                stutterSeverity = stutterSev,
                thermalSeverity = thermalSev,
                crashSeverity = crashSev,
            )
        }

        private fun evaluateAvgFpsSeverity(avgFps: Int?, targetFps: Int?): Severity {
            if (avgFps == null) return Severity.OK
            if (targetFps != null && targetFps > 0) {
                val ratio = avgFps.toDouble() / targetFps
                return when {
                    ratio < AVG_FPS_CRITICAL_SHARE || avgFps < minOf(AVG_FPS_CRITICAL_ABS, targetFps) -> Severity.CRITICAL
                    ratio < AVG_FPS_WARN_SHARE || (targetFps > AVG_FPS_WARN_ABS && avgFps < AVG_FPS_WARN_ABS) -> Severity.WARN
                    else -> Severity.OK
                }
            }
            return when {
                avgFps < AVG_FPS_CRITICAL_ABS -> Severity.CRITICAL
                avgFps < AVG_FPS_WARN_ABS -> Severity.WARN
                else -> Severity.OK
            }
        }

        private fun evaluateLowFpsSeverity(lowFps: Int?, avgFps: Int?, targetFps: Int?): Severity {
            if (lowFps == null) return Severity.OK
            val criticalByTarget = targetFps != null && targetFps > 0 && lowFps < (targetFps * LOW_FPS_CRITICAL_SHARE).roundToInt()
            val warnByTarget = targetFps != null && targetFps > 0 && lowFps < (targetFps * LOW_FPS_WARN_SHARE).roundToInt()
            val warnByDip = avgFps != null && avgFps > 0 && lowFps <= (avgFps * LOW_FPS_DIP_RATIO).roundToInt()
            val warnByAbs = (targetFps == null || targetFps > AVG_FPS_WARN_ABS) && lowFps < LOW_FPS_WARN_ABS
            return when {
                lowFps < LOW_FPS_CRITICAL_ABS || criticalByTarget -> Severity.CRITICAL
                warnByAbs || warnByTarget || warnByDip -> Severity.WARN
                else -> Severity.OK
            }
        }

        private fun evaluateStutterSeverity(stutterPct: Int?): Severity {
            if (stutterPct == null) return Severity.OK
            return when {
                stutterPct >= STUTTER_CRITICAL_PCT -> Severity.CRITICAL
                stutterPct >= STUTTER_WARN_PCT -> Severity.WARN
                else -> Severity.OK
            }
        }

        private fun evaluateThermalSeverity(
            batteryTempC: Int?,
            skinTempMaxC: Int?,
            cpuTempMaxC: Int?,
            gpuTempMaxC: Int?,
            thermalPeak: Int?,
            throttleOnsetMin: Int?,
            cls: String?,
        ): Severity {
            val critical = (batteryTempC ?: 0) >= BATTERY_CRITICAL_C ||
                (skinTempMaxC ?: 0) >= SKIN_CRITICAL_C ||
                (cpuTempMaxC ?: 0) >= CHIP_CRITICAL_C ||
                (gpuTempMaxC ?: 0) >= CHIP_CRITICAL_C ||
                (thermalPeak ?: 0) >= THERMAL_STATUS_SEVERE
            if (critical) return Severity.CRITICAL

            val warn = (batteryTempC ?: 0) >= BATTERY_WARN_C ||
                (skinTempMaxC ?: 0) >= SKIN_WARN_C ||
                (cpuTempMaxC ?: 0) >= CHIP_WARN_C ||
                (gpuTempMaxC ?: 0) >= CHIP_WARN_C ||
                (thermalPeak ?: 0) >= THERMAL_STATUS_MODERATE ||
                throttleOnsetMin != null ||
                cls == "thermal_gpu"
            return if (warn) Severity.WARN else Severity.OK
        }
    }
}

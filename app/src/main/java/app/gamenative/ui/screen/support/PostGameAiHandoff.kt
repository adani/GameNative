package app.gamenative.ui.screen.support

import android.content.Context
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.SupportApi
import app.gamenative.optimize.PostGameMetricsSummary
import app.gamenative.optimize.PostGameMetricsSummary.IssueFlag
import app.gamenative.utils.DebugReportUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Invokes the configured BYO AI agent directly from post-game performance and crash dialogs,
 * packaging structured session metrics, live container config, and any latest run log into a
 * new AI Help conversation.
 */
object PostGameAiHandoff {

    enum class Mode {
        OPTIMIZE_CONFIG,
        FIX_CRASH,
    }

    data class RequestSpec(
        val intent: String,
        val goals: List<String>,
        val symptoms: List<String>,
        val promptText: String,
    )

    sealed class Outcome {
        data class Started(
            val conversationId: String,
            val handoffError: String? = null,
        ) : Outcome()

        data object NotConfigured : Outcome()
    }

    fun buildRequestSpec(
        gameName: String,
        summary: PostGameMetricsSummary?,
        mode: Mode,
        diagnosisClass: String? = null,
    ): RequestSpec {
        val displayGame = gameName.trim().ifEmpty { "this game" }
        val flags = summary?.flags.orEmpty()
        val intent = when (mode) {
            Mode.FIX_CRASH -> AiAgentModels.INTENT_FIX
            Mode.OPTIMIZE_CONFIG -> AiAgentModels.INTENT_OPTIMIZE
        }

        val goals = buildList {
            if (mode == Mode.FIX_CRASH || summary?.isCrashLike == true) add("stability")
            if (IssueFlag.DEVICE_HOT in flags || IssueFlag.THERMAL_THROTTLED in flags || diagnosisClass == "thermal_gpu") {
                add("thermals")
                add("battery")
            }
            if (IssueFlag.AVG_FPS_BELOW_TARGET in flags || diagnosisClass in setOf("gpu", "cpu_single", "cpu_multi", "present_locked")) {
                add("performance")
            }
            if (IssueFlag.LOW_P5_FPS in flags || IssueFlag.HIGH_STUTTER in flags || diagnosisClass == "memory") {
                add("frame_pacing")
            }
            if (isEmpty()) {
                add(if (mode == Mode.FIX_CRASH) "stability" else "performance")
            }
        }.distinct()

        val symptoms = buildList {
            if (IssueFlag.NO_WINDOW in flags || IssueFlag.EARLY_EXIT in flags) {
                add("crash_on_start")
            } else if (IssueFlag.SUDDEN_CRASH in flags) {
                add(if ((summary?.durationSec ?: 0) < 90) "crash_on_start" else "crash_ingame")
            }
            if (IssueFlag.FROZEN in flags) add("hang")
            if (IssueFlag.AVG_FPS_BELOW_TARGET in flags || IssueFlag.LOW_P5_FPS in flags) add("low_fps")
            if (IssueFlag.HIGH_STUTTER in flags) add("stutter")
        }.distinct()

        val lines = buildList {
            add(
                when (mode) {
                    Mode.FIX_CRASH -> "Please diagnose and fix the container config for $displayGame after an unexpected crash or exit."
                    Mode.OPTIMIZE_CONFIG -> "Please optimize the container config for $displayGame based on my last session stats."
                },
            )
            if (summary != null && summary.hasAnyStats) {
                formatStatsLines(summary, diagnosisClass).forEach { add(it) }
            } else if (!diagnosisClass.isNullOrBlank()) {
                add("- Diagnosis: $diagnosisClass")
            }
            add("Review my current container settings and suggest specific config changes to fix or improve this.")
        }

        val prompt = lines.joinToString("\n").take(SupportApi.TEXT_MAX)
        return RequestSpec(
            intent = intent,
            goals = goals,
            symptoms = symptoms,
            promptText = prompt,
        )
    }

    private fun formatStatsLines(summary: PostGameMetricsSummary, diagnosisClass: String?): List<String> = buildList {
        if (summary.durationSec > 0) {
            add("- Session duration: ${formatDuration(summary.durationSec)}")
        }
        if (summary.isCrashLike || summary.crashSignature != null || !summary.exitReason.isNullOrBlank()) {
            val parts = buildList {
                when {
                    IssueFlag.NO_WINDOW in summary.flags -> add("game window never appeared")
                    IssueFlag.FROZEN in summary.flags -> {
                        val stopped = summary.framesStoppedSec
                        add(if (stopped != null) "froze for ${stopped}s without new frames" else "game froze")
                    }
                    IssueFlag.SUDDEN_CRASH in summary.flags -> add("crashed unexpectedly")
                    IssueFlag.EARLY_EXIT in summary.flags -> add("ended early")
                }
                summary.exitReason?.let { add("exit_reason=$it") }
                summary.crashSignature?.let { add("fingerprint=$it") }
            }
            if (parts.isNotEmpty()) add("- Exit/crash: ${parts.joinToString(", ")}")
        }
        if (summary.avgFps != null || summary.lowFps != null) {
            val fpsParts = buildList {
                summary.avgFps?.let { avg ->
                    val target = summary.targetFps
                    if (target != null) {
                        val src = if (summary.targetFromLimiter) "FPS limiter" else "display target"
                        add("avg $avg / $target fps ($src)")
                    } else {
                        add("avg $avg fps")
                    }
                }
                summary.lowFps?.let { low ->
                    val pct = summary.lowFpsPercentile ?: 5
                    add("$pct% low $low fps")
                }
            }
            if (fpsParts.isNotEmpty()) add("- Frame rate: ${fpsParts.joinToString(", ")}")
        }
        if (summary.stutterPct != null || summary.frameP99Ms != null) {
            val pacingParts = buildList {
                summary.stutterPct?.let { add("$it% stuttered frames") }
                summary.frameP99Ms?.let { add("p99 frame time ${it}ms") }
            }
            if (pacingParts.isNotEmpty()) add("- Frame pacing: ${pacingParts.joinToString(", ")}")
        }
        if (summary.hasThermalData) {
            val tempParts = buildList {
                summary.batteryTempC?.let { temp ->
                    val delta = summary.batteryTempDeltaC?.let { " (+${it}°C)" }.orEmpty()
                    add("battery ${temp}°C$delta")
                }
                summary.skinTempMaxC?.let { add("skin peak ${it}°C") }
                summary.cpuTempMaxC?.let { add("CPU peak ${it}°C") }
                summary.gpuTempMaxC?.let { add("GPU peak ${it}°C") }
                summary.throttleOnsetMin?.let { add("thermal throttling after ${it}m") }
                summary.thermalPeak?.takeIf { it >= PostGameMetricsSummary.THERMAL_STATUS_MODERATE }?.let {
                    add("thermal status $it")
                }
            }
            if (tempParts.isNotEmpty()) add("- Thermals: ${tempParts.joinToString(", ")}")
        }
        if (!diagnosisClass.isNullOrBlank()) {
            add("- Bottleneck class: $diagnosisClass")
        }
    }

    private fun formatDuration(seconds: Int): String {
        val m = seconds / 60
        val s = seconds % 60
        return when {
            m > 0 && s > 0 -> "${m}m ${s}s"
            m > 0 -> "${m}m"
            else -> "${s}s"
        }
    }

    suspend fun invoke(
        context: Context,
        appId: String,
        gameName: String,
        summary: PostGameMetricsSummary?,
        mode: Mode,
        diagnosisClass: String? = null,
    ): Outcome {
        val appCtx = context.applicationContext ?: context
        LocalSupportRepository.init(appCtx)
        if (!AiServerConfig.isConfigured()) return Outcome.NotConfigured

        val displayName = gameName.trim().ifEmpty { appId }
        val spec = buildRequestSpec(displayName, summary, mode, diagnosisClass)

        val latestLog = withContext(Dispatchers.IO) {
            runCatching { DebugReportUtils.findLatestRunLog(appCtx, appId) }.getOrNull()
        }
        val prepared = withContext(Dispatchers.IO) {
            DebugReportUtils.prepareReportForSubmission(
                context = appCtx,
                appId = appId,
                latestLog = latestLog,
                issueText = spec.promptText,
                intent = spec.intent,
                goals = spec.goals,
                symptoms = spec.symptoms,
            )
        }
        if (prepared.header.optString("gameName").isBlank()) {
            prepared.header.put("gameName", displayName)
        }
        if (prepared.header.optString("appId").isBlank()) {
            prepared.header.put("appId", appId)
        }
        summary?.takeIf { it.hasAnyStats }?.let {
            prepared.header.put("session_metrics", it.toMetricsJson())
        }
        val userAttachments = prepared.latestLog?.let { log ->
            listOf(
                SupportApi.Attachment(
                    filename = log.displayName,
                    size = log.sizeBytes,
                    url = null,
                    localPath = log.primaryLogFile.absolutePath,
                    timestampMs = log.timestampMs,
                ),
            )
        }.orEmpty()

        return withContext(kotlinx.coroutines.NonCancellable) {
            val conversation = LocalSupportRepository.createConversation(displayName, appId)
            val result = LocalSupportRepository.submitReport(
                report = prepared.header,
                attachments = prepared.attachments,
                existingConversationId = conversation.id,
                textOverride = spec.promptText,
                userAttachments = userAttachments,
            )
            when (result) {
                is ApiResult.Success -> {
                    val targetId = result.data.conversation?.id ?: conversation.id
                    SupportReportSubmitter.watchForReply(appCtx, result.data.conversation, targetId, displayName)
                    Outcome.Started(conversationId = targetId)
                }
                is ApiResult.HttpError -> Outcome.Started(
                    conversationId = conversation.id,
                    handoffError = result.message.ifBlank { "http_${result.code}" },
                )
                is ApiResult.NetworkError -> Outcome.Started(
                    conversationId = conversation.id,
                    handoffError = result.exception.message ?: "network",
                )
            }
        }
    }
}

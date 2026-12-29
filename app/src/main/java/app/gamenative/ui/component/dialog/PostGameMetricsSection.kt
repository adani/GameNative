package app.gamenative.ui.component.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.gamenative.R
import app.gamenative.optimize.PostGameMetricsSummary
import app.gamenative.optimize.PostGameMetricsSummary.IssueFlag
import app.gamenative.optimize.PostGameMetricsSummary.Severity
import app.gamenative.ui.component.MetricDeltaTile
import app.gamenative.ui.theme.PluviaTheme

private data class SessionMetricTile(
    val label: String,
    val value: String,
    val accent: Color,
    val subtitle: String? = null,
    val detail: String? = null,
    val detailColor: Color = accent,
)

@Composable
internal fun severityAccent(severity: Severity, okColor: Color): Color = when (severity) {
    Severity.CRITICAL -> PluviaTheme.colors.accentDanger
    Severity.WARN -> PluviaTheme.colors.accentWarning
    Severity.OK -> okColor
}

@Composable
internal fun formatSessionDuration(seconds: Int): String {
    val mins = seconds / 60
    val secs = seconds % 60
    return when {
        mins > 0 && secs > 0 -> stringResource(R.string.postgame_metric_duration_ms, mins, secs)
        mins > 0 -> stringResource(R.string.postgame_metric_duration_m, mins)
        else -> stringResource(R.string.postgame_metric_duration_s, secs)
    }
}

/**
 * Shared post-game metrics block showing actual measured FPS vs limiter target, 5% low FPS,
 * stutter/p99, battery/device temperatures, and crash/freeze diagnostics so the user can judge
 * whether performance was satisfactory.
 */
@Composable
fun PostGameMetricsSection(
    summary: PostGameMetricsSummary,
    modifier: Modifier = Modifier,
) {
    if (!summary.hasAnyStats) return

    val crashDetail = crashDetailLine(summary)
    val takeaways = buildTakeaways(summary)
    val tiles = buildSessionTiles(summary)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (crashDetail != null) {
            val tint = severityAccent(summary.crashSeverity, PluviaTheme.colors.accentWarning)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(PluviaTheme.shape(12.dp))
                    .background(tint.copy(alpha = 0.14f))
                    .border(1.dp, tint.copy(alpha = 0.45f), PluviaTheme.shape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (summary.crashSeverity == Severity.CRITICAL) Icons.Filled.ErrorOutline else Icons.Filled.WarningAmber,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = crashDetail,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        if (tiles.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.chunked(2).forEach { rowTiles ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowTiles.forEach { tile ->
                            MetricDeltaTile(
                                label = tile.label,
                                before = tile.subtitle,
                                after = tile.value,
                                accent = tile.accent,
                                delta = tile.detail,
                                deltaColor = tile.detailColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (rowTiles.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (takeaways.isNotEmpty()) {
            Text(
                text = takeaways.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = severityAccent(summary.overallSeverity, PluviaTheme.colors.textMuted),
            )
        }
    }
}

@Composable
private fun crashDetailLine(summary: PostGameMetricsSummary): String? {
    val parts = mutableListOf<String>()
    when {
        summary.crashSignature != null -> parts += stringResource(R.string.postgame_crash_detail_fingerprint, summary.crashSignature!!)
        IssueFlag.FROZEN in summary.flags && summary.framesStoppedSec != null ->
            parts += stringResource(R.string.postgame_crash_detail_frozen, summary.framesStoppedSec)
        IssueFlag.NO_WINDOW in summary.flags -> parts += stringResource(R.string.postgame_crash_detail_no_window)
        summary.isCrashLike && !summary.exitReason.isNullOrBlank() ->
            parts += stringResource(R.string.postgame_crash_detail_exit, summary.exitReason)
    }
    if (parts.isEmpty()) return null
    if (summary.durationSec > 0) {
        parts += formatSessionDuration(summary.durationSec)
    }
    return parts.joinToString(" · ")
}

@Composable
private fun buildTakeaways(summary: PostGameMetricsSummary): List<String> = buildList {
    if (IssueFlag.AVG_FPS_BELOW_TARGET in summary.flags && summary.targetFps != null) {
        add(stringResource(R.string.postgame_flag_fps_below_target, summary.targetFps))
    }
    if (IssueFlag.LOW_P5_FPS in summary.flags && summary.lowFps != null) {
        add(stringResource(R.string.postgame_flag_low_fps, summary.lowFpsPercentile ?: 5, summary.lowFps))
    }
    if (IssueFlag.DEVICE_HOT in summary.flags || IssueFlag.THERMAL_THROTTLED in summary.flags) {
        if (summary.batteryTempC != null && summary.batteryTempC >= PostGameMetricsSummary.BATTERY_WARN_C) {
            add(stringResource(R.string.postgame_flag_hot_battery, summary.batteryTempC))
        } else {
            add(stringResource(R.string.postgame_flag_hot_device))
        }
    }
    if (IssueFlag.HIGH_STUTTER in summary.flags && summary.stutterPct != null) {
        add(stringResource(R.string.postgame_flag_stutter, summary.stutterPct))
    }
}

@Composable
private fun buildSessionTiles(summary: PostGameMetricsSummary): List<SessionMetricTile> {
    val tiles = mutableListOf<SessionMetricTile>()

    summary.avgFps?.let { avg ->
        val accent = severityAccent(summary.avgFpsSeverity, PluviaTheme.colors.accentCyan)
        val targetLabel = summary.targetFps?.let { target ->
            stringResource(
                if (summary.targetFromLimiter) R.string.postgame_metric_target_limiter else R.string.postgame_metric_target_display,
                target,
            )
        }
        tiles += SessionMetricTile(
            label = stringResource(R.string.postgame_metric_avg_fps),
            value = stringResource(R.string.optimize_metric_fps_value, avg),
            accent = accent,
            detail = targetLabel,
            detailColor = if (summary.avgFpsSeverity == Severity.OK) PluviaTheme.colors.textMuted else accent,
        )
    }

    summary.lowFps?.let { low ->
        val accent = severityAccent(summary.lowFpsSeverity, PluviaTheme.colors.accentCyan)
        tiles += SessionMetricTile(
            label = stringResource(R.string.postgame_metric_low_fps, summary.lowFpsPercentile ?: 5),
            value = stringResource(R.string.optimize_metric_fps_value, low),
            accent = accent,
        )
    }

    if (summary.hasThermalData) {
        val accent = severityAccent(summary.thermalSeverity, PluviaTheme.colors.accentSuccess)
        val throttleDetail = summary.throttleOnsetMin?.let {
            stringResource(R.string.postgame_metric_temp_throttled, it)
        }
        val chipDetail = when {
            summary.cpuTempMaxC != null && summary.gpuTempMaxC != null ->
                stringResource(R.string.postgame_metric_chip_detail, summary.cpuTempMaxC, summary.gpuTempMaxC)
            summary.cpuTempMaxC != null -> stringResource(R.string.postgame_metric_cpu_detail, summary.cpuTempMaxC)
            summary.gpuTempMaxC != null -> stringResource(R.string.postgame_metric_gpu_detail, summary.gpuTempMaxC)
            else -> null
        }
        when {
            summary.batteryTempC != null -> {
                val deltaDetail = summary.batteryTempDeltaC?.let { stringResource(R.string.postgame_metric_temp_delta, it) }
                tiles += SessionMetricTile(
                    label = stringResource(R.string.postgame_metric_battery_temp),
                    value = stringResource(R.string.postgame_metric_temp_c, summary.batteryTempC),
                    accent = accent,
                    detail = throttleDetail ?: deltaDetail ?: chipDetail,
                    detailColor = if (summary.thermalSeverity == Severity.OK) PluviaTheme.colors.textMuted else accent,
                )
            }
            summary.skinTempMaxC != null -> {
                tiles += SessionMetricTile(
                    label = stringResource(R.string.postgame_metric_skin_temp),
                    value = stringResource(R.string.postgame_metric_temp_c, summary.skinTempMaxC),
                    accent = accent,
                    detail = throttleDetail ?: chipDetail,
                    detailColor = if (summary.thermalSeverity == Severity.OK) PluviaTheme.colors.textMuted else accent,
                )
            }
            summary.cpuTempMaxC != null || summary.gpuTempMaxC != null -> {
                val peak = maxOf(summary.cpuTempMaxC ?: 0, summary.gpuTempMaxC ?: 0)
                tiles += SessionMetricTile(
                    label = stringResource(R.string.postgame_metric_chip_temp),
                    value = stringResource(R.string.postgame_metric_temp_c, peak),
                    accent = accent,
                    detail = throttleDetail ?: chipDetail,
                    detailColor = if (summary.thermalSeverity == Severity.OK) PluviaTheme.colors.textMuted else accent,
                )
            }
            else -> {
                tiles += SessionMetricTile(
                    label = stringResource(R.string.postgame_metric_thermal),
                    value = throttleDetail ?: stringResource(R.string.postgame_metric_temp_hot),
                    accent = accent,
                )
            }
        }
    }

    when {
        summary.stutterPct != null && (summary.stutterPct > 0 || summary.frameP99Ms == null) -> {
            val accent = severityAccent(summary.stutterSeverity, PluviaTheme.colors.accentPurple)
            val p99Detail = summary.frameP99Ms?.let { stringResource(R.string.optimize_metric_ms_value, it) }
            tiles += SessionMetricTile(
                label = stringResource(R.string.postgame_metric_stutter),
                value = stringResource(R.string.optimize_metric_percent_value, summary.stutterPct),
                accent = accent,
                detail = p99Detail,
                detailColor = PluviaTheme.colors.textMuted,
            )
        }
        summary.frameP99Ms != null -> {
            tiles += SessionMetricTile(
                label = stringResource(R.string.postgame_metric_p99),
                value = stringResource(R.string.optimize_metric_ms_value, summary.frameP99Ms),
                accent = PluviaTheme.colors.accentPurple,
            )
        }
        summary.durationSec > 0 -> {
            tiles += SessionMetricTile(
                label = stringResource(R.string.postgame_metric_duration),
                value = formatSessionDuration(summary.durationSec),
                accent = PluviaTheme.colors.accentCyan,
            )
        }
    }

    return tiles.take(4)
}

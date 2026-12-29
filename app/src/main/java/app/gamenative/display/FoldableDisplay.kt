package app.gamenative.display

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import app.gamenative.PrefManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class FoldPosture {
    FOLDED,
    UNFOLDED,
}

data class UnfoldedScreenSizeMenuState(
    val items: List<String>,
    val selectedIndex: Int,
    val customWidth: String,
    val customHeight: String,
)

sealed interface UnfoldedScreenSizeSelection {
    data object SameAsFolded : UnfoldedScreenSizeSelection
    data object Custom : UnfoldedScreenSizeSelection
    data class Preset(val screenSize: String) : UnfoldedScreenSizeSelection
}

/**
 * Tracks foldable hardware capability, live fold posture, and the posture latched at game launch.
 *
 * Launch consumers read [launchPosture] instead of [currentPosture] so folding or unfolding during
 * gameplay leaves the running container resolution unchanged.
 */
object FoldableDisplay {
    const val UNFOLDED_HINGE_ANGLE_THRESHOLD = 30f
    private const val DEFAULT_WIDTH = "1280"
    private const val DEFAULT_HEIGHT = "720"

    private val stateLock = Any()
    private val _isFoldableFlow = MutableStateFlow(false)
    val isFoldableFlow: StateFlow<Boolean> = _isFoldableFlow.asStateFlow()

    @Volatile
    private var hasFoldingFeature: Boolean = false

    @Volatile
    private var hingeAngleDegrees: Float? = null

    @Volatile
    private var livePosture: FoldPosture = FoldPosture.FOLDED

    @Volatile
    private var latchedLaunchPosture: FoldPosture = FoldPosture.FOLDED

    @Volatile
    private var foldablePersisted: Boolean = false

    fun resolveFoldPosture(
        hasFoldingFeature: Boolean,
        hingeAngleDegrees: Float?,
    ): FoldPosture = when {
        hasFoldingFeature -> FoldPosture.UNFOLDED
        hingeAngleDegrees != null && hingeAngleDegrees > UNFOLDED_HINGE_ANGLE_THRESHOLD -> FoldPosture.UNFOLDED
        else -> FoldPosture.FOLDED
    }

    fun resolveContainerScreenSize(
        foldedScreenSize: String,
        unfoldedScreenSize: String,
        posture: FoldPosture,
    ): String = if (posture == FoldPosture.UNFOLDED && unfoldedScreenSize.isNotBlank()) {
        unfoldedScreenSize.trim()
    } else {
        foldedScreenSize
    }

    fun buildUnfoldedScreenSizeMenuState(
        unfoldedScreenSize: String,
        foldedScreenSize: String,
        presetEntries: List<String>,
        sameAsFoldedLabel: String,
        customLabel: String,
        formatCustomLabel: (String, String) -> String,
    ): UnfoldedScreenSizeMenuState {
        val presets = presetEntries.drop(1)
        val trimmedUnfolded = unfoldedScreenSize.trim()
        val matchedPresetIndex = if (trimmedUnfolded.isNotEmpty()) {
            presets.indexOfFirst { entry ->
                entry.substringBefore(' ').equals(trimmedUnfolded, ignoreCase = true)
            }
        } else {
            -1
        }
        val isCustom = trimmedUnfolded.isNotEmpty() && matchedPresetIndex < 0
        val customItemLabel = if (isCustom) {
            formatCustomLabel(customLabel, trimmedUnfolded)
        } else {
            customLabel
        }
        val selectedIndex = when {
            trimmedUnfolded.isEmpty() -> 0
            matchedPresetIndex >= 0 -> matchedPresetIndex + 2
            else -> 1
        }
        val (prefillWidth, prefillHeight) = parseDimensions(trimmedUnfolded)
            ?: parseDimensions(foldedScreenSize.trim())
            ?: (DEFAULT_WIDTH to DEFAULT_HEIGHT)
        return UnfoldedScreenSizeMenuState(
            items = listOf(sameAsFoldedLabel, customItemLabel) + presets,
            selectedIndex = selectedIndex,
            customWidth = prefillWidth,
            customHeight = prefillHeight,
        )
    }

    fun resolveUnfoldedScreenSizeSelection(
        index: Int,
        presetEntries: List<String>,
    ): UnfoldedScreenSizeSelection? = when (index) {
        0 -> UnfoldedScreenSizeSelection.SameAsFolded
        1 -> UnfoldedScreenSizeSelection.Custom
        else -> presetEntries.drop(1).getOrNull(index - 2)
            ?.substringBefore(' ')
            ?.takeIf { it.isNotEmpty() }
            ?.let(UnfoldedScreenSizeSelection::Preset)
    }

    private fun parseDimensions(value: String): Pair<String, String>? {
        val parts = value.lowercase().split("x")
        if (parts.size != 2) return null
        val width = parts[0].trim()
        val height = parts[1].trim()
        if (width.toIntOrNull()?.let { it > 0 } != true) return null
        if (height.toIntOrNull()?.let { it > 0 } != true) return null
        return width to height
    }

    fun isFoldableDevice(context: Context): Boolean {
        if (_isFoldableFlow.value) return true
        val hasHingeFeature = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            runCatching {
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
            }.getOrDefault(false)
        val hasHingeSensor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            runCatching {
                (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
                    ?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) != null
            }.getOrDefault(false)
        val persistedDetected = runCatching { PrefManager.foldableDeviceDetected }.getOrDefault(false)
        val detected = hasHingeFeature || hasHingeSensor || hasFoldingFeature || persistedDetected
        if (detected) {
            _isFoldableFlow.value = true
            if (persistedDetected) {
                foldablePersisted = true
            } else {
                markFoldableDetected()
            }
        }
        return detected
    }

    fun refreshHardwareDetection(context: Context) {
        isFoldableDevice(context)
    }

    fun onWindowLayoutInfo(layoutInfo: WindowLayoutInfo) {
        val observedFoldingFeature = layoutInfo.displayFeatures.any { it is FoldingFeature }
        synchronized(stateLock) {
            hasFoldingFeature = observedFoldingFeature
            recomputeLivePostureLocked()
        }
        if (observedFoldingFeature) {
            markFoldableDetected()
        }
    }

    fun onHingeAngleChanged(angleDegrees: Float) {
        synchronized(stateLock) {
            hingeAngleDegrees = angleDegrees
            recomputeLivePostureLocked()
        }
        markFoldableDetected()
    }

    fun onHingeAngleCleared() {
        synchronized(stateLock) {
            hingeAngleDegrees = null
            recomputeLivePostureLocked()
        }
    }

    fun currentPosture(): FoldPosture = livePosture

    fun captureLaunchPosture(): FoldPosture = synchronized(stateLock) {
        livePosture.also { latchedLaunchPosture = it }
    }

    fun launchPosture(): FoldPosture = latchedLaunchPosture

    @VisibleForTesting
    fun resetForTest() {
        synchronized(stateLock) {
            hasFoldingFeature = false
            hingeAngleDegrees = null
            livePosture = FoldPosture.FOLDED
            latchedLaunchPosture = FoldPosture.FOLDED
            foldablePersisted = false
            _isFoldableFlow.value = false
        }
    }

    private fun recomputeLivePostureLocked() {
        livePosture = resolveFoldPosture(hasFoldingFeature, hingeAngleDegrees)
    }

    private fun markFoldableDetected() {
        _isFoldableFlow.value = true
        if (!foldablePersisted) {
            runCatching {
                if (!PrefManager.foldableDeviceDetected) {
                    PrefManager.foldableDeviceDetected = true
                }
                foldablePersisted = true
            }
        }
    }
}

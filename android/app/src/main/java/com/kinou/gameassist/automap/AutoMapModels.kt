package com.kinou.gameassist.automap

import com.kinou.gameassist.data.model.GameProfile
import kotlin.math.hypot

enum class RecordingLayer {
    ON_FOOT,
    DRIVING
}

data class TouchSample(
    val normX: Float,
    val normY: Float,
    val timeMs: Long
)

data class TouchStroke(
    val id: Int,
    val layer: RecordingLayer,
    val samples: List<TouchSample>
) {
    val startX: Float get() = samples.firstOrNull()?.normX ?: 0f
    val startY: Float get() = samples.firstOrNull()?.normY ?: 0f
    val endX: Float get() = samples.lastOrNull()?.normX ?: 0f
    val endY: Float get() = samples.lastOrNull()?.normY ?: 0f
    val startTimeMs: Long get() = samples.firstOrNull()?.timeMs ?: 0L
    val endTimeMs: Long get() = samples.lastOrNull()?.timeMs ?: 0L
    val durationMs: Long get() = (endTimeMs - startTimeMs).coerceAtLeast(0L)

    val meanX: Float
        get() = if (samples.isEmpty()) 0f else samples.sumOf { it.normX.toDouble() }.toFloat() / samples.size

    val meanY: Float
        get() = if (samples.isEmpty()) 0f else samples.sumOf { it.normY.toDouble() }.toFloat() / samples.size

    fun displacementH(aspect: Float): Float {
        if (samples.size < 2) return 0f
        return hypot((endX - startX) * aspect, endY - startY)
    }

    fun pathLengthH(aspect: Float): Float {
        if (samples.size < 2) return 0f
        var sum = 0f
        for (i in 1 until samples.size) {
            val dx = (samples[i].normX - samples[i - 1].normX) * aspect
            val dy = samples[i].normY - samples[i - 1].normY
            sum += hypot(dx, dy)
        }
        return sum
    }

    fun maxRadiusFromStartH(aspect: Float): Float {
        if (samples.isEmpty()) return 0f
        var maxR = 0f
        val sx = startX
        val sy = startY
        for (s in samples) {
            val r = hypot((s.normX - sx) * aspect, s.normY - sy)
            if (r > maxR) maxR = r
        }
        return maxR
    }
}

data class ExclusionRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun contains(normX: Float, normY: Float): Boolean =
        normX in left..right && normY in top..bottom
}

data class TouchDeviceSpec(
    val nodePath: String,
    val name: String,
    val minX: Int,
    val maxX: Int,
    val minY: Int,
    val maxY: Int,
    val hasMtPosition: Boolean
)

data class RecordedSession(
    val screenWidth: Int,
    val screenHeight: Int,
    val safeLeft: Int,
    val safeTop: Int,
    val safeRight: Int,
    val safeBottom: Int,
    val strokes: List<TouchStroke>,
    val layerSwitchEventsMs: List<Pair<Long, RecordingLayer>>,
    val onFootScreenshotPath: String? = null,
    val drivingScreenshotPath: String? = null,
    val excludedRects: List<ExclusionRect> = emptyList()
)

data class AutoMapRecordingState(
    val isRecording: Boolean = false,
    val isArmed: Boolean = false,
    val activeLayer: RecordingLayer = RecordingLayer.ON_FOOT,
    val totalStrokes: Int = 0,
    val onFootStrokes: Int = 0,
    val drivingStrokes: Int = 0,
    val hasOnFootScreenshot: Boolean = false,
    val hasDrivingScreenshot: Boolean = false,
    val elapsedSeconds: Int = 0,
    val touchDeviceName: String = "",
    val lastCapturedHint: String = "",
    val errorMessage: String? = null
)

data class AutoMapPendingResult(
    val profile: GameProfile,
    val session: RecordedSession
)

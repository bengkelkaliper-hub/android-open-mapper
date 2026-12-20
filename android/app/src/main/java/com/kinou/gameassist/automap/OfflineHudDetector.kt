package com.kinou.gameassist.automap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import com.kinou.gameassist.data.model.CameraConfig
import com.kinou.gameassist.data.model.CameraMode
import com.kinou.gameassist.data.model.JoystickConfig
import com.kinou.gameassist.engine.SafeAreaCoordResolver
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class DetectedHudBlob(
    val normX: Float,
    val normY: Float,
    val normRadius: Float,
    val score: Float
)

data class DetectedHudLayout(
    val layer: RecordingLayer,
    val joystick: JoystickConfig,
    val camera: CameraConfig,
    val buttons: MutableList<ButtonConfig>
)

object OfflineHudDetector {

    fun detectFromScreenshotFile(
        file: File,
        targetLayer: RecordingLayer,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int
    ): DetectedHudLayout? {
        if (!file.exists()) return null
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        val gridW = 320
        val gridH = (gridW.toFloat() * bmp.height.coerceAtLeast(1) / bmp.width.coerceAtLeast(1))
            .toInt().coerceIn(72, 240)
        val scaled = Bitmap.createScaledBitmap(bmp, gridW, gridH, true)
        if (scaled != bmp) bmp.recycle()

        val pixels = IntArray(gridW * gridH)
        scaled.getPixels(pixels, 0, gridW, 0, 0, gridW, gridH)
        scaled.recycle()

        val luma = FloatArray(gridW * gridH) { idx ->
            val p = pixels[idx]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            0.299f * r + 0.587f * g + 0.114f * b
        }

        return detectFromLumaGrid(
            gridW = gridW,
            gridH = gridH,
            luma = luma,
            targetLayer = targetLayer,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
    }

    fun detectFromLumaGrid(
        gridW: Int,
        gridH: Int,
        luma: FloatArray,
        targetLayer: RecordingLayer,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int
    ): DetectedHudLayout {
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        val aspect = w / h
        val sLeft = safeLeft.toFloat()
        val sTop = safeTop.toFloat()
        val sRight = safeRight.coerceAtLeast(safeLeft + 1).toFloat()
        val sBottom = safeBottom.coerceAtLeast(safeTop + 1).toFloat()

        val blobs = extractHudBlobs(gridW, gridH, luma, aspect)

        // Left zone blobs (x < 0.44, y > 0.42)
        val leftBlobs = blobs.filter { it.normX < 0.44f && it.normY > 0.42f }
        // Right/top HUD blobs (x >= 0.50, y >= 0.10)
        val rightBlobs = blobs.filter { it.normX >= 0.50f && it.normY >= 0.10f }
            .sortedByDescending { it.score }
            .take(7)

        val joystickConfig: JoystickConfig
        val buttons = mutableListOf<ButtonConfig>()

        if (targetLayer == RecordingLayer.DRIVING) {
            joystickConfig = buildDrivingJoystick(leftBlobs, w, h, sLeft, sTop, sRight, sBottom)
            buildDrivingButtons(rightBlobs, buttons, w, h, sLeft, sTop, sRight, sBottom)
        } else {
            joystickConfig = buildOnFootJoystick(leftBlobs, w, h, sLeft, sTop, sRight, sBottom)
            buildOnFootButtons(rightBlobs, buttons, w, h, sLeft, sTop, sRight, sBottom)
        }

        val cameraConfig = if (targetLayer == RecordingLayer.ON_FOOT) {
            CameraConfig(
                enabled = true,
                mode = CameraMode.AIM,
                rectX1 = 0.56f,
                rectY1 = 0.22f,
                rectX2 = 0.80f,
                rectY2 = 0.62f,
                sensitivityX = 0.90f,
                sensitivityY = 0.70f,
                smoothing = 0.18f
            )
        } else {
            CameraConfig(enabled = false)
        }

        return DetectedHudLayout(
            layer = targetLayer,
            joystick = joystickConfig,
            camera = cameraConfig,
            buttons = buttons
        )
    }

    private fun extractHudBlobs(
        gridW: Int,
        gridH: Int,
        luma: FloatArray,
        aspect: Float
    ): List<DetectedHudBlob> {
        if (gridW < 4 || gridH < 4 || luma.size < gridW * gridH) return emptyList()

        val energy = FloatArray(gridW * gridH)
        var sum = 0.0
        var count = 0

        for (y in 1 until gridH - 1) {
            val ny = y.toFloat() / gridH
            if (ny < 0.05f || ny > 0.97f) continue
            for (x in 1 until gridW - 1) {
                val nx = x.toFloat() / gridW
                // Skip center gameplay focal area
                if (nx in 0.36f..0.60f && ny in 0.16f..0.72f) continue

                val gx = abs(luma[y * gridW + (x + 1)] - luma[y * gridW + (x - 1)])
                val gy = abs(luma[(y + 1) * gridW + x] - luma[(y - 1) * gridW + x])
                val e = gx + gy
                energy[y * gridW + x] = e
                sum += e
                count++
            }
        }
        if (count == 0) return emptyList()

        val mean = (sum / count).toFloat()
        var varSum = 0.0
        for (e in energy) {
            if (e > 0f) {
                val d = e - mean
                varSum += d * d
            }
        }
        val std = sqrt((varSum / count).toFloat())
        val thresh = max(18f, mean + 1.15f * std)

        val visited = BooleanArray(gridW * gridH)
        val rawBlobs = mutableListOf<DetectedHudBlob>()
        val queue = IntArray(gridW * gridH)

        for (sy in 1 until gridH - 1) {
            for (sx in 1 until gridW - 1) {
                val startIdx = sy * gridW + sx
                if (visited[startIdx] || energy[startIdx] < thresh) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = sx
                var maxX = sx
                var minY = sy
                var maxY = sy
                var sumX = 0f
                var sumY = 0f
                var totalE = 0f
                var pixelsInBlob = 0

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % gridW
                    val cy = cur / gridW
                    val e = energy[cur]
                    sumX += cx * e
                    sumY += cy * e
                    totalE += e
                    pixelsInBlob++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    for (dy in -2..2) {
                        val ny = cy + dy
                        if (ny <= 0 || ny >= gridH - 1) continue
                        for (dx in -2..2) {
                            val nx = cx + dx
                            if (nx <= 0 || nx >= gridW - 1) continue
                            val nIdx = ny * gridW + nx
                            if (!visited[nIdx] && energy[nIdx] >= thresh) {
                                visited[nIdx] = true
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }

                if (pixelsInBlob < 6) continue
                val bw = (maxX - minX + 1).toFloat() / gridW
                val bh = (maxY - minY + 1).toFloat() / gridH
                if (bh < 0.025f || bh > 0.34f || bw > 0.34f) continue
                val bwH = bw * aspect
                val ratio = bwH / bh.coerceAtLeast(0.001f)
                if (ratio !in 0.35f..2.8f) continue

                val normX = (sumX / totalE) / gridW
                val normY = (sumY / totalE) / gridH
                val normRadius = ((bwH + bh) * 0.25f).coerceIn(0.036f, 0.090f)
                rawBlobs.add(DetectedHudBlob(normX, normY, normRadius, totalE))
            }
        }

        // Non-Maximum Suppression (NMS)
        val sorted = rawBlobs.sortedByDescending { it.score }
        val kept = mutableListOf<DetectedHudBlob>()
        for (b in sorted) {
            val tooClose = kept.any { k ->
                hypot((k.normX - b.normX) * aspect, k.normY - b.normY) < 0.075f
            }
            if (!tooClose) kept.add(b)
        }
        return kept
    }

    private fun buildDrivingJoystick(
        leftBlobs: List<DetectedHudBlob>,
        w: Float,
        h: Float,
        sLeft: Float,
        sTop: Float,
        sRight: Float,
        sBottom: Float
    ): JoystickConfig {
        val sorted = leftBlobs.sortedByDescending { it.score }.take(4)
        for (i in sorted.indices) {
            for (j in i + 1 until sorted.size) {
                val a = sorted[i]
                val b = sorted[j]
                if (abs(a.normY - b.normY) < 0.18f && abs(a.normX - b.normX) in 0.06f..0.34f) {
                    val leftB = if (a.normX < b.normX) a else b
                    val rightB = if (a.normX < b.normX) b else a
                    val anchor = "BOTTOM_LEFT"
                    val lEnc = SafeAreaCoordResolver.encodeWithAnchor(leftB.normX * w, leftB.normY * h, anchor, sLeft, sTop, sRight, sBottom)
                    val rEnc = SafeAreaCoordResolver.encodeWithAnchor(rightB.normX * w, rightB.normY * h, anchor, sLeft, sTop, sRight, sBottom)
                    return JoystickConfig(
                        enabled = true,
                        centerX = (lEnc.x + rEnc.x) * 0.5f,
                        centerY = (lEnc.y + rEnc.y) * 0.5f,
                        radius = 0.13f,
                        deadzone = 0.10f,
                        anchor = anchor,
                        pwmSteeringEnabled = true,
                        pwmLeftX = lEnc.x,
                        pwmLeftY = lEnc.y,
                        pwmRightX = rEnc.x,
                        pwmRightY = rEnc.y,
                        pwmPeriodMs = 60L,
                        pwmFullHoldThreshold = 0.88f
                    )
                }
            }
        }
        // Fallback standard Driving PWM Steering on BOTTOM_LEFT
        return JoystickConfig(
            enabled = true,
            centerX = 0.30f,
            centerY = -0.20f,
            radius = 0.13f,
            deadzone = 0.10f,
            anchor = "BOTTOM_LEFT",
            pwmSteeringEnabled = true,
            pwmLeftX = 0.18f,
            pwmLeftY = -0.20f,
            pwmRightX = 0.44f,
            pwmRightY = -0.20f,
            pwmPeriodMs = 60L,
            pwmFullHoldThreshold = 0.88f
        )
    }

    private fun buildOnFootJoystick(
        leftBlobs: List<DetectedHudBlob>,
        w: Float,
        h: Float,
        sLeft: Float,
        sTop: Float,
        sRight: Float,
        sBottom: Float
    ): JoystickConfig {
        val mainBlob = leftBlobs.maxByOrNull { it.score }
        return if (mainBlob != null) {
            val enc = SafeAreaCoordResolver.encodeWithAnchor(mainBlob.normX * w, mainBlob.normY * h, "BOTTOM_LEFT", sLeft, sTop, sRight, sBottom)
            JoystickConfig(
                enabled = true,
                centerX = enc.x,
                centerY = enc.y,
                radius = (mainBlob.normRadius * 2.0f).coerceIn(0.10f, 0.18f),
                deadzone = 0.10f,
                anchor = "BOTTOM_LEFT"
            )
        } else {
            JoystickConfig(
                enabled = true,
                centerX = 0.34f,
                centerY = -0.26f,
                radius = 0.13f,
                deadzone = 0.10f,
                anchor = "BOTTOM_LEFT"
            )
        }
    }

    private fun buildDrivingButtons(
        rightBlobs: List<DetectedHudBlob>,
        out: MutableList<ButtonConfig>,
        w: Float,
        h: Float,
        sLeft: Float,
        sTop: Float,
        sRight: Float,
        sBottom: Float
    ) {
        val usedKeys = mutableSetOf<String>()
        var idx = 1

        val upperToggle = rightBlobs.firstOrNull { it.normY < 0.52f }
        if (upperToggle != null) {
            usedKeys.add("BUTTON_Y")
            out.add(toAnchoredButton("drv_$idx", "Exit Vehicle", "BUTTON_Y", upperToggle, ButtonMode.TAP, ButtonRole.NORMAL, "on_foot", w, h, sLeft, sTop, sRight, sBottom))
            idx++
        }

        val lower = rightBlobs.filter { it !== upperToggle }.sortedByDescending { it.normY }
        val gasBlob = lower.take(2).maxByOrNull { it.normX }
        if (gasBlob != null) {
            usedKeys.add("BUTTON_R2")
            out.add(toAnchoredButton("drv_$idx", "Gas", "BUTTON_R2", gasBlob, ButtonMode.HOLD, ButtonRole.NORMAL, null, w, h, sLeft, sTop, sRight, sBottom))
            idx++
        }

        val brakeBlob = lower.firstOrNull { it !== gasBlob }
        if (brakeBlob != null) {
            usedKeys.add("BUTTON_L2")
            out.add(toAnchoredButton("drv_$idx", "Brake / Reverse", "BUTTON_L2", brakeBlob, ButtonMode.HOLD, ButtonRole.NORMAL, null, w, h, sLeft, sTop, sRight, sBottom))
            idx++
        }

        val extraSlots = listOf(
            "BUTTON_A" to "Handbrake",
            "BUTTON_R1" to "Boost / Fire",
            "BUTTON_B" to "Horn / Action",
            "BUTTON_X" to "Camera"
        )
        var slotIdx = 0
        for (b in lower) {
            if (b === gasBlob || b === brakeBlob) continue
            while (slotIdx < extraSlots.size && extraSlots[slotIdx].first in usedKeys) slotIdx++
            if (slotIdx >= extraSlots.size) break
            val (key, lbl) = extraSlots[slotIdx++]
            usedKeys.add(key)
            out.add(toAnchoredButton("drv_$idx", lbl, key, b, ButtonMode.HOLD, ButtonRole.NORMAL, null, w, h, sLeft, sTop, sRight, sBottom))
            idx++
        }

        // Guarantee minimum usable Driving pedals if HUD was low-contrast
        if ("BUTTON_R2" !in usedKeys) {
            out.add(ButtonConfig("drv_gas_def", "Gas", "BUTTON_R2", -0.16f, -0.22f, 0.055f, ButtonMode.HOLD, ButtonRole.NORMAL, anchor = "BOTTOM_RIGHT"))
        }
        if ("BUTTON_L2" !in usedKeys) {
            out.add(ButtonConfig("drv_brk_def", "Brake / Reverse", "BUTTON_L2", -0.34f, -0.22f, 0.050f, ButtonMode.HOLD, ButtonRole.NORMAL, anchor = "BOTTOM_RIGHT"))
        }
        if ("BUTTON_Y" !in usedKeys) {
            out.add(ButtonConfig("drv_exit_def", "Exit Vehicle", "BUTTON_Y", -0.22f, 0.20f, 0.045f, ButtonMode.TAP, ButtonRole.NORMAL, anchor = "TOP_RIGHT", switchToLayerId = "on_foot", switchLayerDelayMs = 120L))
        }
    }

    private fun buildOnFootButtons(
        rightBlobs: List<DetectedHudBlob>,
        out: MutableList<ButtonConfig>,
        w: Float,
        h: Float,
        sLeft: Float,
        sTop: Float,
        sRight: Float,
        sBottom: Float
    ) {
        val usedKeys = mutableSetOf<String>()
        var idx = 1

        val upperToggle = rightBlobs.firstOrNull { it.normY < 0.45f }
        if (upperToggle != null) {
            usedKeys.add("BUTTON_Y")
            out.add(toAnchoredButton("foot_$idx", "Enter Vehicle", "BUTTON_Y", upperToggle, ButtonMode.TAP, ButtonRole.NORMAL, "driving", w, h, sLeft, sTop, sRight, sBottom))
            idx++
        }

        val rest = rightBlobs.filter { it !== upperToggle }
        val fireBlob = rest.filter { it.normY >= 0.45f }.maxByOrNull { it.score }
        if (fireBlob != null) {
            usedKeys.add("BUTTON_R2")
            out.add(toAnchoredButton("foot_$idx", "Fire", "BUTTON_R2", fireBlob, ButtonMode.HOLD, ButtonRole.FIRE, null, w, h, sLeft, sTop, sRight, sBottom))
            idx++
        }

        val slots = listOf(
            Triple("BUTTON_A", "Jump", ButtonRole.NORMAL),
            Triple("BUTTON_X", "Reload / Action", ButtonRole.RELOAD),
            Triple("BUTTON_B", "Crouch / Slide", ButtonRole.NORMAL),
            Triple("BUTTON_L2", "Aim (ADS)", ButtonRole.ADS),
            Triple("BUTTON_R1", "Grenade / Alt", ButtonRole.NORMAL)
        )
        var slotIdx = 0
        for (b in rest.sortedByDescending { it.normY }) {
            if (b === fireBlob) continue
            while (slotIdx < slots.size && slots[slotIdx].first in usedKeys) slotIdx++
            if (slotIdx >= slots.size) break
            val s = slots[slotIdx++]
            usedKeys.add(s.first)
            out.add(toAnchoredButton("foot_$idx", s.second, s.first, b, ButtonMode.HOLD, s.third, null, w, h, sLeft, sTop, sRight, sBottom))
            idx++
        }

        if ("BUTTON_R2" !in usedKeys) {
            out.add(ButtonConfig("foot_fire_def", "Fire", "BUTTON_R2", -0.18f, -0.28f, 0.055f, ButtonMode.HOLD, ButtonRole.FIRE, anchor = "BOTTOM_RIGHT"))
        }
        if ("BUTTON_A" !in usedKeys) {
            out.add(ButtonConfig("foot_jump_def", "Jump", "BUTTON_A", -0.12f, -0.45f, 0.045f, ButtonMode.TAP, ButtonRole.NORMAL, anchor = "BOTTOM_RIGHT"))
        }
    }

    private fun toAnchoredButton(
        id: String,
        label: String,
        gamepadButton: String,
        blob: DetectedHudBlob,
        mode: ButtonMode,
        role: ButtonRole,
        switchToLayerId: String?,
        w: Float,
        h: Float,
        sLeft: Float,
        sTop: Float,
        sRight: Float,
        sBottom: Float
    ): ButtonConfig {
        val enc = SafeAreaCoordResolver.screenToAnchor(blob.normX * w, blob.normY * h, sLeft, sTop, sRight, sBottom)
        return ButtonConfig(
            id = id,
            label = label,
            gamepadButton = gamepadButton,
            x = enc.x,
            y = enc.y,
            radius = blob.normRadius.coerceIn(0.038f, 0.072f),
            mode = mode,
            role = role,
            anchor = enc.anchor,
            switchToLayerId = switchToLayerId,
            switchLayerDelayMs = 120L
        )
    }
}

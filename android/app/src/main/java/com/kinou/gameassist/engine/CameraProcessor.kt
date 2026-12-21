package com.kinou.gameassist.engine

import com.kinou.gameassist.data.model.CameraConfig
import com.kinou.gameassist.data.model.CameraMode
import com.kinou.gameassist.injector.ShizukuTouchInjector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sign

class CameraProcessor(
    private val injector: ShizukuTouchInjector,
    config: CameraConfig = CameraConfig()
) {
    @Volatile var config: CameraConfig = config
        set(value) {
            // The release and the publish are one transition: a frame that captured the old mode
            // either finishes before it or sees the new one, never touches in between.
            synchronized(this) {
                // Switching swipe <-> joystick mid-press would turn the held finger into the other
                // gesture (a swipe dragged to a joystick point, or back): lift it first.
                if (value.mode != field.mode) release()
                field = value
            }
        }

    companion object {
        const val POINTER_CAM_A = 1
        const val POINTER_CAM_B = 2
    }

    @Volatile private var isActive = false
    @Volatile private var activePointerId = POINTER_CAM_A

    @Volatile private var currentX = 0.0f
    @Volatile private var currentY = 0.0f

    @Volatile private var prevSmoothDx = 0.0f
    @Volatile private var prevSmoothDy = 0.0f
    @Volatile private var aimRecenterGapFrames = 0
    @Volatile private var lastAimNanos = 0L

    /** [gyroDx]/[gyroDy] are extra pixels of camera movement from the controller gyro this frame. */
    fun process(
        rx: Float, ry: Float, isAiming: Boolean = false, isFiring: Boolean = false,
        gyroDx: Float = 0f, gyroDy: Float = 0f
    ) {
        // Snapshot local immuable de la config pour toute la frame.
        processFrame(config, rx, ry, isAiming, isFiring, gyroDx, gyroDy)
    }

    /** One frame with the [cfg] it started with; a mode change mid-frame must not touch with it. */
    internal fun processFrame(
        cfg: CameraConfig, rx: Float, ry: Float, isAiming: Boolean = false, isFiring: Boolean = false,
        gyroDx: Float = 0f, gyroDy: Float = 0f
    ) {
        if (!cfg.enabled) {
            if (isActive) release()
            return
        }
        if (cfg.mode == CameraMode.JOYSTICK) {
            processJoystick(rx, ry, cfg)
            return
        }
        if (cfg.mode == CameraMode.AIM) {
            processSmoothAim(rx, ry, cfg, isAiming, isFiring, gyroDx, gyroDy)
            return
        }

        val screenW = injector.screenWidth
        val screenH = injector.screenHeight

        val x1 = cfg.rectX1 * screenW
        val y1 = cfg.rectY1 * screenH
        val x2 = cfg.rectX2 * screenW
        val y2 = cfg.rectY2 * screenH

        val origX = (x1 + x2) / 2.0f
        val origY = (y1 + y2) / 2.0f

        val mag = hypot(rx, ry)
        val innerDeadzone = cfg.deadzone
        val outerDeadzone = cfg.outerDeadzone.coerceIn(innerDeadzone + 0.05f, 1.0f)

        // Fine-grained dynamic resolution scaling: ~17.6px per frame at max tilt for 3200px screen
        val baseStep = screenW * 0.0055f

        // Anti-Recoil computation: pulls camera downwards (positive delta Y) during weapon fire
        val isRecoilActive = cfg.antiRecoilEnabled && isFiring && (!cfg.antiRecoilAdsOnly || isAiming)
        val recoilDy = if (isRecoilActive) {
            cfg.antiRecoilSpeed.coerceIn(0.0f, 20.0f) * (baseStep * 0.012f)
        } else {
            0.0f
        }

        val gyroActive = gyroDx != 0f || gyroDy != 0f

        if (mag > innerDeadzone || recoilDy > 0f || gyroActive) {
            val adsFactor = if (cfg.adsSensitivityEnabled && isAiming) cfg.adsSensitivityMultiplier.coerceIn(0.05f, 3.0f) else 1.0f

            var targetDx = gyroDx * adsFactor
            var targetDy = recoilDy + gyroDy * adsFactor

            if (mag > innerDeadzone) {
                val normMag = ((mag - innerDeadzone) / (outerDeadzone - innerDeadzone)).coerceIn(0f, 1f)
                val rawDirX = rx / mag
                val rawDirY = ry / mag
                val dirX = if (cfg.invertX) -rawDirX else rawDirX
                val dirY = if (cfg.invertY) -rawDirY else rawDirY

                var curvedMagX: Float
                var curvedMagY: Float

                when (cfg.responseCurve) {
                    com.kinou.gameassist.data.model.ResponseCurve.LINEAR -> {
                        curvedMagX = normMag
                        curvedMagY = normMag
                    }
                    com.kinou.gameassist.data.model.ResponseCurve.STANDARD -> {
                        val curved = normMag.pow(cfg.acceleration)
                        curvedMagX = curved
                        curvedMagY = curved
                    }
                    com.kinou.gameassist.data.model.ResponseCurve.DYNAMIC -> {
                        val curved = 0.30f * normMag + 0.70f * normMag.pow(2.2f)
                        curvedMagX = curved
                        curvedMagY = curved
                    }
                    com.kinou.gameassist.data.model.ResponseCurve.DYNAMIC_BOOST -> {
                        val threshold = cfg.flickThreshold.coerceIn(0.65f, 0.95f)
                        if (normMag <= threshold) {
                            val scale = normMag / threshold
                            val base = (0.25f * scale + 0.75f * scale.pow(2.2f)) * 0.85f
                            curvedMagX = base
                            curvedMagY = base
                        } else {
                            val turboT = (normMag - threshold) / (1.0f - threshold)
                            // ADS Safety: If aiming in ADS (LT held) and safety is enabled, dampen turbo boost
                            val effectiveBoost = if (cfg.flickAdsSafety && isAiming) 1.20f else cfg.flickBoost.coerceIn(1.2f, 5.0f)

                            // Horizontal (X) gets full turbo boost for 180° turns
                            curvedMagX = 0.85f + (turboT * (effectiveBoost - 0.85f))

                            // Vertical (Y) stays stable and level to prevent aiming at the sky/ground
                            curvedMagY = 0.85f + (turboT * 0.15f)
                        }
                    }
                }

                targetDx += dirX * curvedMagX * cfg.sensitivityX * adsFactor * baseStep
                targetDy += dirY * curvedMagY * cfg.sensitivityY * adsFactor * baseStep
            }

            // Exponential moving average (EMA) smoothing
            val alpha = (1.0f - cfg.smoothing.coerceIn(0f, 0.8f))
            val smoothDx = alpha * targetDx + (1.0f - alpha) * prevSmoothDx
            val smoothDy = alpha * targetDy + (1.0f - alpha) * prevSmoothDy
            prevSmoothDx = smoothDx
            prevSmoothDy = smoothDy

            // Same lock as the config transition and release(): a mode change either happens
            // before this block (we must not press with the stale swipe) or after it (it lifts).
            synchronized(this) {
                if (config.mode != CameraMode.SWIPE) return

                if (!isActive) {
                    activePointerId = POINTER_CAM_A
                    currentX = origX
                    currentY = origY
                    injector.touchDown(activePointerId, currentX, currentY)
                    isActive = true
                }

                currentX += smoothDx
                currentY += smoothDy

                val marginX = (x2 - x1) * 0.15f
                val marginY = (y2 - y1) * 0.15f

                val hitBorder = (currentX <= x1 + marginX || currentX >= x2 - marginX ||
                                 currentY <= y1 + marginY || currentY >= y2 - marginY)

                if (hitBorder) {
                    // Dual-Pointer Interlaced Handoff for 100% stutter-free 360° rotation (Atomic Transaction)
                    val nextPointerId = if (activePointerId == POINTER_CAM_A) POINTER_CAM_B else POINTER_CAM_A

                    injector.handoff(nextPointerId, origX, origY, activePointerId, currentX, currentY)

                    activePointerId = nextPointerId
                    currentX = origX
                    currentY = origY
                } else {
                    injector.touchMove(activePointerId, currentX, currentY)
                }
            }
        } else {
            prevSmoothDx = 0.0f
            prevSmoothDy = 0.0f
            if (isActive) {
                release()
            }
        }
    }

    /**
     * Mantis Gamepad Pro / GameSir / ShootingPlus V3 style smooth camera aiming:
     * frame-rate independent dt physics, crisp human-thumb velocity curve, light EMA filter
     * (no sluggish swimming), per-frame velocity cap, and compact safe-circle recenter.
     */
    private fun processSmoothAim(
        rx: Float, ry: Float, cfg: CameraConfig,
        isAiming: Boolean, isFiring: Boolean,
        gyroDx: Float, gyroDy: Float
    ) {
        val screenW = injector.screenWidth
        val screenH = injector.screenHeight
        val x1 = cfg.rectX1 * screenW
        val y1 = cfg.rectY1 * screenH
        val x2 = cfg.rectX2 * screenW
        val y2 = cfg.rectY2 * screenH
        val origX = (x1 + x2) / 2.0f
        val origY = (y1 + y2) / 2.0f
        val limitRadius = minOf((x2 - x1) * 0.45f, (y2 - y1) * 0.45f).coerceAtLeast(screenH * 0.10f)

        val mag = hypot(rx, ry)
        val innerDeadzone = cfg.deadzone
        val outerDeadzone = cfg.outerDeadzone.coerceIn(innerDeadzone + 0.05f, 1.0f)

        val nowNanos = System.nanoTime()
        val dtSec = if (lastAimNanos == 0L) (1f / 120f) else ((nowNanos - lastAimNanos) / 1_000_000_000f).coerceIn(0.002f, 0.033f)
        lastAimNanos = nowNanos

        val basePxPerSec = screenW * 0.34f
        val isRecoilActive = cfg.antiRecoilEnabled && isFiring && (!cfg.antiRecoilAdsOnly || isAiming)
        val recoilDy = if (isRecoilActive) {
            cfg.antiRecoilSpeed.coerceIn(0.0f, 20.0f) * (screenW * 0.00014f)
        } else {
            0.0f
        }
        val gyroActive = gyroDx != 0f || gyroDy != 0f

        if (mag > innerDeadzone || recoilDy > 0f || gyroActive) {
            val adsFactor = if (cfg.adsSensitivityEnabled && isAiming) cfg.adsSensitivityMultiplier.coerceIn(0.05f, 3.0f) else 1.0f
            var targetDx = gyroDx * adsFactor
            var targetDy = recoilDy + gyroDy * adsFactor

            if (mag > innerDeadzone) {
                val normMag = ((mag - innerDeadzone) / (outerDeadzone - innerDeadzone)).coerceIn(0f, 1f)
                val rawDirX = rx / mag
                val rawDirY = ry / mag
                val dirX = if (cfg.invertX) -rawDirX else rawDirX
                val dirY = if (cfg.invertY) -rawDirY else rawDirY

                val curved = 0.15f * normMag + 0.85f * normMag.pow(1.8f)
                targetDx += dirX * curved * cfg.sensitivityX * adsFactor * basePxPerSec * dtSec
                targetDy += dirY * curved * cfg.sensitivityY * adsFactor * basePxPerSec * dtSec
            }

            val effectiveSmoothing = cfg.smoothing.coerceIn(0.05f, 0.55f)
            val alpha = 1.0f - effectiveSmoothing
            var smoothDx = alpha * targetDx + (1.0f - alpha) * prevSmoothDx
            var smoothDy = alpha * targetDy + (1.0f - alpha) * prevSmoothDy
            prevSmoothDx = smoothDx
            prevSmoothDy = smoothDy

            val maxCap = minOf(cfg.maxStepPixels.coerceAtLeast(6f), screenW * 0.015f)
            val stepMag = hypot(smoothDx, smoothDy)
            if (stepMag > maxCap) {
                val scale = maxCap / stepMag
                smoothDx *= scale
                smoothDy *= scale
            }

            synchronized(this) {
                if (config.mode != CameraMode.AIM) return
                if (aimRecenterGapFrames > 0) {
                    aimRecenterGapFrames--
                    return
                }
                if (!isActive) {
                    activePointerId = POINTER_CAM_A
                    currentX = origX
                    currentY = origY
                    injector.touchDown(activePointerId, currentX, currentY)
                    isActive = true
                }

                currentX += smoothDx
                currentY += smoothDy

                val distFromOrig = hypot(currentX - origX, currentY - origY)
                val hitBorder = distFromOrig >= limitRadius ||
                                currentX <= x1 || currentX >= x2 ||
                                currentY <= y1 || currentY >= y2
                if (hitBorder) {
                    injector.touchUp(activePointerId, currentX, currentY)
                    isActive = false
                    prevSmoothDx = 0.0f
                    prevSmoothDy = 0.0f
                    aimRecenterGapFrames = 1
                } else {
                    injector.touchMove(activePointerId, currentX, currentY)
                }
            }
        } else {
            prevSmoothDx = 0.0f
            prevSmoothDy = 0.0f
            aimRecenterGapFrames = 0
            lastAimNanos = 0L
            if (isActive) {
                release()
            }
        }
    }

    /**
     * Computes smooth aim delta (px) for dragging an already-held Fire/R2 pointer without
     * injecting its own touch finger. Writes [dx, dy] into [outDelta] (allocation-free).
     */
    fun computeDragDelta(
        rx: Float,
        ry: Float,
        isAiming: Boolean,
        isFiring: Boolean,
        gyroDx: Float,
        gyroDy: Float,
        outDelta: FloatArray,
        ignoreDisabled: Boolean = false
    ) {
        val cfg = config
        if (!cfg.enabled && !ignoreDisabled) {
            outDelta[0] = 0f
            outDelta[1] = 0f
            return
        }
        val screenW = injector.screenWidth
        val mag = hypot(rx, ry)
        val innerDeadzone = cfg.deadzone
        val outerDeadzone = cfg.outerDeadzone.coerceIn(innerDeadzone + 0.05f, 1.0f)

        val nowNanos = System.nanoTime()
        val dtSec = if (lastAimNanos == 0L) (1f / 120f) else ((nowNanos - lastAimNanos) / 1_000_000_000f).coerceIn(0.002f, 0.033f)
        lastAimNanos = nowNanos

        val basePxPerSec = screenW * 0.34f
        val isRecoilActive = cfg.antiRecoilEnabled && isFiring && (!cfg.antiRecoilAdsOnly || isAiming)
        val recoilDy = if (isRecoilActive) {
            cfg.antiRecoilSpeed.coerceIn(0.0f, 20.0f) * (screenW * 0.00014f)
        } else {
            0.0f
        }
        val gyroActive = gyroDx != 0f || gyroDy != 0f

        if (mag > innerDeadzone || recoilDy > 0f || gyroActive) {
            val adsFactor = if (cfg.adsSensitivityEnabled && isAiming) cfg.adsSensitivityMultiplier.coerceIn(0.05f, 3.0f) else 1.0f
            var targetDx = gyroDx * adsFactor
            var targetDy = recoilDy + gyroDy * adsFactor

            if (mag > innerDeadzone) {
                val normMag = ((mag - innerDeadzone) / (outerDeadzone - innerDeadzone)).coerceIn(0f, 1f)
                val rawDirX = rx / mag
                val rawDirY = ry / mag
                val dirX = if (cfg.invertX) -rawDirX else rawDirX
                val dirY = if (cfg.invertY) -rawDirY else rawDirY

                val curved = 0.15f * normMag + 0.85f * normMag.pow(1.8f)
                targetDx += dirX * curved * cfg.sensitivityX * adsFactor * basePxPerSec * dtSec
                targetDy += dirY * curved * cfg.sensitivityY * adsFactor * basePxPerSec * dtSec
            }

            val effectiveSmoothing = cfg.smoothing.coerceIn(0.05f, 0.55f)
            val alpha = 1.0f - effectiveSmoothing
            var smoothDx = alpha * targetDx + (1.0f - alpha) * prevSmoothDx
            var smoothDy = alpha * targetDy + (1.0f - alpha) * prevSmoothDy
            prevSmoothDx = smoothDx
            prevSmoothDy = smoothDy

            val maxCap = minOf(cfg.maxStepPixels.coerceAtLeast(6f), screenW * 0.015f)
            val stepMag = hypot(smoothDx, smoothDy)
            if (stepMag > maxCap) {
                val scale = maxCap / stepMag
                smoothDx *= scale
                smoothDy *= scale
            }
            outDelta[0] = smoothDx
            outDelta[1] = smoothDy
        } else {
            prevSmoothDx = 0.0f
            prevSmoothDy = 0.0f
            lastAimNanos = 0L
            outDelta[0] = 0f
            outDelta[1] = 0f
        }
    }

    /**
     * Right stick as a second joystick (twin-stick games): press the center of the camera zone,
     * hold the finger at stick direction x deflection x radius, lift when the stick is centered.
     */
    private fun processJoystick(rx: Float, ry: Float, cfg: CameraConfig) {
        val screenW = injector.screenWidth
        val screenH = injector.screenHeight
        val centerX = (cfg.rectX1 + cfg.rectX2) / 2f * screenW
        val centerY = (cfg.rectY1 + cfg.rectY2) / 2f * screenH
        val radiusPx = cfg.joystickRadius * screenH

        val mag = hypot(rx, ry)
        val innerDeadzone = cfg.deadzone
        val outerDeadzone = cfg.outerDeadzone.coerceIn(innerDeadzone + 0.05f, 1.0f)
        if (mag <= innerDeadzone) {
            if (isActive) release()
            return
        }

        val normMag = ((mag - innerDeadzone) / (outerDeadzone - innerDeadzone)).coerceIn(0f, 1f)
        val dirX = if (cfg.invertX) -rx / mag else rx / mag
        val dirY = if (cfg.invertY) -ry / mag else ry / mag
        val targetX = centerX + dirX * normMag * radiusPx
        val targetY = centerY + dirY * normMag * radiusPx

        // Same lock as release(): a concurrent reset can't strand the finger between down and move
        synchronized(this) {
            if (config.mode != CameraMode.JOYSTICK) return
            if (!isActive) {
                activePointerId = POINTER_CAM_A
                currentX = centerX
                currentY = centerY
                injector.touchDown(activePointerId, centerX, centerY)
                isActive = true
            }
            if (cfg.smoothing > 0f) {
                val alpha = 1f - cfg.smoothing.coerceIn(0f, 0.85f)
                currentX += (targetX - currentX) * alpha
                currentY += (targetY - currentY) * alpha
            } else {
                currentX = targetX
                currentY = targetY
            }
            injector.touchMove(activePointerId, currentX, currentY)
        }
    }

    fun release() {
        synchronized(this) {
            aimRecenterGapFrames = 0
            lastAimNanos = 0L
            if (isActive) {
                injector.touchUp(activePointerId, currentX, currentY)
                isActive = false
                prevSmoothDx = 0.0f
                prevSmoothDy = 0.0f
            }
        }
    }
}

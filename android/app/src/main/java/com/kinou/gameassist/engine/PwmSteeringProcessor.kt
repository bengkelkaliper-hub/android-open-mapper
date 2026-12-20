package com.kinou.gameassist.engine

import com.kinou.gameassist.data.model.JoystickConfig
import com.kinou.gameassist.injector.ShizukuTouchInjector
import kotlin.math.abs

class PwmSteeringProcessor(private val injector: ShizukuTouchInjector) {
    private var isTouchDown = false
    private var activeDir = 0 // -1 = kiri, 1 = kanan
    private var lastX = 0f
    private var lastY = 0f
    private var cycleStartMs = 0L

    fun process(lx: Float, cfg: JoystickConfig, nowMs: Long = System.currentTimeMillis()) {
        val dz = cfg.deadzone.coerceIn(0.02f, 0.5f)
        val absX = abs(lx)

        if (absX <= dz) {
            release()
            return
        }

        val dir = if (lx < 0f) -1 else 1
        val (tx, ty) = if (dir < 0) {
            SafeAreaCoordResolver.resolve(cfg.pwmLeftX, cfg.pwmLeftY, cfg.anchor, injector)
        } else {
            SafeAreaCoordResolver.resolve(cfg.pwmRightX, cfg.pwmRightY, cfg.anchor, injector)
        }

        // Jika arah belok berpindah sisi, lepas sisi lama dulu
        if (isTouchDown && dir != activeDir) {
            release()
        }
        activeDir = dir

        val fullHold = cfg.pwmFullHoldThreshold.coerceIn(dz + 0.1f, 0.98f)
        val shouldPress = if (absX >= fullHold) {
            true
        } else {
            val norm = ((absX - dz) / (fullHold - dz)).coerceIn(0f, 1f)
            val periodMs = cfg.pwmPeriodMs.coerceIn(30L, 200L)
            val duty = 0.22f + norm * (0.90f - 0.22f)
            if (cycleStartMs == 0L) cycleStartMs = nowMs
            val phaseMs = (nowMs - cycleStartMs) % periodMs
            phaseMs < (periodMs * duty).toLong()
        }

        if (shouldPress) {
            if (!isTouchDown) {
                injector.touchDown(MovementProcessor.POINTER_JOYSTICK, tx, ty)
                isTouchDown = true
            }
            lastX = tx
            lastY = ty
        } else if (isTouchDown) {
            injector.touchUp(MovementProcessor.POINTER_JOYSTICK, lastX, lastY)
            isTouchDown = false
        }
    }

    fun release() {
        if (isTouchDown) {
            injector.touchUp(MovementProcessor.POINTER_JOYSTICK, lastX, lastY)
            isTouchDown = false
        }
        activeDir = 0
        cycleStartMs = 0L
    }
}

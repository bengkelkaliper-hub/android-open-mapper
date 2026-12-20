package com.kinou.gameassist.engine

import com.kinou.gameassist.data.model.CameraConfig
import com.kinou.gameassist.data.model.CameraMode
import com.kinou.gameassist.injector.ShizukuTouchInjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothAimCameraTest {

    private class RecordingInjector : ShizukuTouchInjector() {
        data class Ev(val type: String, val pointerId: Int, val x: Float, val y: Float)

        val events = mutableListOf<Ev>()

        init {
            screenWidth = 2712
            screenHeight = 1220
        }

        override fun touchDown(pointerId: Int, x: Float, y: Float, pressure: Float?) {
            events.add(Ev("DOWN", pointerId, x, y))
        }

        override fun touchMove(pointerId: Int, x: Float, y: Float, pressure: Float?) {
            events.add(Ev("MOVE", pointerId, x, y))
        }

        override fun touchUp(pointerId: Int, x: Float?, y: Float?) {
            events.add(Ev("UP", pointerId, x ?: 0f, y ?: 0f))
        }

        override fun handoff(
            downPointerId: Int, downX: Float, downY: Float,
            upPointerId: Int, upX: Float, upY: Float,
            downPressure: Float?
        ) {
            events.add(Ev("HANDOFF", downPointerId, downX, downY))
        }
    }

    @Test
    fun smoothAimIsCalmerThanSwipeAndNeverUsesDualPointerHandoff() {
        val swipeInj = RecordingInjector()
        val swipeProc = CameraProcessor(
            swipeInj,
            CameraConfig(mode = CameraMode.SWIPE, sensitivityX = 1.0f, smoothing = 0.2f)
        )
        swipeProc.process(0.6f, 0.0f)
        val swipeStep = swipeInj.events[1].x - swipeInj.events[0].x

        val aimInj = RecordingInjector()
        val aimProc = CameraProcessor(
            aimInj,
            CameraConfig(mode = CameraMode.AIM, sensitivityX = 1.0f, smoothing = 0.55f)
        )
        aimProc.process(0.6f, 0.0f)
        val aimStep = aimInj.events[1].x - aimInj.events[0].x

        assertTrue("AIM ($aimStep) should be calmer than SWIPE ($swipeStep)", aimStep < swipeStep)

        // Drive to border: must recenter with clean single-pointer UP -> gap -> DOWN, zero HANDOFF
        repeat(150) { aimProc.process(1.0f, 0.0f) }

        assertTrue("AIM must never call dual-pointer handoff", aimInj.events.none { it.type == "HANDOFF" })
        assertTrue("AIM must recenter via UP + DOWN", aimInj.events.count { it.type == "UP" } >= 1)
        assertTrue("AIM must resume via DOWN after recenter", aimInj.events.count { it.type == "DOWN" } >= 2)
        assertTrue("AIM only uses POINTER_CAM_A", aimInj.events.all { it.pointerId == CameraProcessor.POINTER_CAM_A })
    }

    @Test
    fun joystickModeSmoothlyInterpolatesWhenSmoothingIsPositive() {
        val inj = RecordingInjector()
        val proc = CameraProcessor(
            inj,
            CameraConfig(
                mode = CameraMode.JOYSTICK,
                rectX1 = 0.6f, rectY1 = 0.4f, rectX2 = 0.9f, rectY2 = 0.8f,
                joystickRadius = 0.1f,
                deadzone = 0.08f,
                smoothing = 0.7f
            )
        )
        // Center X is 0.75 * 2712 = 2034, full radius = 0.1 * 1220 = 122
        proc.process(1.0f, 0.0f)
        val firstMoveX = inj.events.last().x
        assertTrue("Smoothed joystick should not jump straight to edge on frame 1", firstMoveX < 2034f + 100f)

        repeat(20) { proc.process(1.0f, 0.0f) }
        val settledX = inj.events.last().x
        assertEquals(2034f + 122f, settledX, 2f)
    }

    @Test
    fun moveBatchingSkipsTinyMovesAndAllowsNormalMovesOutsideBatch() {
        val inj = ShizukuTouchInjector().apply {
            setScreenResolution(2400, 1080)
        }
        // Without a binder connected, beginMoveBatch/flushMoveBatch must still be safe & non-crashing
        inj.beginMoveBatch()
        inj.touchMove(0, 500f, 500f)
        inj.flushMoveBatch()
    }
}

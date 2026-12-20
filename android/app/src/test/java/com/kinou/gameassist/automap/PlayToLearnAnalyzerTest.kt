package com.kinou.gameassist.automap

import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayToLearnAnalyzerTest {

    private fun tapStroke(id: Int, layer: RecordingLayer, x: Float, y: Float, t0: Long, dur: Long): TouchStroke {
        return TouchStroke(
            id = id,
            layer = layer,
            samples = listOf(
                TouchSample(x, y, t0),
                TouchSample(x + 0.002f, y + 0.001f, t0 + dur)
            )
        )
    }

    private fun swipeStroke(id: Int, layer: RecordingLayer, x0: Float, y0: Float, x1: Float, y1: Float, t0: Long, dur: Long): TouchStroke {
        return TouchStroke(
            id = id,
            layer = layer,
            samples = listOf(
                TouchSample(x0, y0, t0),
                TouchSample((x0 + x1) * 0.5f, (y0 + y1) * 0.5f, t0 + dur / 2),
                TouchSample(x1, y1, t0 + dur)
            )
        )
    }

    @Test
    fun analyzesTwoLayerSessionWithJoystickCameraFixedSwipePwmAndSwitch() {
        val strokes = mutableListOf<TouchStroke>()
        var nextId = 1

        // On-Foot: left joystick (long circular drag)
        strokes.add(
            TouchStroke(
                id = nextId++,
                layer = RecordingLayer.ON_FOOT,
                samples = listOf(
                    TouchSample(0.18f, 0.72f, 1000L),
                    TouchSample(0.18f, 0.62f, 1150L),
                    TouchSample(0.24f, 0.65f, 1300L),
                    TouchSample(0.14f, 0.75f, 1450L),
                    TouchSample(0.18f, 0.72f, 1650L)
                )
            )
        )

        // On-Foot: camera swipes on right side
        strokes.add(swipeStroke(nextId++, RecordingLayer.ON_FOOT, 0.62f, 0.40f, 0.78f, 0.42f, 2000L, 350L))
        strokes.add(swipeStroke(nextId++, RecordingLayer.ON_FOOT, 0.70f, 0.35f, 0.55f, 0.48f, 2500L, 380L))

        // On-Foot: Fire button (hold, repeated bottom-right)
        strokes.add(tapStroke(nextId++, RecordingLayer.ON_FOOT, 0.85f, 0.72f, 3000L, 500L))
        strokes.add(tapStroke(nextId++, RecordingLayer.ON_FOOT, 0.855f, 0.715f, 3700L, 450L))

        // On-Foot: Fixed Swipe (weapon switch) repeated twice
        strokes.add(swipeStroke(nextId++, RecordingLayer.ON_FOOT, 0.82f, 0.16f, 0.90f, 0.16f, 4500L, 100L))
        strokes.add(swipeStroke(nextId++, RecordingLayer.ON_FOOT, 0.825f, 0.162f, 0.902f, 0.158f, 5000L, 110L))

        // On-Foot: Enter Vehicle tap right before layer switch at 6500ms
        strokes.add(tapStroke(nextId++, RecordingLayer.ON_FOOT, 0.76f, 0.25f, 6000L, 60L))

        // Driving: Left/Right PWM steering taps
        strokes.add(tapStroke(nextId++, RecordingLayer.DRIVING, 0.12f, 0.78f, 7000L, 180L))
        strokes.add(tapStroke(nextId++, RecordingLayer.DRIVING, 0.26f, 0.78f, 7400L, 190L))

        // Driving: Gas & Brake
        strokes.add(tapStroke(nextId++, RecordingLayer.DRIVING, 0.88f, 0.78f, 8000L, 900L))
        strokes.add(tapStroke(nextId++, RecordingLayer.DRIVING, 0.74f, 0.78f, 9200L, 400L))

        val session = RecordedSession(
            screenWidth = 2400,
            screenHeight = 1080,
            safeLeft = 0,
            safeTop = 0,
            safeRight = 2400,
            safeBottom = 1080,
            strokes = strokes,
            layerSwitchEventsMs = listOf(6500L to RecordingLayer.DRIVING)
        )

        val profile = PlayToLearnAnalyzer.analyze(session, "Payback 3 Test", "net.apex_designs.payback2")
        assertEquals(2, profile.layers.size)
        assertEquals("on_foot", profile.defaultLayerId)

        val onFoot = profile.layers[0]
        assertTrue(onFoot.joystick.enabled)
        assertNotNull(onFoot.joystick.anchor)
        assertTrue(onFoot.camera.enabled)

        val fireBtn = onFoot.buttons.firstOrNull { it.gamepadButton == "BUTTON_R2" }
        assertNotNull(fireBtn)
        assertEquals(ButtonRole.FIRE, fireBtn!!.role)
        assertEquals(ButtonMode.HOLD, fireBtn.mode)

        val switchBtn = onFoot.buttons.firstOrNull { it.switchToLayerId == "driving" }
        assertNotNull(switchBtn)
        assertEquals("BUTTON_Y", switchBtn!!.gamepadButton)

        val swipeBtn = onFoot.buttons.firstOrNull { it.swipeEndX != null }
        assertNotNull(swipeBtn)

        val driving = profile.layers[1]
        assertTrue(driving.joystick.pwmSteeringEnabled)
        assertEquals("BOTTOM_LEFT", driving.joystick.anchor)
        assertNotNull(driving.buttons.firstOrNull { it.gamepadButton == "BUTTON_R2" })
        assertNotNull(driving.buttons.firstOrNull { it.gamepadButton == "BUTTON_L2" })
    }
}

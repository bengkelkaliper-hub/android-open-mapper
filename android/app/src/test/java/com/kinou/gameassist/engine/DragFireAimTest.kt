package com.kinou.gameassist.engine

import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import com.kinou.gameassist.data.model.CameraConfig
import com.kinou.gameassist.data.model.CameraMode
import com.kinou.gameassist.injector.ShizukuTouchInjector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DragFireAimTest {

    private class RecordingInjector : ShizukuTouchInjector() {
        data class TouchEventRecord(val action: String, val pointerId: Int, val x: Float, val y: Float)

        val events = mutableListOf<TouchEventRecord>()

        init {
            screenWidth = 2400
            screenHeight = 1080
        }

        override fun touchDown(pointerId: Int, x: Float, y: Float, pressure: Float?) {
            events.add(TouchEventRecord("DOWN", pointerId, x, y))
        }

        override fun touchMove(pointerId: Int, x: Float, y: Float, pressure: Float?) {
            events.add(TouchEventRecord("MOVE", pointerId, x, y))
        }

        override fun touchUp(pointerId: Int, x: Float?, y: Float?) {
            events.add(TouchEventRecord("UP", pointerId, x ?: 0f, y ?: 0f))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun dragFireToAimIsOffByDefaultAndSerializes() {
        assertFalse(CameraConfig().dragFireToAim)
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val encoded = json.encodeToString(CameraConfig(dragFireToAim = true))
        val decoded = json.decodeFromString(CameraConfig.serializer(), encoded)
        assertTrue(decoded.dragFireToAim)
    }

    @Test
    fun holdingR2WithAnyStandardRoleTracksAndDragsFirePointer() {
        val injector = RecordingInjector()
        val bp = ButtonProcessor(injector, scope)
        val cam = CameraProcessor(
            injector,
            CameraConfig(enabled = true, mode = CameraMode.AIM, dragFireToAim = true, sensitivityX = 1.0f, sensitivityY = 1.0f)
        )

        // Even if the user bound R2 with role = ADS (as in live Payback 3 profile), it should track for drag-fire
        bp.updateButtons(
            listOf(
                ButtonConfig(
                    id = "fire_r2",
                    label = "Fire",
                    gamepadButton = "BUTTON_R2",
                    x = 0.87f,
                    y = 0.68f,
                    mode = ButtonMode.HOLD,
                    role = ButtonRole.ADS
                )
            )
        )

        bp.onButtonDown("BUTTON_R2")
        assertTrue(bp.hasHeldFirePointer())
        assertEquals(1, injector.events.size)
        assertEquals("DOWN", injector.events[0].action)
        val firePid = injector.events[0].pointerId
        assertTrue("Fire pointer id should be >= 3", firePid >= ButtonProcessor.POINTER_BUTTON_START)

        val delta = FloatArray(2)
        cam.computeDragDelta(1.0f, 0.0f, isAiming = true, isFiring = true, gyroDx = 0f, gyroDy = 0f, outDelta = delta)
        assertTrue("Right stick should produce positive dx", delta[0] > 0f)

        bp.dragHeldFirePointer(delta[0], delta[1])
        assertEquals("MOVE", injector.events.last().action)
        assertEquals(firePid, injector.events.last().pointerId)
        assertTrue(injector.events.last().x > 0.87f * 2400f)

        // Release R2 lifts at the dragged coordinate and clears heldFirePointer
        val lastX = injector.events.last().x
        bp.onButtonUp("BUTTON_R2")
        assertFalse(bp.hasHeldFirePointer())
        assertEquals("UP", injector.events.last().action)
        assertEquals(firePid, injector.events.last().pointerId)
        assertEquals(lastX, injector.events.last().x, 0.01f)
    }

    @Test
    fun draggingPastScreenEdgeRecentersWithOneFrameGapAndSafeRelease() {
        val injector = RecordingInjector()
        val bp = ButtonProcessor(injector, scope)
        bp.updateButtons(
            listOf(
                ButtonConfig(
                    id = "fire_r2",
                    label = "Fire",
                    gamepadButton = "BUTTON_R2",
                    x = 0.90f,
                    y = 0.68f,
                    mode = ButtonMode.HOLD,
                    role = ButtonRole.FIRE
                )
            )
        )

        bp.onButtonDown("BUTTON_R2")
        val firePid = injector.events[0].pointerId

        // Push past 0.98 * 2400 (2352px) from 2160px
        bp.dragHeldFirePointer(250f, 0f)
        assertEquals("UP", injector.events.last().action)
        assertEquals(firePid, injector.events.last().pointerId)

        // Next frame is 1-frame gap -> re-presses at origin (2160px)
        bp.dragHeldFirePointer(10f, 0f)
        assertEquals("DOWN", injector.events.last().action)
        assertEquals(0.90f * 2400f, injector.events.last().x, 0.01f)

        // If released during gap, no duplicate UP should be sent
        bp.dragHeldFirePointer(250f, 0f) // hits edge -> UP
        val upCountBeforeRelease = injector.events.count { it.action == "UP" }
        bp.onButtonUp("BUTTON_R2")
        val upCountAfterRelease = injector.events.count { it.action == "UP" }
        assertEquals(upCountBeforeRelease, upCountAfterRelease)
        assertFalse(bp.hasHeldFirePointer())
    }

    @Test
    fun buttonConfigDragToAimDefaultsFalseAndSerializes() {
        val def = ButtonConfig(id = "b1", label = "Shoot", gamepadButton = "BUTTON_R1", x = 0.8f, y = 0.6f)
        assertFalse(def.dragToAim)
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val encoded = json.encodeToString(def.copy(dragToAim = true))
        val decoded = json.decodeFromString(ButtonConfig.serializer(), encoded)
        assertTrue(decoded.dragToAim)
    }

    @Test
    fun anyButtonWithDragToAimDragsItsOwnPointerWhileR2GasStaysStationary() {
        val injector = RecordingInjector()
        val bp = ButtonProcessor(injector, scope)
        val cam = CameraProcessor(
            injector,
            CameraConfig(enabled = false, mode = CameraMode.AIM, sensitivityX = 1.0f, sensitivityY = 1.0f)
        )

        bp.updateButtons(
            listOf(
                ButtonConfig(
                    id = "drv_gas",
                    label = "Gas",
                    gamepadButton = "BUTTON_R2",
                    x = 0.88f,
                    y = 0.80f,
                    mode = ButtonMode.HOLD,
                    role = ButtonRole.NORMAL,
                    dragToAim = false
                ),
                ButtonConfig(
                    id = "drv_shoot",
                    label = "Car Shoot",
                    gamepadButton = "BUTTON_R1",
                    x = 0.80f,
                    y = 0.60f,
                    mode = ButtonMode.HOLD,
                    role = ButtonRole.NORMAL,
                    dragToAim = true
                )
            )
        )

        bp.onButtonDown("BUTTON_R2")
        val gasPid = injector.events.last().pointerId
        bp.onButtonDown("BUTTON_R1")
        val shootPid = injector.events.last().pointerId

        assertTrue(bp.hasExplicitDragAimPointer())
        val delta = FloatArray(2)
        cam.computeDragDelta(1.0f, 0.0f, isAiming = false, isFiring = true, gyroDx = 0f, gyroDy = 0f, outDelta = delta, ignoreDisabled = true)
        assertTrue("Driving dragToAim should compute dx even when camera.enabled == false", delta[0] > 0f)

        bp.dragHeldFirePointer(delta[0], delta[1], explicitOnly = true)
        val moves = injector.events.filter { it.action == "MOVE" }
        assertTrue(moves.isNotEmpty())
        assertTrue("Only R1 Car Shoot should move", moves.all { it.pointerId == shootPid })
        assertFalse("R2 Gas must stay stationary", moves.any { it.pointerId == gasPid })
    }

    @Test
    fun singleGamepadButtonTriggersMultiTouchOnMultipleScreenPoints() {
        val injector = RecordingInjector()
        val bp = ButtonProcessor(injector, scope)
        bp.updateButtons(
            listOf(
                ButtonConfig(id = "m1", label = "Multi", gamepadButton = "BUTTON_A", x = 0.2f, y = 0.3f, mode = ButtonMode.HOLD),
                ButtonConfig(id = "m2", label = "Multi", gamepadButton = "BUTTON_A", x = 0.5f, y = 0.5f, mode = ButtonMode.HOLD),
                ButtonConfig(id = "m3", label = "Multi", gamepadButton = "BUTTON_A", x = 0.8f, y = 0.7f, mode = ButtonMode.HOLD)
            )
        )

        bp.onButtonDown("BUTTON_A")
        val downs = injector.events.filter { it.action == "DOWN" }
        assertEquals(3, downs.size)
        assertEquals(3, downs.map { it.pointerId }.toSet().size)

        bp.onButtonUp("BUTTON_A")
        val ups = injector.events.filter { it.action == "UP" }
        assertEquals(3, ups.size)
        assertEquals(downs.map { it.pointerId }.toSet(), ups.map { it.pointerId }.toSet())
    }
}

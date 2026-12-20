package com.kinou.gameassist.automap

import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantHudScannerTest {

    @Test
    fun parsesForegroundPackageFromAndroid16DumpsysWindow() {
        val dumpsys = """
              mCurrentFocus=Window{74d9c1b u0 NotificationShade}
              mFocusedApp=ActivityRecord{112745247 u0 net.apex_designs.pb3/com.unity3d.player.UnityPlayerActivity t2}
        """.trimIndent()
        assertEquals("net.apex_designs.pb3", TouchEvdevRecorder.parseForegroundPackage(dumpsys))

        val launcherOnly = """
              mCurrentFocus=Window{1234 u0 com.miui.home/com.miui.home.launcher.Launcher}
              mFocusedApp=ActivityRecord{1234 u0 com.kinou.gameassist/.MainActivity t1}
        """.trimIndent()
        assertEquals(null, TouchEvdevRecorder.parseForegroundPackage(launcherOnly))
    }

    @Test
    fun parsesFullHudJsonAndMergesTwoLayers() {
        val onFootJson = """
            ```json
            {
              "hud_mode": "on_foot",
              "joystick": {"enabled": true, "box_2d": [600, 110, 840, 290]},
              "pwm_steering": {"enabled": false},
              "camera_zone": {"enabled": true, "x1": 560, "y1": 220, "x2": 800, "y2": 620},
              "buttons": [
                {"box_2d": [650, 800, 790, 900], "label": "Fire", "gamepad_button": "BUTTON_R2", "role": "fire", "mode": "HOLD", "is_vehicle_toggle": false},
                {"box_2d": [190, 730, 290, 830], "label": "Enter Car", "gamepad_button": "BUTTON_Y", "role": "normal", "mode": "TAP", "is_vehicle_toggle": true},
                {"x": 820, "y": 160, "radius": 42, "label": "Next Weapon", "gamepad_button": "BUTTON_L1", "role": "normal", "mode": "TAP", "is_vehicle_toggle": false, "swipe_end_x": 920, "swipe_end_y": 160}
              ]
            }
            ```
        """.trimIndent()

        val onFoot = InstantHudScanner.parseFullHudLayout(
            onFootJson, RecordingLayer.ON_FOOT,
            2712, 1220, 117, 0, 2712, 1220
        )
        assertTrue(onFoot.joystick.enabled)
        assertEquals(0.20f, onFoot.joystick.centerX, 0.01f)
        assertEquals(0.72f, onFoot.joystick.centerY, 0.01f)
        assertTrue(onFoot.camera.enabled)
        assertEquals(3, onFoot.buttons.size)
        assertEquals(0.85f, onFoot.buttons[0].x, 0.01f)
        assertEquals(0.72f, onFoot.buttons[0].y, 0.01f)
        assertEquals(null, onFoot.buttons[0].anchor)
        assertEquals(ButtonRole.FIRE, onFoot.buttons[0].role)
        assertEquals("driving", onFoot.buttons[1].switchToLayerId)
        assertNotNull(onFoot.buttons[2].swipeEndX)

        val drivingJson = """
            {
              "hud_mode": "driving",
              "joystick": {"enabled": false},
              "pwm_steering": {"enabled": true, "left_box_2d": [700, 80, 860, 180], "right_box_2d": [700, 200, 860, 300]},
              "camera_zone": {"enabled": false},
              "buttons": [
                {"box_2d": [700, 820, 860, 940], "label": "Gas", "gamepad_button": "BUTTON_R2", "role": "normal", "mode": "HOLD", "is_vehicle_toggle": false},
                {"box_2d": [700, 680, 860, 800], "label": "Brake", "gamepad_button": "BUTTON_L2", "role": "normal", "mode": "HOLD", "is_vehicle_toggle": false},
                {"box_2d": [190, 730, 290, 830], "label": "Exit Car", "gamepad_button": "BUTTON_Y", "role": "normal", "mode": "TAP", "is_vehicle_toggle": true}
              ]
            }
        """.trimIndent()

        val driving = InstantHudScanner.parseFullHudLayout(
            drivingJson, RecordingLayer.DRIVING,
            2712, 1220, 117, 0, 2712, 1220
        )
        assertTrue(driving.joystick.pwmSteeringEnabled)
        assertFalse(driving.camera.enabled)
        assertEquals("on_foot", driving.buttons[2].switchToLayerId)

        val step1 = InstantHudScanner.mergeDetectedLayerIntoProfile(null, onFoot, "net.apex_designs.pb3")
        val step2 = InstantHudScanner.mergeDetectedLayerIntoProfile(step1, driving, "net.apex_designs.pb3")

        assertEquals("Payback 3 (Auto-Map)", step2.name)
        assertEquals("net.apex_designs.pb3", step2.packageName)
        assertEquals(2, step2.layers.size)
        assertEquals("on_foot", step2.defaultLayerId)
        assertTrue(step2.layers[1].joystick.pwmSteeringEnabled)
    }

    @Test
    fun offlineDetectorFindsButtonsAndPwmSteeringInSyntheticHudGrid() {
        val gw = 160
        val gh = 72
        val luma = FloatArray(gw * gh) { 25f }

        fun drawBox(cxNorm: Float, cyNorm: Float, rNorm: Float) {
            val cx = (cxNorm * gw).toInt()
            val cy = (cyNorm * gh).toInt()
            val rx = (rNorm * gw * 0.6f).toInt().coerceAtLeast(2)
            val ry = (rNorm * gh).toInt().coerceAtLeast(2)
            for (y in (cy - ry)..(cy + ry)) {
                for (x in (cx - rx)..(cx + rx)) {
                    if (x in 0 until gw && y in 0 until gh) {
                        luma[y * gw + x] = 220f
                    }
                }
            }
        }

        // Driving HUD: Left/Right steering buttons + Gas + Brake + Exit Car
        drawBox(0.14f, 0.78f, 0.06f)
        drawBox(0.28f, 0.78f, 0.06f)
        drawBox(0.88f, 0.78f, 0.07f)
        drawBox(0.74f, 0.78f, 0.06f)
        drawBox(0.82f, 0.24f, 0.05f)

        val layout = OfflineHudDetector.detectFromLumaGrid(
            gridW = gw,
            gridH = gh,
            luma = luma,
            targetLayer = RecordingLayer.DRIVING,
            screenW = 2712,
            screenH = 1220,
            safeLeft = 117,
            safeTop = 0,
            safeRight = 2712,
            safeBottom = 1220
        )

        assertTrue(layout.joystick.pwmSteeringEnabled)
        assertTrue(layout.buttons.any { it.gamepadButton == "BUTTON_R2" && it.mode == ButtonMode.HOLD })
        assertTrue(layout.buttons.any { it.gamepadButton == "BUTTON_L2" && it.mode == ButtonMode.HOLD })
        assertTrue(layout.buttons.any { it.gamepadButton == "BUTTON_Y" && it.switchToLayerId == "on_foot" })
    }
}

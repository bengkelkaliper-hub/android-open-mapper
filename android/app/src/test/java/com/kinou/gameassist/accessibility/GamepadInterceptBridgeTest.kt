package com.kinou.gameassist.accessibility

import android.view.KeyEvent
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadInterceptBridgeTest {

    @After
    fun tearDown() {
        GamepadInterceptBridge.stopIntercept()
    }

    @Test
    fun doesNotBlockWhenSessionInactive() {
        GamepadInterceptBridge.stopIntercept()
        assertFalse(
            GamepadInterceptBridge.shouldBlockKey(
                keyCode = KeyEvent.KEYCODE_BUTTON_B,
                isGamepadSource = true,
                foregroundPackage = "net.apex_designs.pb3"
            )
        )
    }

    @Test
    fun doesNotBlockWhenEditorSuspended() {
        GamepadInterceptBridge.startIntercept("net.apex_designs.pb3")
        GamepadInterceptBridge.setEditorSuspended(true)
        assertFalse(
            GamepadInterceptBridge.shouldBlockKey(
                keyCode = KeyEvent.KEYCODE_BUTTON_B,
                isGamepadSource = true,
                foregroundPackage = "net.apex_designs.pb3"
            )
        )
    }

    @Test
    fun neverBlocksNonGamepadBackButton() {
        GamepadInterceptBridge.startIntercept("net.apex_designs.pb3")
        assertFalse(
            GamepadInterceptBridge.shouldBlockKey(
                keyCode = KeyEvent.KEYCODE_BACK,
                isGamepadSource = false,
                foregroundPackage = "net.apex_designs.pb3"
            )
        )
    }

    @Test
    fun doesNotBlockWhenDifferentForegroundAppIsActive() {
        GamepadInterceptBridge.startIntercept("net.apex_designs.pb3")
        assertFalse(
            GamepadInterceptBridge.shouldBlockKey(
                keyCode = KeyEvent.KEYCODE_BUTTON_B,
                isGamepadSource = true,
                foregroundPackage = "com.android.launcher"
            )
        )
    }

    @Test
    fun blocksButtonBBackAndDpadFromGamepadInTargetGame() {
        GamepadInterceptBridge.startIntercept("net.apex_designs.pb3")
        assertTrue(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_BUTTON_B, true, "net.apex_designs.pb3"))
        assertTrue(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_BACK, true, "net.apex_designs.pb3"))
        assertTrue(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_DPAD_UP, true, "net.apex_designs.pb3"))
        assertTrue(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_DPAD_DOWN, true, "net.apex_designs.pb3"))
        assertTrue(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_DPAD_LEFT, true, "net.apex_designs.pb3"))
        assertTrue(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_DPAD_RIGHT, true, "net.apex_designs.pb3"))
        assertTrue(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_DPAD_CENTER, true, "net.apex_designs.pb3"))
        // Unrelated keys like Volume Up must never be blocked
        assertFalse(GamepadInterceptBridge.shouldBlockKey(KeyEvent.KEYCODE_VOLUME_UP, true, "net.apex_designs.pb3"))
    }
}

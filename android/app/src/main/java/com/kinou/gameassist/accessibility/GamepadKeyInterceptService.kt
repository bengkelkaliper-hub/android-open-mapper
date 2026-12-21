package com.kinou.gameassist.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class GamepadKeyInterceptService : AccessibilityService() {

    private val consumedDownKeys = mutableSetOf<Int>()
    private var foregroundPackage: String? = null

    private val ignoredTransientPackages: Set<String> by lazy {
        setOf(
            "com.android.systemui",
            "android",
            "com.miui.securitycenter",
            "com.xiaomi.joyose",
            "com.google.android.gms",
            packageName
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo?.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }
        consumedDownKeys.clear()
        GamepadInterceptBridge.setServiceConnected(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg in ignoredTransientPackages) return
        foregroundPackage = pkg
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val keyCode = event.keyCode

        if (event.action == KeyEvent.ACTION_UP && consumedDownKeys.remove(keyCode)) {
            return true
        }

        val isGamepad = isFromGamepad(event)
        if (!GamepadInterceptBridge.shouldBlockKey(keyCode, isGamepad, foregroundPackage)) {
            return false
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            consumedDownKeys.add(keyCode)
            return true
        }
        return false
    }

    override fun onInterrupt() {
        consumedDownKeys.clear()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        consumedDownKeys.clear()
        GamepadInterceptBridge.setServiceConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        consumedDownKeys.clear()
        GamepadInterceptBridge.setServiceConnected(false)
        super.onDestroy()
    }

    private fun isFromGamepad(event: KeyEvent): Boolean {
        if (event.deviceId <= 0) return false
        if (event.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
            event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
            event.isFromSource(InputDevice.SOURCE_DPAD)
        ) {
            return true
        }
        val device = event.device ?: return false
        return device.supportsSource(InputDevice.SOURCE_GAMEPAD) ||
            device.supportsSource(InputDevice.SOURCE_JOYSTICK)
    }
}

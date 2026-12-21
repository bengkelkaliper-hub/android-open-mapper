package com.kinou.gameassist.accessibility

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.KeyEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class InterceptConfig(
    val sessionActive: Boolean = false,
    val editorSuspended: Boolean = false,
    val targetPackageName: String? = null,
    val blockedKeyCodes: Set<Int> = DEFAULT_BLOCKED_KEYS,
    val blockGamepadBackFallback: Boolean = true
) {
    companion object {
        val DEFAULT_BLOCKED_KEYS: Set<Int> = setOf(
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER
        )
    }
}

object GamepadInterceptBridge {
    private val configRef = AtomicReference(InterceptConfig())
    private val connectedRef = AtomicBoolean(false)

    val config: InterceptConfig get() = configRef.get()
    val isServiceConnected: Boolean get() = connectedRef.get()

    internal fun setServiceConnected(connected: Boolean) {
        connectedRef.set(connected)
    }

    fun startIntercept(
        targetPackageName: String?,
        blockedKeyCodes: Set<Int> = InterceptConfig.DEFAULT_BLOCKED_KEYS,
        blockGamepadBackFallback: Boolean = true
    ) {
        val prev = configRef.get()
        configRef.set(
            InterceptConfig(
                sessionActive = true,
                editorSuspended = prev.editorSuspended,
                targetPackageName = targetPackageName?.takeIf { it.isNotBlank() },
                blockedKeyCodes = blockedKeyCodes,
                blockGamepadBackFallback = blockGamepadBackFallback
            )
        )
    }

    fun setEditorSuspended(suspended: Boolean) {
        while (true) {
            val prev = configRef.get()
            if (prev.editorSuspended == suspended) return
            val next = prev.copy(editorSuspended = suspended)
            if (configRef.compareAndSet(prev, next)) return
        }
    }

    fun stopIntercept() {
        configRef.set(InterceptConfig(sessionActive = false, editorSuspended = false))
    }

    fun shouldBlockKey(
        keyCode: Int,
        isGamepadSource: Boolean,
        foregroundPackage: String?
    ): Boolean {
        val cfg = configRef.get()
        if (!cfg.sessionActive || cfg.editorSuspended || !isGamepadSource) return false
        val targetPkg = cfg.targetPackageName
        if (targetPkg != null && foregroundPackage != null && foregroundPackage != targetPkg) {
            return false
        }
        return keyCode in cfg.blockedKeyCodes ||
            (cfg.blockGamepadBackFallback && keyCode == KeyEvent.KEYCODE_BACK)
    }

    fun isEnabledInSystemSettings(context: Context): Boolean {
        val expected = ComponentName(context, GamepadKeyInterceptService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }
}

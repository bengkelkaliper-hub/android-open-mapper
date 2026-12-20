package com.kinou.gameassist.engine

import com.kinou.gameassist.injector.ShizukuTouchInjector

object SafeAreaCoordResolver {
    /**
     * Jika [anchor] null/kosong, pakai perilaku bawaan OpenMapper (x * screenW, y * screenH).
     * Jika [anchor] diisi (mis. "BOTTOM_LEFT", "BOTTOM_RIGHT", "TOP_RIGHT", "CENTER_RIGHT"),
     * x dan y dihitung sebagai offset relatif terhadap tinggi safe-area (H_safe) dari titik anchor.
     */
    fun resolve(
        x: Float,
        y: Float,
        anchor: String?,
        injector: ShizukuTouchInjector
    ): Pair<Float, Float> {
        if (anchor.isNullOrBlank()) {
            return (x * injector.screenWidth) to (y * injector.screenHeight)
        }
        val left = injector.safeLeftPx.toFloat()
        val top = injector.safeTopPx.toFloat()
        val right = injector.safeRightPx.toFloat()
        val bottom = injector.safeBottomPx.toFloat()
        val safeW = (right - left).coerceAtLeast(1f)
        val safeH = (bottom - top).coerceAtLeast(1f)

        val (ax, ay) = when (anchor.trim().uppercase()) {
            "TOP_LEFT" -> left to top
            "TOP_CENTER" -> (left + safeW * 0.5f) to top
            "TOP_RIGHT" -> right to top
            "CENTER_LEFT" -> left to (top + safeH * 0.5f)
            "CENTER" -> (left + safeW * 0.5f) to (top + safeH * 0.5f)
            "CENTER_RIGHT" -> right to (top + safeH * 0.5f)
            "BOTTOM_LEFT" -> left to bottom
            "BOTTOM_CENTER" -> (left + safeW * 0.5f) to bottom
            "BOTTOM_RIGHT" -> right to bottom
            else -> return (x * injector.screenWidth) to (y * injector.screenHeight)
        }

        val px = (ax + x * safeH).coerceIn(left, right)
        val py = (ay + y * safeH).coerceIn(top, bottom)
        return px to py
    }
}

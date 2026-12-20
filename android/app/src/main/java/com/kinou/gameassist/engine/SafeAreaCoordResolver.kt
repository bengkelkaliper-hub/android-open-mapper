package com.kinou.gameassist.engine

import com.kinou.gameassist.injector.ShizukuTouchInjector

data class AnchorCoord(
    val anchor: String,
    val x: Float,
    val y: Float
)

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
        return resolveWithBounds(
            x = x,
            y = y,
            anchor = anchor,
            screenW = injector.screenWidth,
            screenH = injector.screenHeight,
            safeLeft = injector.safeLeftPx,
            safeTop = injector.safeTopPx,
            safeRight = injector.safeRightPx,
            safeBottom = injector.safeBottomPx
        )
    }

    fun resolveWithBounds(
        x: Float,
        y: Float,
        anchor: String?,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int
    ): Pair<Float, Float> {
        if (anchor.isNullOrBlank()) {
            return (x * screenW) to (y * screenH)
        }
        val left = safeLeft.toFloat()
        val top = safeTop.toFloat()
        val right = safeRight.toFloat()
        val bottom = safeBottom.toFloat()
        val safeW = (right - left).coerceAtLeast(1f)
        val safeH = (bottom - top).coerceAtLeast(1f)

        val (ax, ay) = anchorOrigin(anchor, left, top, right, bottom, safeW, safeH)
            ?: return (x * screenW) to (y * screenH)

        val px = (ax + x * safeH).coerceIn(left, right)
        val py = (ay + y * safeH).coerceIn(top, bottom)
        return px to py
    }

    fun screenToAnchor(
        px: Float,
        py: Float,
        injector: ShizukuTouchInjector
    ): AnchorCoord {
        return screenToAnchor(
            px = px,
            py = py,
            safeLeft = injector.safeLeftPx.toFloat(),
            safeTop = injector.safeTopPx.toFloat(),
            safeRight = injector.safeRightPx.toFloat(),
            safeBottom = injector.safeBottomPx.toFloat()
        )
    }

    fun screenToAnchor(
        px: Float,
        py: Float,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float
    ): AnchorCoord {
        val safeW = (safeRight - safeLeft).coerceAtLeast(1f)
        val safeH = (safeBottom - safeTop).coerceAtLeast(1f)
        val u = ((px - safeLeft) / safeW).coerceIn(0f, 1f)
        val v = ((py - safeTop) / safeH).coerceIn(0f, 1f)

        val vert = when {
            v < 0.35f -> "TOP"
            v > 0.65f -> "BOTTOM"
            else -> "CENTER"
        }
        val horiz = when {
            u < 0.35f -> "LEFT"
            u > 0.65f -> "RIGHT"
            else -> "CENTER"
        }
        val anchor = if (vert == "CENTER" && horiz == "CENTER") "CENTER" else "${vert}_${horiz}"
        return encodeWithAnchor(px, py, anchor, safeLeft, safeTop, safeRight, safeBottom)
    }

    fun encodeWithAnchor(
        px: Float,
        py: Float,
        anchor: String,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float
    ): AnchorCoord {
        val safeW = (safeRight - safeLeft).coerceAtLeast(1f)
        val safeH = (safeBottom - safeTop).coerceAtLeast(1f)
        val (ax, ay) = anchorOrigin(anchor, safeLeft, safeTop, safeRight, safeBottom, safeW, safeH)
            ?: (safeLeft to safeTop)
        return AnchorCoord(
            anchor = anchor.trim().uppercase(),
            x = (px - ax) / safeH,
            y = (py - ay) / safeH
        )
    }

    private fun anchorOrigin(
        anchor: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        safeW: Float,
        safeH: Float
    ): Pair<Float, Float>? = when (anchor.trim().uppercase()) {
        "TOP_LEFT" -> left to top
        "TOP_CENTER" -> (left + safeW * 0.5f) to top
        "TOP_RIGHT" -> right to top
        "CENTER_LEFT" -> left to (top + safeH * 0.5f)
        "CENTER" -> (left + safeW * 0.5f) to (top + safeH * 0.5f)
        "CENTER_RIGHT" -> right to (top + safeH * 0.5f)
        "BOTTOM_LEFT" -> left to bottom
        "BOTTOM_CENTER" -> (left + safeW * 0.5f) to bottom
        "BOTTOM_RIGHT" -> right to bottom
        else -> null
    }
}

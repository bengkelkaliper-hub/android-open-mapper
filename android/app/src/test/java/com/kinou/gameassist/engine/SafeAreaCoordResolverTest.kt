package com.kinou.gameassist.engine

import com.kinou.gameassist.injector.ShizukuTouchInjector
import org.junit.Assert.assertEquals
import org.junit.Test

class SafeAreaCoordResolverTest {

    @Test
    fun nullAnchorPreservesLegacyScreenRatio() {
        val injector = ShizukuTouchInjector().apply {
            setScreenResolution(2400, 1080)
        }
        val (px, py) = SafeAreaCoordResolver.resolve(0.5f, 0.25f, null, injector)
        assertEquals(1200f, px, 0.01f)
        assertEquals(270f, py, 0.01f)
    }

    @Test
    fun screenToAnchorRoundTripsAcrossDifferentAspectRatios() {
        // Phone 2400x1080 with 100px left notch
        val phoneSafeLeft = 100f
        val phoneSafeTop = 0f
        val phoneSafeRight = 2400f
        val phoneSafeBottom = 1080f

        val px = 2200f
        val py = 900f
        val encoded = SafeAreaCoordResolver.screenToAnchor(
            px, py, phoneSafeLeft, phoneSafeTop, phoneSafeRight, phoneSafeBottom
        )
        assertEquals("BOTTOM_RIGHT", encoded.anchor)

        val (resolvedPhoneX, resolvedPhoneY) = SafeAreaCoordResolver.resolveWithBounds(
            encoded.x, encoded.y, encoded.anchor,
            2400, 1080, 100, 0, 2400, 1080
        )
        assertEquals(px, resolvedPhoneX, 0.5f)
        assertEquals(py, resolvedPhoneY, 0.5f)

        // Tablet 2560x1600: distance from bottom-right scales with safeH (1600)
        val (tabletX, tabletY) = SafeAreaCoordResolver.resolveWithBounds(
            encoded.x, encoded.y, encoded.anchor,
            2560, 1600, 0, 0, 2560, 1600
        )
        val expectedDx = (2200f - 2400f) / 1080f * 1600f
        val expectedDy = (900f - 1080f) / 1080f * 1600f
        assertEquals(2560f + expectedDx, tabletX, 1f)
        assertEquals(1600f + expectedDy, tabletY, 1f)
    }
}

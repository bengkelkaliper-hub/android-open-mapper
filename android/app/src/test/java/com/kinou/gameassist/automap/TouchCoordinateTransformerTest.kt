package com.kinou.gameassist.automap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchCoordinateTransformerTest {

    @Test
    fun parsesTouchscreenFromGeteventAndIgnoresGamepad() {
        val getevent = """
            add device 1: /dev/input/event3
              name:     "Xbox Wireless Controller"
              events:
                ABS (0003): 0000  : value 32768, min 0, max 65535, fuzz 0, flat 0
                            0001  : value 32768, min 0, max 65535, fuzz 0, flat 0

            add device 2: /dev/input/event5
              name:     "fts_ts"
              events:
                ABS (0003): 0035  : value 0, min 0, max 1079, fuzz 0, flat 0
                            0036  : value 0, min 0, max 2399, fuzz 0, flat 0
              input props:
                INPUT_PROP_DIRECT
        """.trimIndent()

        val spec = TouchCoordinateTransformer.parseTouchDeviceFromGetevent(getevent)
        assertNotNull(spec)
        assertEquals("/dev/input/event5", spec!!.nodePath)
        assertEquals("fts_ts", spec.name)
        assertEquals(1079, spec.maxX)
        assertEquals(2399, spec.maxY)
        assertTrue(spec.hasMtPosition)
    }

    @Test
    fun rotatesPortraitTouchCoordinatesToLandscape90And270() {
        val spec = TouchDeviceSpec("/dev/input/event5", "fts_ts", 0, 1000, 0, 2000, true)

        // Portrait top-left (0, 0) -> in ROTATION_90 becomes (0, 1), in ROTATION_270 becomes (1, 0)
        val (x90, y90) = TouchCoordinateTransformer.normalizeAndRotate(0, 0, spec, 1)
        assertEquals(0f, x90, 0.01f)
        assertEquals(1f, y90, 0.01f)

        val (x270, y270) = TouchCoordinateTransformer.normalizeAndRotate(0, 0, spec, 3)
        assertEquals(1f, x270, 0.01f)
        assertEquals(0f, y270, 0.01f)

        // Center (500, 1000) stays (0.5, 0.5) in all rotations
        val (cx, cy) = TouchCoordinateTransformer.normalizeAndRotate(500, 1000, spec, 1)
        assertEquals(0.5f, cx, 0.01f)
        assertEquals(0.5f, cy, 0.01f)
    }
}

package com.kinou.gameassist.automap

object TouchCoordinateTransformer {

    private val DEVICE_PATH_REGEX = Regex("""add device \d+:\s*(/dev/input/event\d+)""")
    private val DEVICE_NAME_REGEX = Regex("""name:\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
    private val MT_X_REGEX = Regex("""(?:0035|ABS_MT_POSITION_X)\s*:\s*value\s*-?\d+\s*,\s*min\s*(-?\d+)\s*,\s*max\s*(-?\d+)""", RegexOption.IGNORE_CASE)
    private val MT_Y_REGEX = Regex("""(?:0036|ABS_MT_POSITION_Y)\s*:\s*value\s*-?\d+\s*,\s*min\s*(-?\d+)\s*,\s*max\s*(-?\d+)""", RegexOption.IGNORE_CASE)
    private val ABS_X_REGEX = Regex("""(?:0000|ABS_X)\s*:\s*value\s*-?\d+\s*,\s*min\s*(-?\d+)\s*,\s*max\s*(-?\d+)""", RegexOption.IGNORE_CASE)
    private val ABS_Y_REGEX = Regex("""(?:0001|ABS_Y)\s*:\s*value\s*-?\d+\s*,\s*min\s*(-?\d+)\s*,\s*max\s*(-?\d+)""", RegexOption.IGNORE_CASE)

    private val TOUCH_NAME_KEYWORDS = arrayOf(
        "touch", "ts", "goodix", "fts", "synaptics", "sec_touchscreen",
        "novatek", "himax", "ilitek", "focaltech", "atmel", "elan", "nvt"
    )

    fun parseTouchDeviceFromGetevent(output: String): TouchDeviceSpec? {
        if (output.isBlank()) return null
        val blocks = output.split(Regex("""(?=add device \d+:)"""))
        var bestSpec: TouchDeviceSpec? = null
        var bestScore = -1

        for (block in blocks) {
            val nodePath = DEVICE_PATH_REGEX.find(block)?.groupValues?.get(1) ?: continue
            val name = DEVICE_NAME_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: "Touchscreen"

            val lowerBlock = block.lowercase()
            val lowerName = name.lowercase()
            if (lowerBlock.contains("uinput") ||
                lowerBlock.contains("touchpad") ||
                lowerBlock.contains("input_prop_buttonpad") ||
                lowerName.contains("gamepad") ||
                lowerName.contains("controller") ||
                lowerName.contains("xbox") ||
                lowerName.contains("dualshock") ||
                lowerName.contains("dualsense")
            ) {
                continue
            }

            val mtX = MT_X_REGEX.find(block)
            val mtY = MT_Y_REGEX.find(block)
            val hasMt = mtX != null && mtY != null

            val isKnownTouchName = TOUCH_NAME_KEYWORDS.any { lowerName.contains(it) }
            val hasDirectProp = lowerBlock.contains("input_prop_direct") || lowerBlock.contains("direct")

            val absXMatch = if (hasMt) mtX else if (isKnownTouchName || hasDirectProp) ABS_X_REGEX.find(block) else null
            val absYMatch = if (hasMt) mtY else if (isKnownTouchName || hasDirectProp) ABS_Y_REGEX.find(block) else null

            if (absXMatch == null || absYMatch == null) continue

            val minX = absXMatch.groupValues[1].toIntOrNull() ?: 0
            val maxX = absXMatch.groupValues[2].toIntOrNull() ?: 1079
            val minY = absYMatch.groupValues[1].toIntOrNull() ?: 0
            val maxY = absYMatch.groupValues[2].toIntOrNull() ?: 2399
            if (maxX <= minX || maxY <= minY) continue

            var score = 0
            if (hasMt) score += 10
            if (hasDirectProp) score += 5
            if (isKnownTouchName) score += 3

            if (score > bestScore) {
                bestScore = score
                bestSpec = TouchDeviceSpec(
                    nodePath = nodePath,
                    name = name,
                    minX = minX,
                    maxX = maxX,
                    minY = minY,
                    maxY = maxY,
                    hasMtPosition = hasMt
                )
            }
        }
        return bestSpec
    }

    /**
     * Normalizes raw portrait-oriented touchscreen coordinates [rawX], [rawY] to [0..1]
     * and rotates them into the active [displayRotation] (Surface.ROTATION_0/90/180/270).
     */
    fun normalizeAndRotate(
        rawX: Int,
        rawY: Int,
        spec: TouchDeviceSpec,
        displayRotation: Int
    ): Pair<Float, Float> {
        val spanX = (spec.maxX - spec.minX).coerceAtLeast(1).toFloat()
        val spanY = (spec.maxY - spec.minY).coerceAtLeast(1).toFloat()
        val u = ((rawX - spec.minX).toFloat() / spanX).coerceIn(0f, 1f)
        val v = ((rawY - spec.minY).toFloat() / spanY).coerceIn(0f, 1f)

        return when (displayRotation) {
            1 -> v to (1f - u)           // Surface.ROTATION_90
            2 -> (1f - u) to (1f - v)    // Surface.ROTATION_180
            3 -> (1f - v) to u           // Surface.ROTATION_270
            else -> u to v               // Surface.ROTATION_0
        }
    }
}

package com.kinou.gameassist.automap

import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import com.kinou.gameassist.data.model.CameraConfig
import com.kinou.gameassist.data.model.CameraMode
import com.kinou.gameassist.data.model.GameLayer
import com.kinou.gameassist.data.model.GameProfile
import com.kinou.gameassist.data.model.GameSettings
import com.kinou.gameassist.data.model.JoystickConfig
import com.kinou.gameassist.engine.SafeAreaCoordResolver
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object PlayToLearnAnalyzer {

    private data class TapCluster(
        val id: Int,
        val strokes: MutableList<TouchStroke>,
        var cx: Float,
        var cy: Float,
        var radius: Float,
        var mode: ButtonMode,
        var score: Float,
        var isVehicleToggle: Boolean = false,
        var targetLayerId: String? = null
    )

    private data class SwipeCluster(
        val strokes: MutableList<TouchStroke>,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long
    )

    fun analyze(
        session: RecordedSession,
        profileName: String,
        packageName: String
    ): GameProfile {
        val w = session.screenWidth.coerceAtLeast(1).toFloat()
        val h = session.screenHeight.coerceAtLeast(1).toFloat()
        val aspect = w / h

        val safeLeft = session.safeLeft.toFloat()
        val safeTop = session.safeTop.toFloat()
        val safeRight = session.safeRight.coerceAtLeast(session.safeLeft + 1).toFloat()
        val safeBottom = session.safeBottom.coerceAtLeast(session.safeTop + 1).toFloat()

        val validStrokes = session.strokes.filter { stroke ->
            stroke.samples.isNotEmpty() &&
                session.excludedRects.none { it.contains(stroke.startX, stroke.startY) }
        }

        val onFootStrokes = validStrokes.filter { it.layer == RecordingLayer.ON_FOOT }
        val drivingStrokes = validStrokes.filter { it.layer == RecordingLayer.DRIVING }
        val hasTwoLayers = drivingStrokes.isNotEmpty()

        val vehicleTriggerByLayer = detectVehicleSwitchTriggers(validStrokes, session.layerSwitchEventsMs)

        val onFootLayer = analyzeLayer(
            layerId = "on_foot",
            layerName = "On-Foot",
            isDriving = false,
            strokes = onFootStrokes,
            triggerStrokeId = vehicleTriggerByLayer[RecordingLayer.ON_FOOT],
            targetSwitchLayerId = if (hasTwoLayers) "driving" else null,
            w = w,
            h = h,
            aspect = aspect,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )

        val layers = mutableListOf<GameLayer>()
        if (hasTwoLayers) {
            val drivingLayer = analyzeLayer(
                layerId = "driving",
                layerName = "Driving",
                isDriving = true,
                strokes = drivingStrokes,
                triggerStrokeId = vehicleTriggerByLayer[RecordingLayer.DRIVING],
                targetSwitchLayerId = "on_foot",
                w = w,
                h = h,
                aspect = aspect,
                safeLeft = safeLeft,
                safeTop = safeTop,
                safeRight = safeRight,
                safeBottom = safeBottom
            )
            layers.add(onFootLayer)
            layers.add(drivingLayer)
        }

        return GameProfile(
            id = "automap_${UUID.randomUUID().toString().take(8)}",
            name = profileName.ifBlank { "Auto-Map Profile" },
            packageName = packageName.ifBlank { "com.game.app" },
            description = if (hasTwoLayers) "Play-to-Learn 2-Layer Auto-Map" else "Play-to-Learn Auto-Map",
            joystick = onFootLayer.joystick.copy(),
            camera = onFootLayer.camera.copy(),
            buttons = onFootLayer.buttons.map { it.copy() }.toMutableList(),
            settings = GameSettings(exclusiveController = true),
            layers = layers,
            defaultLayerId = if (hasTwoLayers) "on_foot" else null
        )
    }

    /**
     * Converts explicit + / - captured strokes into a ready-to-use profile without dropping
     * any single-tap button as noise.
     */
    fun analyzeExplicitCaptures(
        session: RecordedSession,
        profileName: String,
        packageName: String
    ): GameProfile {
        val w = session.screenWidth.coerceAtLeast(1).toFloat()
        val h = session.screenHeight.coerceAtLeast(1).toFloat()
        val aspect = w / h

        val safeLeft = session.safeLeft.toFloat()
        val safeTop = session.safeTop.toFloat()
        val safeRight = session.safeRight.coerceAtLeast(session.safeLeft + 1).toFloat()
        val safeBottom = session.safeBottom.coerceAtLeast(session.safeTop + 1).toFloat()

        val onFootStrokes = session.strokes.filter { it.samples.isNotEmpty() && it.layer == RecordingLayer.ON_FOOT }
        val drivingStrokes = session.strokes.filter { it.samples.isNotEmpty() && it.layer == RecordingLayer.DRIVING }
        val hasTwoLayers = drivingStrokes.isNotEmpty()

        val onFootLayer = buildExplicitLayer(
            layerId = "on_foot",
            layerName = "On-Foot",
            isDriving = false,
            strokes = onFootStrokes,
            targetSwitchLayerId = if (hasTwoLayers) "driving" else null,
            w = w, h = h, aspect = aspect,
            safeLeft = safeLeft, safeTop = safeTop, safeRight = safeRight, safeBottom = safeBottom
        )

        val layers = mutableListOf<GameLayer>()
        if (hasTwoLayers) {
            val drivingLayer = buildExplicitLayer(
                layerId = "driving",
                layerName = "Driving",
                isDriving = true,
                strokes = drivingStrokes,
                targetSwitchLayerId = "on_foot",
                w = w, h = h, aspect = aspect,
                safeLeft = safeLeft, safeTop = safeTop, safeRight = safeRight, safeBottom = safeBottom
            )
            layers.add(onFootLayer)
            layers.add(drivingLayer)
        }

        return GameProfile(
            id = "automap_${UUID.randomUUID().toString().take(8)}",
            name = profileName.ifBlank { "Payback 3 (Auto-Map)" },
            packageName = packageName.ifBlank { "net.apex_designs.pb3" },
            description = if (hasTwoLayers) "Manual + / - 2-Layer Auto-Map" else "Manual + / - Auto-Map",
            joystick = onFootLayer.joystick.copy(),
            camera = onFootLayer.camera.copy(),
            buttons = onFootLayer.buttons.map { it.copy() }.toMutableList(),
            settings = GameSettings(exclusiveController = true),
            layers = layers,
            defaultLayerId = if (hasTwoLayers) "on_foot" else null
        )
    }

    private fun buildExplicitLayer(
        layerId: String,
        layerName: String,
        isDriving: Boolean,
        strokes: List<TouchStroke>,
        targetSwitchLayerId: String?,
        w: Float, h: Float, aspect: Float,
        safeLeft: Float, safeTop: Float, safeRight: Float, safeBottom: Float
    ): GameLayer {
        val joystickStrokes = mutableListOf<TouchStroke>()
        val swipeStrokes = mutableListOf<TouchStroke>()
        val tapStrokes = mutableListOf<TouchStroke>()

        for (s in strokes) {
            val dispH = s.displacementH(aspect)
            val pathH = s.pathLengthH(aspect)
            val straightness = dispH / pathH.coerceAtLeast(0.001f)
            when {
                s.startX < 0.45f && (s.durationMs >= 350L || pathH >= 0.08f) -> joystickStrokes.add(s)
                s.durationMs in 40L..280L && dispH >= 0.05f && straightness >= 0.78f -> swipeStrokes.add(s)
                else -> tapStrokes.add(s)
            }
        }

        var joystickConfig = if (joystickStrokes.isNotEmpty()) {
            buildJoystickConfig(joystickStrokes, w, h, aspect, safeLeft, safeTop, safeRight, safeBottom)
        } else {
            JoystickConfig(enabled = !isDriving, centerX = 0.34f, centerY = -0.26f, radius = 0.13f, raaKeepAlive = false, anchor = "BOTTOM_LEFT")
        }

        val remainingTaps = tapStrokes.toMutableList()
        if (isDriving && joystickStrokes.isEmpty()) {
            val leftTaps = remainingTaps.filter { it.meanX < 0.42f }
            if (leftTaps.size >= 2) {
                val sortedLeft = leftTaps.sortedBy { it.meanX }
                val lTap = sortedLeft.first()
                val rTap = sortedLeft.last()
                if (abs(lTap.meanY - rTap.meanY) < 0.22f && abs(lTap.meanX - rTap.meanX) >= 0.05f) {
                    val anchor = "BOTTOM_LEFT"
                    val lEnc = SafeAreaCoordResolver.encodeWithAnchor(lTap.meanX * w, lTap.meanY * h, anchor, safeLeft, safeTop, safeRight, safeBottom)
                    val rEnc = SafeAreaCoordResolver.encodeWithAnchor(rTap.meanX * w, rTap.meanY * h, anchor, safeLeft, safeTop, safeRight, safeBottom)
                    joystickConfig = JoystickConfig(
                        enabled = true,
                        centerX = (lEnc.x + rEnc.x) * 0.5f,
                        centerY = (lEnc.y + rEnc.y) * 0.5f,
                        radius = 0.13f,
                        deadzone = 0.10f,
                        anchor = anchor,
                        pwmSteeringEnabled = true,
                        pwmLeftX = lEnc.x,
                        pwmLeftY = lEnc.y,
                        pwmRightX = rEnc.x,
                        pwmRightY = rEnc.y,
                        pwmPeriodMs = 60L,
                        pwmFullHoldThreshold = 0.88f
                    )
                    remainingTaps.remove(lTap)
                    remainingTaps.remove(rTap)
                }
            }
        }

        val cameraConfig = if (!isDriving) {
            CameraConfig(
                enabled = true,
                mode = CameraMode.AIM,
                rectX1 = 0.56f,
                rectY1 = 0.22f,
                rectX2 = 0.80f,
                rectY2 = 0.62f,
                sensitivityX = 0.90f,
                sensitivityY = 0.70f,
                smoothing = 0.18f
            )
        } else {
            CameraConfig(enabled = false)
        }

        val usedKeys = mutableSetOf<String>()
        val outButtons = mutableListOf<ButtonConfig>()
        val keyOrder = if (isDriving) {
            listOf("BUTTON_R2", "BUTTON_L2", "BUTTON_A", "BUTTON_Y", "BUTTON_R1", "BUTTON_B", "BUTTON_X", "BUTTON_L1", "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT")
        } else {
            listOf("BUTTON_R2", "BUTTON_A", "BUTTON_X", "BUTTON_B", "BUTTON_L2", "BUTTON_R1", "BUTTON_Y", "BUTTON_L1", "DPAD_UP", "DPAD_RIGHT", "DPAD_DOWN", "DPAD_LEFT")
        }

        var idx = 1
        remainingTaps.forEachIndexed { i, tap ->
            val key = keyOrder.getOrElse(i) { "BUTTON_SELECT" }
            if (key in usedKeys) return@forEachIndexed
            usedKeys.add(key)

            val enc = SafeAreaCoordResolver.screenToAnchor(tap.meanX * w, tap.meanY * h, safeLeft, safeTop, safeRight, safeBottom)
            val isFire = !isDriving && key == "BUTTON_R2"
            val isSwitch = targetSwitchLayerId != null && key == "BUTTON_Y"
            val mode = if (key == "BUTTON_R2" || (isDriving && key == "BUTTON_L2") || tap.durationMs >= 220L) ButtonMode.HOLD else ButtonMode.TAP
            val role = when {
                isFire -> ButtonRole.FIRE
                !isDriving && key == "BUTTON_X" -> ButtonRole.RELOAD
                !isDriving && key == "BUTTON_L2" -> ButtonRole.ADS
                else -> ButtonRole.NORMAL
            }
            val label = when {
                isSwitch && isDriving -> "Exit Vehicle"
                isSwitch && !isDriving -> "Enter Vehicle"
                isDriving && key == "BUTTON_R2" -> "Gas"
                isDriving && key == "BUTTON_L2" -> "Brake"
                !isDriving && key == "BUTTON_R2" -> "Fire"
                !isDriving && key == "BUTTON_A" -> "Jump"
                else -> key.replace("BUTTON_", "")
            }

            outButtons.add(
                ButtonConfig(
                    id = "${layerId}_cap_${idx++}",
                    label = label,
                    gamepadButton = key,
                    x = enc.x,
                    y = enc.y,
                    radius = 0.048f,
                    mode = mode,
                    role = role,
                    anchor = enc.anchor,
                    switchToLayerId = if (isSwitch) targetSwitchLayerId else null,
                    switchLayerDelayMs = 120L
                )
            )
        }

        for (sw in swipeStrokes) {
            val nextKey = keyOrder.firstOrNull { it !in usedKeys } ?: break
            usedKeys.add(nextKey)
            val startEnc = SafeAreaCoordResolver.screenToAnchor(sw.startX * w, sw.startY * h, safeLeft, safeTop, safeRight, safeBottom)
            val endEnc = SafeAreaCoordResolver.encodeWithAnchor(sw.endX * w, sw.endY * h, startEnc.anchor, safeLeft, safeTop, safeRight, safeBottom)
            outButtons.add(
                ButtonConfig(
                    id = "${layerId}_sw_${idx++}",
                    label = "Swipe $nextKey",
                    gamepadButton = nextKey,
                    x = startEnc.x,
                    y = startEnc.y,
                    radius = 0.045f,
                    mode = ButtonMode.TAP,
                    role = ButtonRole.NORMAL,
                    anchor = startEnc.anchor,
                    swipeEndX = endEnc.x,
                    swipeEndY = endEnc.y,
                    swipeDurationMs = sw.durationMs.coerceIn(45L, 250L),
                    swipeHoldEndMs = 16L
                )
            )
        }

        return GameLayer(
            id = layerId,
            name = layerName,
            joystick = joystickConfig,
            camera = cameraConfig,
            buttons = outButtons
        )
    }

    private fun detectVehicleSwitchTriggers(
        strokes: List<TouchStroke>,
        switchEvents: List<Pair<Long, RecordingLayer>>
    ): Map<RecordingLayer, Int> {
        val result = mutableMapOf<RecordingLayer, Int>()
        for ((switchTimeMs, newLayer) in switchEvents) {
            val prevLayer = if (newLayer == RecordingLayer.DRIVING) RecordingLayer.ON_FOOT else RecordingLayer.DRIVING
            val candidate = strokes
                .filter { it.layer == prevLayer && it.endTimeMs <= switchTimeMs && (switchTimeMs - it.endTimeMs) <= 2500L }
                .maxByOrNull { it.endTimeMs }
            if (candidate != null && prevLayer !in result) {
                result[prevLayer] = candidate.id
            }
        }
        return result
    }

    private fun analyzeLayer(
        layerId: String,
        layerName: String,
        isDriving: Boolean,
        strokes: List<TouchStroke>,
        triggerStrokeId: Int?,
        targetSwitchLayerId: String?,
        w: Float,
        h: Float,
        aspect: Float,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float
    ): GameLayer {
        val tapStrokes = mutableListOf<TouchStroke>()
        val swipeCandidates = mutableListOf<TouchStroke>()
        val joystickStrokes = mutableListOf<TouchStroke>()
        val cameraStrokes = mutableListOf<TouchStroke>()

        for (s in strokes) {
            val dispH = s.displacementH(aspect)
            val pathH = s.pathLengthH(aspect)
            val maxRH = s.maxRadiusFromStartH(aspect)
            val straightness = dispH / pathH.coerceAtLeast(0.001f)

            when {
                dispH < 0.035f && maxRH < 0.045f -> tapStrokes.add(s)
                s.durationMs in 40L..260L && dispH >= 0.05f && straightness >= 0.78f -> swipeCandidates.add(s)
                s.startX < 0.45f && (s.durationMs >= 400L || (pathH >= 0.08f && s.samples.size >= 5)) -> joystickStrokes.add(s)
                s.startX >= 0.45f && dispH >= 0.035f -> cameraStrokes.add(s)
                else -> if (dispH < 0.06f) tapStrokes.add(s)
            }
        }

        // Cluster Tap/Hold strokes
        val clusters = clusterTapsDbscan(tapStrokes, aspect)
        val filteredClusters = filterTapClusters(clusters, tapStrokes.size, triggerStrokeId)

        // Tag vehicle toggle cluster
        if (triggerStrokeId != null && targetSwitchLayerId != null) {
            filteredClusters.firstOrNull { c -> c.strokes.any { it.id == triggerStrokeId } }?.let {
                it.isVehicleToggle = true
                it.targetLayerId = targetSwitchLayerId
            }
        }

        // Build JoystickConfig (and check Driving PWM Steering)
        var joystickConfig = buildJoystickConfig(joystickStrokes, w, h, aspect, safeLeft, safeTop, safeRight, safeBottom)
        if (isDriving && joystickStrokes.isEmpty()) {
            val pwmResult = detectDrivingPwmPair(filteredClusters, w, h, safeLeft, safeTop, safeRight, safeBottom)
            if (pwmResult != null) {
                joystickConfig = pwmResult.first
                filteredClusters.removeAll(pwmResult.second)
            }
        }

        // Build CameraConfig
        val cameraConfig = buildCameraConfig(cameraStrokes)

        // Cluster Fixed Swipes
        val swipeClusters = clusterFixedSwipes(swipeCandidates, aspect)

        // Auto-bind buttons
        val boundButtons = bindClustersToButtons(
            layerId = layerId,
            isDriving = isDriving,
            clusters = filteredClusters,
            swipeClusters = swipeClusters,
            w = w,
            h = h,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )

        return GameLayer(
            id = layerId,
            name = layerName,
            joystick = joystickConfig,
            camera = cameraConfig,
            buttons = boundButtons
        )
    }

    private fun clusterTapsDbscan(strokes: List<TouchStroke>, aspect: Float): MutableList<TapCluster> {
        val eps = 0.055f
        val visited = BooleanArray(strokes.size)
        val clusters = mutableListOf<TapCluster>()
        var clusterId = 1

        for (i in strokes.indices) {
            if (visited[i]) continue
            visited[i] = true
            val neighbors = regionQuery(strokes, i, eps, aspect)
            val members = mutableListOf(strokes[i])
            val queue = ArrayDeque(neighbors)
            while (queue.isNotEmpty()) {
                val j = queue.removeFirst()
                if (!visited[j]) {
                    visited[j] = true
                    members.add(strokes[j])
                    val sub = regionQuery(strokes, j, eps, aspect)
                    if (sub.size >= 2) {
                        for (k in sub) if (!visited[k]) queue.addLast(k)
                    }
                }
            }

            val cx = members.map { it.meanX }.average().toFloat()
            val cy = members.map { it.meanY }.average().toFloat()
            val dists = members.map { hypot((it.meanX - cx) * aspect, it.meanY - cy) }.sorted()
            val p90 = dists[((dists.size - 1) * 0.9f).toInt()]
            val radius = (p90 + 0.025f).coerceIn(0.035f, 0.075f)
            val durations = members.map { it.durationMs }.sorted()
            val medianDur = durations[durations.size / 2]
            val mode = if (medianDur >= 220L) ButtonMode.HOLD else ButtonMode.TAP
            val score = members.size * max(120L, medianDur).toFloat()

            clusters.add(TapCluster(clusterId++, members, cx, cy, radius, mode, score))
        }
        return clusters
    }

    private fun regionQuery(strokes: List<TouchStroke>, idx: Int, eps: Float, aspect: Float): List<Int> {
        val ref = strokes[idx]
        val res = mutableListOf<Int>()
        for (i in strokes.indices) {
            if (i == idx) continue
            val other = strokes[i]
            if (hypot((other.meanX - ref.meanX) * aspect, other.meanY - ref.meanY) <= eps) {
                res.add(i)
            }
        }
        return res
    }

    private fun filterTapClusters(
        clusters: MutableList<TapCluster>,
        totalTaps: Int,
        triggerStrokeId: Int?
    ): MutableList<TapCluster> {
        if (totalTaps < 12) return clusters
        return clusters.filter { c ->
            val isTrigger = triggerStrokeId != null && c.strokes.any { it.id == triggerStrokeId }
            if (isTrigger) return@filter true
            val count = c.strokes.size
            if (count < 2) return@filter false
            val inCenterMenuArea = c.cx in 0.35f..0.65f && c.cy in 0.30f..0.70f
            if (inCenterMenuArea && count < 3) return@filter false
            true
        }.toMutableList()
    }

    private fun detectDrivingPwmPair(
        clusters: MutableList<TapCluster>,
        w: Float,
        h: Float,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float
    ): Pair<JoystickConfig, List<TapCluster>>? {
        val leftClusters = clusters.filter { it.cx < 0.42f && !it.isVehicleToggle }
        if (leftClusters.size < 2) return null

        for (i in leftClusters.indices) {
            for (j in i + 1 until leftClusters.size) {
                val a = leftClusters[i]
                val b = leftClusters[j]
                if (abs(a.cy - b.cy) < 0.18f && abs(a.cx - b.cx) in 0.05f..0.32f) {
                    val leftBtn = if (a.cx < b.cx) a else b
                    val rightBtn = if (a.cx < b.cx) b else a
                    val anchor = "BOTTOM_LEFT"
                    val lEnc = SafeAreaCoordResolver.encodeWithAnchor(leftBtn.cx * w, leftBtn.cy * h, anchor, safeLeft, safeTop, safeRight, safeBottom)
                    val rEnc = SafeAreaCoordResolver.encodeWithAnchor(rightBtn.cx * w, rightBtn.cy * h, anchor, safeLeft, safeTop, safeRight, safeBottom)
                    val cfg = JoystickConfig(
                        enabled = true,
                        centerX = (lEnc.x + rEnc.x) * 0.5f,
                        centerY = (lEnc.y + rEnc.y) * 0.5f,
                        radius = 0.13f,
                        deadzone = 0.10f,
                        anchor = anchor,
                        pwmSteeringEnabled = true,
                        pwmLeftX = lEnc.x,
                        pwmLeftY = lEnc.y,
                        pwmRightX = rEnc.x,
                        pwmRightY = rEnc.y,
                        pwmPeriodMs = 60L,
                        pwmFullHoldThreshold = 0.88f
                    )
                    return cfg to listOf(leftBtn, rightBtn)
                }
            }
        }
        return null
    }

    private fun buildJoystickConfig(
        strokes: List<TouchStroke>,
        w: Float,
        h: Float,
        aspect: Float,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float
    ): JoystickConfig {
        if (strokes.isEmpty()) return JoystickConfig(enabled = false)
        val cx = strokes.map { it.startX }.average().toFloat()
        val cy = strokes.map { it.startY }.average().toFloat()
        val radii = strokes.map { it.maxRadiusFromStartH(aspect) }.sorted()
        val p90 = radii[((radii.size - 1) * 0.9f).toInt()]
        val enc = SafeAreaCoordResolver.screenToAnchor(cx * w, cy * h, safeLeft, safeTop, safeRight, safeBottom)
        return JoystickConfig(
            enabled = true,
            centerX = enc.x,
            centerY = enc.y,
            radius = p90.coerceIn(0.08f, 0.22f),
            deadzone = 0.10f,
            anchor = enc.anchor
        )
    }

    private fun buildCameraConfig(strokes: List<TouchStroke>): CameraConfig {
        if (strokes.isEmpty()) return CameraConfig(enabled = false)
        var minX = 1f
        var maxX = 0f
        var minY = 1f
        var maxY = 0f
        for (s in strokes) {
            for (sample in s.samples) {
                minX = min(minX, sample.normX)
                maxX = max(maxX, sample.normX)
                minY = min(minY, sample.normY)
                maxY = max(maxY, sample.normY)
            }
        }
        val x1 = (minX - 0.04f).coerceIn(0.42f, 0.85f)
        val x2 = (maxX + 0.04f).coerceIn(x1 + 0.12f, 0.99f)
        val y1 = (minY - 0.04f).coerceIn(0.06f, 0.75f)
        val y2 = (maxY + 0.04f).coerceIn(y1 + 0.15f, 0.95f)
        return CameraConfig(
            enabled = true,
            mode = CameraMode.AIM,
            rectX1 = x1,
            rectY1 = y1,
            rectX2 = x2,
            rectY2 = y2,
            sensitivityX = 0.85f,
            sensitivityY = 0.65f,
            smoothing = 0.55f
        )
    }

    private fun clusterFixedSwipes(strokes: List<TouchStroke>, aspect: Float): List<SwipeCluster> {
        if (strokes.size < 2) return emptyList()
        val used = BooleanArray(strokes.size)
        val result = mutableListOf<SwipeCluster>()

        for (i in strokes.indices) {
            if (used[i]) continue
            val group = mutableListOf(strokes[i])
            used[i] = true
            for (j in i + 1 until strokes.size) {
                if (used[j]) continue
                val dStart = hypot((strokes[j].startX - strokes[i].startX) * aspect, strokes[j].startY - strokes[i].startY)
                val dEnd = hypot((strokes[j].endX - strokes[i].endX) * aspect, strokes[j].endY - strokes[i].endY)
                if (dStart < 0.08f && dEnd < 0.10f) {
                    used[j] = true
                    group.add(strokes[j])
                }
            }
            if (group.size >= 2) {
                val durations = group.map { it.durationMs }.sorted()
                result.add(
                    SwipeCluster(
                        strokes = group,
                        startX = group.map { it.startX }.average().toFloat(),
                        startY = group.map { it.startY }.average().toFloat(),
                        endX = group.map { it.endX }.average().toFloat(),
                        endY = group.map { it.endY }.average().toFloat(),
                        durationMs = durations[durations.size / 2].coerceIn(45L, 250L)
                    )
                )
            }
        }
        return result
    }

    private fun bindClustersToButtons(
        layerId: String,
        isDriving: Boolean,
        clusters: List<TapCluster>,
        swipeClusters: List<SwipeCluster>,
        w: Float,
        h: Float,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float
    ): MutableList<ButtonConfig> {
        val out = mutableListOf<ButtonConfig>()
        val usedGamepadKeys = mutableSetOf<String>()
        val assigned = mutableMapOf<TapCluster, Triple<String, String, ButtonRole>>()

        // 1. Vehicle Toggle -> BUTTON_Y
        clusters.firstOrNull { it.isVehicleToggle }?.let { toggle ->
            usedGamepadKeys.add("BUTTON_Y")
            val lbl = if (isDriving) "Exit Vehicle" else "Enter Vehicle"
            assigned[toggle] = Triple("BUTTON_Y", lbl, ButtonRole.NORMAL)
        }

        val unassigned = clusters.filter { it !in assigned }

        if (!isDriving) {
            // On-Foot: Fire -> BUTTON_R2 (highest score in bottom-right)
            val fireCandidate = unassigned
                .filter { it.cx >= 0.55f && it.cy >= 0.45f }
                .maxByOrNull { it.score }
            if (fireCandidate != null) {
                usedGamepadKeys.add("BUTTON_R2")
                assigned[fireCandidate] = Triple("BUTTON_R2", "Fire", ButtonRole.FIRE)
            }

            // Remaining right-side clusters sorted bottom-to-top
            val rightRest = unassigned
                .filter { it !in assigned && it.cx >= 0.50f }
                .sortedByDescending { it.cy }
            val rightSlots = listOf(
                Triple("BUTTON_A", "Jump", ButtonRole.NORMAL),
                Triple("BUTTON_X", "Reload / Action", ButtonRole.RELOAD),
                Triple("BUTTON_B", "Crouch / Slide", ButtonRole.NORMAL),
                Triple("BUTTON_L2", "Aim (ADS)", ButtonRole.ADS)
            )
            var slotIdx = 0
            for (c in rightRest) {
                while (slotIdx < rightSlots.size && rightSlots[slotIdx].first in usedGamepadKeys) slotIdx++
                if (slotIdx < rightSlots.size) {
                    val s = rightSlots[slotIdx++]
                    usedGamepadKeys.add(s.first)
                    assigned[c] = s
                }
            }
        } else {
            // Driving: Gas (R2) & Brake (L2) in bottom-right
            val rightBottom = unassigned
                .filter { it.cx >= 0.55f && it.cy >= 0.45f }
                .sortedByDescending { it.score }
                .take(2)
            if (rightBottom.size == 2) {
                val gas = if (rightBottom[0].cx >= rightBottom[1].cx) rightBottom[0] else rightBottom[1]
                val brake = if (gas === rightBottom[0]) rightBottom[1] else rightBottom[0]
                usedGamepadKeys.add("BUTTON_R2")
                usedGamepadKeys.add("BUTTON_L2")
                assigned[gas] = Triple("BUTTON_R2", "Gas", ButtonRole.NORMAL)
                assigned[brake] = Triple("BUTTON_L2", "Brake / Reverse", ButtonRole.NORMAL)
            } else if (rightBottom.size == 1) {
                usedGamepadKeys.add("BUTTON_R2")
                assigned[rightBottom[0]] = Triple("BUTTON_R2", "Gas", ButtonRole.NORMAL)
            }
        }

        val fallbackKeys = listOf(
            "BUTTON_A", "BUTTON_B", "BUTTON_X", "BUTTON_R1", "BUTTON_L1",
            "DPAD_UP", "DPAD_RIGHT", "DPAD_DOWN", "DPAD_LEFT",
            "BUTTON_Y", "BUTTON_THUMBL", "BUTTON_THUMBR", "BUTTON_SELECT"
        )
        var fbIdx = 0
        for (c in unassigned.sortedByDescending { it.score }) {
            if (c in assigned) continue
            while (fbIdx < fallbackKeys.size && fallbackKeys[fbIdx] in usedGamepadKeys) fbIdx++
            if (fbIdx >= fallbackKeys.size) break
            val key = fallbackKeys[fbIdx++]
            usedGamepadKeys.add(key)
            val label = if (isDriving && key == "BUTTON_A") "Handbrake" else key.replace("BUTTON_", "")
            assigned[c] = Triple(key, label, ButtonRole.NORMAL)
        }

        var btnIdx = 1
        for (c in clusters) {
            val binding = assigned[c] ?: continue
            val enc = SafeAreaCoordResolver.screenToAnchor(c.cx * w, c.cy * h, safeLeft, safeTop, safeRight, safeBottom)
            out.add(
                ButtonConfig(
                    id = "${layerId}_btn_${btnIdx++}",
                    label = binding.second,
                    gamepadButton = binding.first,
                    x = enc.x,
                    y = enc.y,
                    radius = c.radius,
                    mode = if (binding.third == ButtonRole.FIRE || binding.first == "BUTTON_R2" || (isDriving && binding.first == "BUTTON_L2")) ButtonMode.HOLD else c.mode,
                    role = binding.third,
                    anchor = enc.anchor,
                    switchToLayerId = if (c.isVehicleToggle) c.targetLayerId else null,
                    switchLayerDelayMs = 120L
                )
            )
        }

        // Fixed Swipes
        for (sc in swipeClusters) {
            while (fbIdx < fallbackKeys.size && fallbackKeys[fbIdx] in usedGamepadKeys) fbIdx++
            if (fbIdx >= fallbackKeys.size) break
            val key = fallbackKeys[fbIdx++]
            usedGamepadKeys.add(key)
            val startEnc = SafeAreaCoordResolver.screenToAnchor(sc.startX * w, sc.startY * h, safeLeft, safeTop, safeRight, safeBottom)
            val endEnc = SafeAreaCoordResolver.encodeWithAnchor(sc.endX * w, sc.endY * h, startEnc.anchor, safeLeft, safeTop, safeRight, safeBottom)
            out.add(
                ButtonConfig(
                    id = "${layerId}_swipe_${btnIdx++}",
                    label = "Swipe $key",
                    gamepadButton = key,
                    x = startEnc.x,
                    y = startEnc.y,
                    radius = 0.045f,
                    mode = ButtonMode.TAP,
                    role = ButtonRole.NORMAL,
                    anchor = startEnc.anchor,
                    swipeEndX = endEnc.x,
                    swipeEndY = endEnc.y,
                    swipeDurationMs = sc.durationMs,
                    swipeHoldEndMs = 16L
                )
            )
        }

        return out
    }
}

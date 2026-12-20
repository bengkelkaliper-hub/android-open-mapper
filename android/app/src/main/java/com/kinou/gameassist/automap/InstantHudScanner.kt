package com.kinou.gameassist.automap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

@Serializable
data class FullHudJoystickDto(
    val enabled: Boolean = true,
    val x: Float = 200f,
    val y: Float = 740f,
    val radius: Float = 120f
)

@Serializable
data class FullHudPwmDto(
    val enabled: Boolean = false,
    @SerialName("left_x") val leftX: Float = 140f,
    @SerialName("left_y") val leftY: Float = 780f,
    @SerialName("right_x") val rightX: Float = 280f,
    @SerialName("right_y") val rightY: Float = 780f
)

@Serializable
data class FullHudCameraDto(
    val enabled: Boolean = true,
    val x1: Float = 480f,
    val y1: Float = 140f,
    val x2: Float = 960f,
    val y2: Float = 860f
)

@Serializable
data class FullHudButtonDto(
    val x: Float,
    val y: Float,
    val radius: Float = 48f,
    val label: String,
    @SerialName("gamepad_button") val gamepadButton: String,
    val role: String = "normal",
    val mode: String = "HOLD",
    @SerialName("is_vehicle_toggle") val isVehicleToggle: Boolean = false,
    @SerialName("swipe_end_x") val swipeEndX: Float? = null,
    @SerialName("swipe_end_y") val swipeEndY: Float? = null
)

@Serializable
data class FullHudPayloadDto(
    @SerialName("hud_mode") val hudMode: String = "on_foot",
    val joystick: FullHudJoystickDto? = null,
    @SerialName("pwm_steering") val pwmSteering: FullHudPwmDto? = null,
    @SerialName("camera_zone") val cameraZone: FullHudCameraDto? = null,
    val buttons: List<FullHudButtonDto> = emptyList()
)

object InstantHudScanner {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun buildFullHudPrompt(targetLayer: RecordingLayer, gamePackage: String?): String = buildString {
        appendLine("You are an Android mobile game HUD detector for an Xbox controller mapper.")
        appendLine("Analyze the attached live game screenshot (${targetLayer.name} HUD${if (!gamePackage.isNullOrBlank()) ", package: $gamePackage" else ""}).")
        appendLine("Return normalized coordinates in 0..1000 scale (0=top/left, 1000=bottom/right).")
        if (targetLayer == RecordingLayer.DRIVING) {
            appendLine("This is a DRIVING / VEHICLE HUD:")
            appendLine("- If there are separate left/right steering buttons on the left, set pwm_steering.enabled=true with left_x/left_y and right_x/right_y, and joystick.enabled=false.")
            appendLine("- Otherwise if there is a steering wheel/joystick on the left, set joystick.enabled=true.")
            appendLine("- Locate Gas (BUTTON_R2, HOLD), Brake/Reverse (BUTTON_L2, HOLD), Handbrake (BUTTON_A), Boost/Fire (BUTTON_R1), and Exit Vehicle (BUTTON_Y, is_vehicle_toggle=true).")
        } else {
            appendLine("This is an ON-FOOT HUD:")
            appendLine("- Locate the left movement joystick (joystick.enabled=true, x, y, radius).")
            appendLine("- Locate the right-side camera swipe zone (camera_zone.enabled=true, x1, y1, x2, y2).")
            appendLine("- Locate all visible action buttons (Fire=BUTTON_R2 role=fire, Jump=BUTTON_A, Reload/Action=BUTTON_X role=reload, Crouch=BUTTON_B, Aim=BUTTON_L2 role=ads, Grenade/Alt=BUTTON_R1, Enter Vehicle=BUTTON_Y is_vehicle_toggle=true).")
        }
        appendLine("Allowed gamepad_button values: ${VisionAutoLabeler.ALLOWED_GAMEPAD_BUTTONS.joinToString(", ")}.")
        appendLine("Do not duplicate gamepad_button in the same layer.")
        appendLine("Return ONLY valid JSON matching:")
        appendLine("""{"hud_mode":"${targetLayer.name.lowercase()}","joystick":{"enabled":true,"x":200,"y":740,"radius":120},"pwm_steering":{"enabled":false,"left_x":140,"left_y":780,"right_x":280,"right_y":780},"camera_zone":{"enabled":true,"x1":480,"y1":140,"x2":960,"y2":860},"buttons":[{"x":850,"y":720,"radius":55,"label":"Fire","gamepad_button":"BUTTON_R2","role":"fire","mode":"HOLD","is_vehicle_toggle":false,"swipe_end_x":null,"swipe_end_y":null}]}""")
    }

    fun buildFullHudRequestJson(
        base64Jpeg: String,
        targetLayer: RecordingLayer,
        gamePackage: String?
    ): String {
        val body = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put("text", buildFullHudPrompt(targetLayer, gamePackage))
                        })
                        add(buildJsonObject {
                            put("inline_data", buildJsonObject {
                                put("mime_type", "image/jpeg")
                                put("data", base64Jpeg)
                            })
                        })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("responseMimeType", "application/json")
                put("temperature", 0.1)
            })
        }
        return body.toString()
    }

    fun parseFullHudLayout(
        aiJsonText: String,
        targetLayer: RecordingLayer,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int
    ): DetectedHudLayout {
        val clean = aiJsonText.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        val dto = json.decodeFromString<FullHudPayloadDto>(clean)

        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        val sLeft = safeLeft.toFloat()
        val sTop = safeTop.toFloat()
        val sRight = safeRight.coerceAtLeast(safeLeft + 1).toFloat()
        val sBottom = safeBottom.coerceAtLeast(safeTop + 1).toFloat()

        val joystick = when {
            dto.pwmSteering?.enabled == true -> {
                val pwm = dto.pwmSteering
                val anchor = "BOTTOM_LEFT"
                val lEnc = SafeAreaCoordResolver.encodeWithAnchor((pwm.leftX / 1000f) * w, (pwm.leftY / 1000f) * h, anchor, sLeft, sTop, sRight, sBottom)
                val rEnc = SafeAreaCoordResolver.encodeWithAnchor((pwm.rightX / 1000f) * w, (pwm.rightY / 1000f) * h, anchor, sLeft, sTop, sRight, sBottom)
                JoystickConfig(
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
            }
            dto.joystick?.enabled == true -> {
                val j = dto.joystick
                val enc = SafeAreaCoordResolver.screenToAnchor((j.x / 1000f) * w, (j.y / 1000f) * h, sLeft, sTop, sRight, sBottom)
                JoystickConfig(
                    enabled = true,
                    centerX = enc.x,
                    centerY = enc.y,
                    radius = (j.radius / 1000f).coerceIn(0.08f, 0.22f),
                    deadzone = 0.10f,
                    anchor = enc.anchor
                )
            }
            else -> JoystickConfig(enabled = false)
        }

        val camera = if (dto.cameraZone?.enabled == true) {
            val c = dto.cameraZone
            val x1 = (c.x1 / 1000f).coerceIn(0.35f, 0.85f)
            val x2 = (c.x2 / 1000f).coerceIn(x1 + 0.10f, 0.99f)
            val y1 = (c.y1 / 1000f).coerceIn(0.05f, 0.75f)
            val y2 = (c.y2 / 1000f).coerceIn(y1 + 0.12f, 0.95f)
            CameraConfig(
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
        } else {
            CameraConfig(enabled = false)
        }

        val usedKeys = mutableSetOf<String>()
        val targetSwitch = if (targetLayer == RecordingLayer.ON_FOOT) "driving" else "on_foot"
        val buttons = mutableListOf<ButtonConfig>()

        dto.buttons.forEachIndexed { idx, b ->
            val key = b.gamepadButton.trim().uppercase()
            if (key !in VisionAutoLabeler.ALLOWED_GAMEPAD_BUTTONS || key in usedKeys) return@forEachIndexed
            usedKeys.add(key)

            val enc = SafeAreaCoordResolver.screenToAnchor((b.x / 1000f) * w, (b.y / 1000f) * h, sLeft, sTop, sRight, sBottom)
            val swipeEnd = if (b.swipeEndX != null && b.swipeEndY != null) {
                SafeAreaCoordResolver.encodeWithAnchor((b.swipeEndX / 1000f) * w, (b.swipeEndY / 1000f) * h, enc.anchor, sLeft, sTop, sRight, sBottom)
            } else null

            val role = when (b.role.trim().lowercase()) {
                "fire" -> ButtonRole.FIRE
                "reload" -> ButtonRole.RELOAD
                "ads" -> ButtonRole.ADS
                else -> ButtonRole.NORMAL
            }
            val mode = if (b.mode.trim().uppercase() == "TAP") ButtonMode.TAP else ButtonMode.HOLD

            buttons.add(
                ButtonConfig(
                    id = "${targetLayer.name.lowercase()}_ai_${idx + 1}",
                    label = b.label.trim().ifBlank { key.replace("BUTTON_", "") }.take(36),
                    gamepadButton = key,
                    x = enc.x,
                    y = enc.y,
                    radius = (b.radius / 1000f).coerceIn(0.032f, 0.078f),
                    mode = mode,
                    role = role,
                    anchor = enc.anchor,
                    swipeEndX = swipeEnd?.x,
                    swipeEndY = swipeEnd?.y,
                    switchToLayerId = if (b.isVehicleToggle) targetSwitch else null,
                    switchLayerDelayMs = 120L
                )
            )
        }

        return DetectedHudLayout(targetLayer, joystick, camera, buttons)
    }

    fun mergeDetectedLayerIntoProfile(
        existingProfile: GameProfile?,
        detected: DetectedHudLayout,
        detectedPackage: String?,
        gameName: String? = null
    ): GameProfile {
        val layerId = if (detected.layer == RecordingLayer.ON_FOOT) "on_foot" else "driving"
        val layerName = if (detected.layer == RecordingLayer.ON_FOOT) "On-Foot" else "Driving"
        val newLayer = GameLayer(
            id = layerId,
            name = layerName,
            joystick = detected.joystick.copy(),
            camera = detected.camera.copy(),
            buttons = detected.buttons.map { it.copy() }.toMutableList()
        )

        val pkg = detectedPackage?.takeIf { it.isNotBlank() }
            ?: existingProfile?.packageName
            ?: "net.apex_designs.pb3"

        val resolvedName = gameName?.takeIf { it.isNotBlank() }
            ?: if (pkg == "net.apex_designs.pb3") "Payback 3 (Auto-Map)"
            else existingProfile?.name ?: "Auto-Map (${pkg.substringAfterLast('.')})"

        val canReuseExisting = existingProfile != null &&
            (existingProfile.packageName == pkg || existingProfile.id.startsWith("automap_"))

        val profile = if (canReuseExisting && existingProfile != null) {
            val copy = existingProfile.copy(
                name = resolvedName,
                packageName = pkg,
                joystick = existingProfile.joystick.copy(),
                camera = existingProfile.camera.copy(),
                buttons = existingProfile.buttons.map { it.copy() }.toMutableList(),
                settings = existingProfile.settings.copy(exclusiveController = true),
                layers = existingProfile.layers.map { l ->
                    l.copy(
                        joystick = l.joystick.copy(),
                        camera = l.camera.copy(),
                        buttons = l.buttons.map { it.copy() }.toMutableList()
                    )
                }.toMutableList()
            )
            // Migrate legacy single-layer profile into on_foot layer before adding driving
            if (copy.layers.isEmpty() && layerId == "driving") {
                copy.layers.add(
                    GameLayer(
                        id = "on_foot",
                        name = "On-Foot",
                        joystick = copy.joystick.copy(),
                        camera = copy.camera.copy(),
                        buttons = copy.buttons.map { it.copy() }.toMutableList()
                    )
                )
            }
            val existingIdx = copy.layers.indexOfFirst { it.id == layerId }
            if (existingIdx >= 0) {
                copy.layers[existingIdx] = newLayer
            } else {
                copy.layers.add(newLayer)
            }
            copy
        } else {
            GameProfile(
                id = "automap_${UUID.randomUUID().toString().take(8)}",
                name = resolvedName,
                packageName = pkg,
                description = "1-Tap Auto-Map HUD",
                joystick = newLayer.joystick.copy(),
                camera = newLayer.camera.copy(),
                buttons = newLayer.buttons.map { it.copy() }.toMutableList(),
                settings = GameSettings(exclusiveController = true),
                layers = mutableListOf(newLayer),
                defaultLayerId = layerId
            )
        }

        // Ensure 2-layer link if both layers exist
        if (profile.layers.size > 1) {
            val onFoot = profile.layers.firstOrNull { it.id == "on_foot" }
            val driving = profile.layers.firstOrNull { it.id == "driving" }
            if (onFoot != null && driving != null) {
                if (onFoot.buttons.none { it.switchToLayerId == "driving" }) {
                    onFoot.buttons.firstOrNull { it.gamepadButton == "BUTTON_Y" }?.let {
                        it.switchToLayerId = "driving"
                        it.switchLayerDelayMs = 120L
                    }
                }
                if (driving.buttons.none { it.switchToLayerId == "on_foot" }) {
                    driving.buttons.firstOrNull { it.gamepadButton == "BUTTON_Y" }?.let {
                        it.switchToLayerId = "on_foot"
                        it.switchLayerDelayMs = 120L
                    }
                }
            }
            profile.defaultLayerId = profile.layers.firstOrNull { it.id == "on_foot" }?.id ?: profile.layers[0].id
        } else if (profile.layers.size == 1) {
            profile.defaultLayerId = profile.layers[0].id
        }

        val defLayer = profile.layers.firstOrNull { it.id == profile.defaultLayerId } ?: profile.layers.firstOrNull()
        if (defLayer != null) {
            profile.joystick = defLayer.joystick.copy()
            profile.camera = defLayer.camera.copy()
            profile.buttons = defLayer.buttons.map { it.copy() }.toMutableList()
        }
        return profile
    }

    suspend fun scanScreenshot(
        context: Context,
        screenshotFile: File,
        targetLayer: RecordingLayer,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int,
        gamePackage: String?
    ): Pair<DetectedHudLayout, String> = withContext(Dispatchers.IO) {
        val apiKey = AiSettingsStore.getApiKey(context).trim()
        if (apiKey.isNotEmpty()) {
            val aiResult = runCatching {
                val b64 = encodeFileToBase64Jpeg(screenshotFile) ?: error("Cannot encode screenshot")
                val reqJson = buildFullHudRequestJson(b64, targetLayer, gamePackage)
                val model = AiSettingsStore.getModel(context)
                val endpoint = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 25_000
                    readTimeout = 25_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                try {
                    conn.outputStream.use { it.write(reqJson.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                    if (code !in 200..299) error("HTTP $code")
                    val text = VisionAutoLabeler.parseGeminiResponseText(raw) ?: error("Empty AI body")
                    parseFullHudLayout(text, targetLayer, screenW, screenH, safeLeft, safeTop, safeRight, safeBottom)
                } finally {
                    conn.disconnect()
                }
            }
            if (aiResult.isSuccess) {
                return@withContext aiResult.getOrThrow() to "Gemini Vision AI"
            }
        }

        val offline = OfflineHudDetector.detectFromScreenshotFile(
            file = screenshotFile,
            targetLayer = targetLayer,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        ) ?: DetectedHudLayout(
            layer = targetLayer,
            joystick = JoystickConfig(enabled = true, anchor = "BOTTOM_LEFT"),
            camera = CameraConfig(enabled = targetLayer == RecordingLayer.ON_FOOT),
            buttons = mutableListOf()
        )
        return@withContext offline to "Offline HUD Scanner"
    }

    private fun encodeFileToBase64Jpeg(file: File, maxWidth: Int = 1280): String? {
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        val origW = bmp.width.coerceAtLeast(1)
        val origH = bmp.height.coerceAtLeast(1)
        val scale = if (origW > maxWidth) maxWidth.toFloat() / origW.toFloat() else 1f
        val target = if (scale < 0.999f) {
            Bitmap.createScaledBitmap(bmp, (origW * scale).toInt().coerceAtLeast(1), (origH * scale).toInt().coerceAtLeast(1), true).also {
                if (it != bmp) bmp.recycle()
            }
        } else bmp

        val baos = ByteArrayOutputStream()
        target.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        target.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }
}

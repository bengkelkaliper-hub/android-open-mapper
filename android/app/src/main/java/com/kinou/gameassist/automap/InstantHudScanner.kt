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
import kotlin.math.max

data class ScanOutcome(
    val layout: DetectedHudLayout,
    val source: String,
    val aiError: String? = null
)

@Serializable
data class FullHudJoystickDto(
    val enabled: Boolean = true,
    @SerialName("box_2d") val box2d: List<Float>? = null,
    val x: Float = 200f,
    val y: Float = 740f,
    val radius: Float = 120f
)

@Serializable
data class FullHudPwmDto(
    val enabled: Boolean = false,
    @SerialName("left_box_2d") val leftBox2d: List<Float>? = null,
    @SerialName("right_box_2d") val rightBox2d: List<Float>? = null,
    @SerialName("left_x") val leftX: Float = 140f,
    @SerialName("left_y") val leftY: Float = 780f,
    @SerialName("right_x") val rightX: Float = 280f,
    @SerialName("right_y") val rightY: Float = 780f
)

@Serializable
data class FullHudCameraDto(
    val enabled: Boolean = true,
    val x1: Float = 560f,
    val y1: Float = 220f,
    val x2: Float = 800f,
    val y2: Float = 620f
)

@Serializable
data class FullHudButtonDto(
    @SerialName("box_2d") val box2d: List<Float>? = null,
    val x: Float = 500f,
    val y: Float = 500f,
    val radius: Float = 48f,
    val label: String = "Action",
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
        appendLine("Use Gemini native bounding boxes: box_2d = [ymin, xmin, ymax, xmax] in 0..1000 normalized image coordinates (ymin=top, xmin=left, ymax=bottom, xmax=right).")
        if (targetLayer == RecordingLayer.DRIVING) {
            appendLine("This is a DRIVING / VEHICLE HUD:")
            appendLine("- If there are separate left/right steering arrow buttons on the left, set pwm_steering.enabled=true with left_box_2d and right_box_2d, and joystick.enabled=false.")
            appendLine("- Otherwise if there is a steering wheel/joystick on the left, set joystick.enabled=true with box_2d.")
            appendLine("- Locate Gas (BUTTON_R2, HOLD), Brake/Reverse (BUTTON_L2, HOLD), Handbrake (BUTTON_A), Boost/Fire (BUTTON_R1), and Exit Vehicle (BUTTON_Y, is_vehicle_toggle=true).")
        } else {
            appendLine("This is an ON-FOOT HUD:")
            appendLine("- Locate the left movement joystick (joystick.enabled=true, box_2d).")
            appendLine("- Locate an open right-side camera swipe zone (camera_zone.enabled=true, x1, y1, x2, y2 in 0..1000) that avoids buttons.")
            appendLine("- Locate all visible action buttons using box_2d: Fire=BUTTON_R2 role=fire, Jump=BUTTON_A, Reload/Action=BUTTON_X role=reload, Crouch=BUTTON_B, Aim=BUTTON_L2 role=ads, Grenade/Alt=BUTTON_R1, Enter Vehicle=BUTTON_Y is_vehicle_toggle=true.")
        }
        appendLine("Allowed gamepad_button values: ${VisionAutoLabeler.ALLOWED_GAMEPAD_BUTTONS.joinToString(", ")}.")
        appendLine("Do not duplicate gamepad_button in the same layer.")
        appendLine("Return ONLY valid JSON matching:")
        appendLine("""{"hud_mode":"${targetLayer.name.lowercase()}","joystick":{"enabled":true,"box_2d":[600,110,840,290]},"pwm_steering":{"enabled":false,"left_box_2d":[700,80,850,180],"right_box_2d":[700,200,850,300]},"camera_zone":{"enabled":true,"x1":560,"y1":220,"x2":800,"y2":620},"buttons":[{"box_2d":[650,800,790,900],"label":"Fire","gamepad_button":"BUTTON_R2","role":"fire","mode":"HOLD","is_vehicle_toggle":false}]}""")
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

    private fun box2dCenterAndRadius(box2d: List<Float>): Triple<Float, Float, Float> {
        val ymin = box2d[0].coerceIn(0f, 1000f)
        val xmin = box2d[1].coerceIn(0f, 1000f)
        val ymax = box2d[2].coerceIn(ymin, 1000f)
        val xmax = box2d[3].coerceIn(xmin, 1000f)
        val cx = ((xmin + xmax) * 0.5f / 1000f).coerceIn(0.02f, 0.98f)
        val cy = ((ymin + ymax) * 0.5f / 1000f).coerceIn(0.02f, 0.98f)
        val r = (max(xmax - xmin, ymax - ymin) * 0.5f / 1000f).coerceIn(0.032f, 0.085f)
        return Triple(cx, cy, r)
    }

    fun parseFullHudLayout(
        aiJsonText: String,
        targetLayer: RecordingLayer,
        screenW: Int = 2400,
        screenH: Int = 1080,
        safeLeft: Int = 0,
        safeTop: Int = 0,
        safeRight: Int = screenW,
        safeBottom: Int = screenH
    ): DetectedHudLayout {
        val clean = aiJsonText.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        val dto = json.decodeFromString<FullHudPayloadDto>(clean)

        val joystick = when {
            dto.pwmSteering?.enabled == true -> {
                val pwm = dto.pwmSteering
                val (lx, ly, _) = if (pwm.leftBox2d != null && pwm.leftBox2d.size >= 4) {
                    box2dCenterAndRadius(pwm.leftBox2d)
                } else {
                    Triple((pwm.leftX / 1000f).coerceIn(0.02f, 0.98f), (pwm.leftY / 1000f).coerceIn(0.02f, 0.98f), 0.05f)
                }
                val (rx, ry, _) = if (pwm.rightBox2d != null && pwm.rightBox2d.size >= 4) {
                    box2dCenterAndRadius(pwm.rightBox2d)
                } else {
                    Triple((pwm.rightX / 1000f).coerceIn(0.02f, 0.98f), (pwm.rightY / 1000f).coerceIn(0.02f, 0.98f), 0.05f)
                }
                JoystickConfig(
                    enabled = true,
                    centerX = (lx + rx) * 0.5f,
                    centerY = (ly + ry) * 0.5f,
                    radius = 0.13f,
                    deadzone = 0.10f,
                    raaKeepAlive = false,
                    anchor = null,
                    pwmSteeringEnabled = true,
                    pwmLeftX = lx,
                    pwmLeftY = ly,
                    pwmRightX = rx,
                    pwmRightY = ry,
                    pwmPeriodMs = 60L,
                    pwmFullHoldThreshold = 0.88f
                )
            }
            dto.joystick?.enabled == true -> {
                val j = dto.joystick
                val (jx, jy, jr) = if (j.box2d != null && j.box2d.size >= 4) {
                    box2dCenterAndRadius(j.box2d)
                } else {
                    Triple((j.x / 1000f).coerceIn(0.02f, 0.98f), (j.y / 1000f).coerceIn(0.02f, 0.98f), (j.radius / 1000f))
                }
                JoystickConfig(
                    enabled = true,
                    centerX = jx,
                    centerY = jy,
                    radius = jr.coerceIn(0.08f, 0.22f),
                    deadzone = 0.10f,
                    raaKeepAlive = false,
                    anchor = null
                )
            }
            else -> JoystickConfig(enabled = false, raaKeepAlive = false)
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
                sensitivityX = 0.90f,
                sensitivityY = 0.70f,
                smoothing = 0.18f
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

            val (bx, by, br) = if (b.box2d != null && b.box2d.size >= 4) {
                box2dCenterAndRadius(b.box2d)
            } else {
                Triple((b.x / 1000f).coerceIn(0.02f, 0.98f), (b.y / 1000f).coerceIn(0.02f, 0.98f), (b.radius / 1000f).coerceIn(0.032f, 0.078f))
            }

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
                    x = bx,
                    y = by,
                    radius = br.coerceIn(0.032f, 0.078f),
                    mode = mode,
                    role = role,
                    anchor = null,
                    swipeEndX = b.swipeEndX?.let { (it / 1000f).coerceIn(0.02f, 0.98f) },
                    swipeEndY = b.swipeEndY?.let { (it / 1000f).coerceIn(0.02f, 0.98f) },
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
                description = "Auto-Map HUD",
                joystick = newLayer.joystick.copy(),
                camera = newLayer.camera.copy(),
                buttons = newLayer.buttons.map { it.copy() }.toMutableList(),
                settings = GameSettings(exclusiveController = true),
                layers = mutableListOf(newLayer),
                defaultLayerId = layerId
            )
        }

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

    suspend fun testApiKey(apiKey: String, model: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = apiKey.trim()
            require(cleanKey.isNotEmpty()) { "API Key kosong" }
            val cleanModel = model.trim().ifBlank { AiSettingsStore.DEFAULT_MODEL }
            val body = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", "Reply with OK") })
                        })
                    })
                })
            }.toString()
            callGeminiEndpoint(cleanKey, cleanModel, body)
            "API Key Valid ($cleanModel)"
        }
    }

    private fun callGeminiEndpoint(apiKey: String, model: String, reqJson: String): String {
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
            if (code !in 200..299) {
                throw GeminiHttpException(code, raw.take(180))
            }
            return raw
        } finally {
            conn.disconnect()
        }
    }

    private class GeminiHttpException(val code: Int, val body: String) : Exception("HTTP $code: $body")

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
    ): ScanOutcome = withContext(Dispatchers.IO) {
        val apiKey = AiSettingsStore.getApiKey(context).trim()
        var aiFailure: String? = null

        if (apiKey.isNotEmpty()) {
            val aiResult = runCatching {
                val b64 = encodeFileToBase64Jpeg(screenshotFile) ?: error("Gagal encode gambar")
                val reqJson = buildFullHudRequestJson(b64, targetLayer, gamePackage)
                val primaryModel = AiSettingsStore.getModel(context)
                val raw = try {
                    callGeminiEndpoint(apiKey, primaryModel, reqJson)
                } catch (e: GeminiHttpException) {
                    if (e.code == 404 && primaryModel != "gemini-2.0-flash") {
                        callGeminiEndpoint(apiKey, "gemini-2.0-flash", reqJson)
                    } else {
                        throw e
                    }
                }
                val text = VisionAutoLabeler.parseGeminiResponseText(raw) ?: error("Respon Gemini kosong")
                parseFullHudLayout(text, targetLayer, screenW, screenH, safeLeft, safeTop, safeRight, safeBottom)
            }
            if (aiResult.isSuccess) {
                return@withContext ScanOutcome(aiResult.getOrThrow(), "Gemini Vision AI", null)
            } else {
                aiFailure = "Gemini gagal: ${aiResult.exceptionOrNull()?.message ?: "unknown error"}"
            }
        } else {
            aiFailure = "Gemini API Key belum diisi (pakai Offline Scanner)."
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
            joystick = JoystickConfig(enabled = true, raaKeepAlive = false, anchor = "BOTTOM_LEFT"),
            camera = CameraConfig(enabled = targetLayer == RecordingLayer.ON_FOOT, mode = CameraMode.AIM),
            buttons = mutableListOf()
        )
        return@withContext ScanOutcome(offline, "Offline HUD Scanner", aiFailure)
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
        target.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        target.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }
}

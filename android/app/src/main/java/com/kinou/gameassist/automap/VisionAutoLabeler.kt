package com.kinou.gameassist.automap

import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import com.kinou.gameassist.data.model.GameProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class AiLabelResult(
    val updatedCount: Int,
    val warnings: List<String> = emptyList()
)

@Serializable
data class AiButtonSuggestion(
    val index: Int,
    val label: String,
    @SerialName("gamepad_button") val gamepadButton: String,
    val role: String = "normal",
    val mode: String = "HOLD",
    @SerialName("is_vehicle_toggle") val isVehicleToggle: Boolean = false
)

@Serializable
data class AiLabelPayload(
    @SerialName("on_foot") val onFoot: List<AiButtonSuggestion> = emptyList(),
    val driving: List<AiButtonSuggestion> = emptyList()
)

object VisionAutoLabeler {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    val ALLOWED_GAMEPAD_BUTTONS = setOf(
        "BUTTON_A", "BUTTON_B", "BUTTON_X", "BUTTON_Y",
        "BUTTON_L1", "BUTTON_R1", "BUTTON_L2", "BUTTON_R2",
        "BUTTON_THUMBL", "BUTTON_THUMBR",
        "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT",
        "BUTTON_SELECT", "BUTTON_START"
    )

    fun buildPrompt(hasDrivingLayer: Boolean): String = buildString {
        appendLine("You are an Android mobile game HUD analyzer for an Xbox controller mapper.")
        appendLine("Analyze the numbered yellow circles (#1, #2, ...) on the attached game screenshot(s).")
        appendLine("Image 1 is the ON-FOOT HUD.")
        if (hasDrivingLayer) {
            appendLine("Image 2 is the DRIVING / VEHICLE HUD.")
        }
        appendLine("For each numbered circle, identify the in-game icon/action and assign the best standard Xbox controller button from:")
        appendLine(ALLOWED_GAMEPAD_BUTTONS.joinToString(", "))
        appendLine("Use role one of: normal, fire, reload, ads. Use mode one of: HOLD, TAP.")
        appendLine("Set is_vehicle_toggle=true ONLY for the button that enters or exits a vehicle.")
        appendLine("Do not assign the same gamepad_button twice within the same layer.")
        appendLine("Return ONLY valid JSON matching:")
        appendLine("""{"on_foot":[{"index":1,"label":"Fire","gamepad_button":"BUTTON_R2","role":"fire","mode":"HOLD","is_vehicle_toggle":false}],"driving":[]}""")
    }

    fun buildRequestJson(
        onFootBase64Jpeg: String,
        drivingBase64Jpeg: String?
    ): String {
        val parts = buildJsonArray {
            add(buildJsonObject {
                put("text", buildPrompt(drivingBase64Jpeg != null))
            })
            add(buildJsonObject {
                put("inline_data", buildJsonObject {
                    put("mime_type", "image/jpeg")
                    put("data", onFootBase64Jpeg)
                })
            })
            if (!drivingBase64Jpeg.isNullOrBlank()) {
                add(buildJsonObject {
                    put("inline_data", buildJsonObject {
                        put("mime_type", "image/jpeg")
                        put("data", drivingBase64Jpeg)
                    })
                })
            }
        }
        val body = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", parts)
                })
            })
            put("generationConfig", buildJsonObject {
                put("responseMimeType", "application/json")
                put("temperature", 0.1)
            })
        }
        return body.toString()
    }

    fun parseGeminiResponseText(rawHttpBody: String): String? {
        return try {
            val root = json.parseToJsonElement(rawHttpBody).jsonObject
            val candidates = root["candidates"]?.jsonArray ?: return null
            if (candidates.isEmpty()) return null
            val parts = candidates[0].jsonObject["content"]?.jsonObject?.get("parts")?.jsonArray ?: return null
            if (parts.isEmpty()) return null
            val rawText = parts[0].jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: return null
            stripCodeFences(rawText)
        } catch (_: Exception) {
            null
        }
    }

    private fun stripCodeFences(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutStart = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed.removePrefix("```")
        return withoutStart.removeSuffix("```").trim()
    }

    fun applyAiLabelsToProfile(aiJsonText: String, profile: GameProfile): AiLabelResult {
        val payload = json.decodeFromString<AiLabelPayload>(stripCodeFences(aiJsonText))
        val warnings = mutableListOf<String>()
        var updated = 0

        if (profile.layers.isNotEmpty()) {
            val onFootLayer = profile.layers.firstOrNull { it.id == "on_foot" } ?: profile.layers[0]
            updated += applySuggestionsToButtons(
                suggestions = payload.onFoot,
                buttons = onFootLayer.buttons,
                targetSwitchLayerId = if (profile.layers.size > 1) profile.layers[1].id else null,
                warnings = warnings
            )

            if (profile.layers.size > 1 && payload.driving.isNotEmpty()) {
                val drivingLayer = profile.layers.firstOrNull { it.id == "driving" } ?: profile.layers[1]
                updated += applySuggestionsToButtons(
                    suggestions = payload.driving,
                    buttons = drivingLayer.buttons,
                    targetSwitchLayerId = onFootLayer.id,
                    warnings = warnings
                )
            }

            // Keep top-level profile.buttons synced with default layer
            val defLayer = profile.layers.firstOrNull { it.id == profile.defaultLayerId } ?: onFootLayer
            profile.buttons = defLayer.buttons.map { it.copy() }.toMutableList()
        } else {
            updated += applySuggestionsToButtons(
                suggestions = payload.onFoot,
                buttons = profile.buttons,
                targetSwitchLayerId = null,
                warnings = warnings
            )
        }

        return AiLabelResult(updatedCount = updated, warnings = warnings)
    }

    private fun applySuggestionsToButtons(
        suggestions: List<AiButtonSuggestion>,
        buttons: MutableList<ButtonConfig>,
        targetSwitchLayerId: String?,
        warnings: MutableList<String>
    ): Int {
        var count = 0
        val assignedKeys = mutableSetOf<String>()
        for (s in suggestions) {
            val idx = s.index - 1
            if (idx !in buttons.indices) {
                warnings.add("Ignored out-of-range button #${s.index}")
                continue
            }
            val btn = buttons[idx]
            val cleanLabel = s.label.trim().take(40)
            if (cleanLabel.isNotEmpty()) {
                btn.label = cleanLabel
            }

            val normKey = s.gamepadButton.trim().uppercase()
            if (normKey in ALLOWED_GAMEPAD_BUTTONS) {
                if (normKey in assignedKeys) {
                    warnings.add("Duplicate AI key $normKey for #${s.index}; kept ${btn.gamepadButton}")
                } else {
                    btn.gamepadButton = normKey
                    assignedKeys.add(normKey)
                }
            }

            btn.role = when (s.role.trim().lowercase()) {
                "fire" -> ButtonRole.FIRE
                "reload" -> ButtonRole.RELOAD
                "ads" -> ButtonRole.ADS
                else -> ButtonRole.NORMAL
            }
            btn.mode = when (s.mode.trim().uppercase()) {
                "TAP" -> ButtonMode.TAP
                else -> ButtonMode.HOLD
            }
            if (s.isVehicleToggle && targetSwitchLayerId != null) {
                btn.switchToLayerId = targetSwitchLayerId
                btn.switchLayerDelayMs = 120L
            }
            count++
        }
        return count
    }

    suspend fun labelProfileWithGemini(
        apiKey: String,
        model: String,
        profile: GameProfile,
        session: RecordedSession
    ): Result<AiLabelResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = apiKey.trim()
            require(cleanKey.isNotEmpty()) { "Gemini API key is empty" }

            val onFootPath = session.onFootScreenshotPath ?: error("No On-Foot screenshot captured")
            val onFootFile = File(onFootPath)
            val onFootButtons = if (profile.layers.isNotEmpty()) profile.layers[0].buttons else profile.buttons
            val onFootB64 = HudScreenshotAnnotator.annotateToBase64Jpeg(
                screenshotFile = onFootFile,
                buttons = onFootButtons,
                safeLeft = session.safeLeft,
                safeTop = session.safeTop,
                safeRight = session.safeRight,
                safeBottom = session.safeBottom
            ) ?: error("Failed to annotate On-Foot screenshot")

            val drivingB64 = if (profile.layers.size > 1 && !session.drivingScreenshotPath.isNullOrBlank()) {
                HudScreenshotAnnotator.annotateToBase64Jpeg(
                    screenshotFile = File(session.drivingScreenshotPath),
                    buttons = profile.layers[1].buttons,
                    safeLeft = session.safeLeft,
                    safeTop = session.safeTop,
                    safeRight = session.safeRight,
                    safeBottom = session.safeBottom
                )
            } else null

            val reqJson = buildRequestJson(onFootB64, drivingB64)
            val cleanModel = model.trim().ifBlank { AiSettingsStore.DEFAULT_MODEL }
            val endpoint = URL("https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$cleanKey")
            val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            try {
                conn.outputStream.use { it.write(reqJson.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val rawBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code !in 200..299) {
                    error("Gemini HTTP $code: ${rawBody.take(220)}")
                }
                val aiText = parseGeminiResponseText(rawBody) ?: error("Empty response from Gemini")
                applyAiLabelsToProfile(aiText, profile)
            } finally {
                conn.disconnect()
            }
        }
    }
}

package com.kinou.gameassist.automap

import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import com.kinou.gameassist.data.model.GameLayer
import com.kinou.gameassist.data.model.GameProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionAutoLabelerTest {

    @Test
    fun buildsRequestAndParsesGeminiResponseWithCodeFences() {
        val req = VisionAutoLabeler.buildRequestJson("AAA=", "BBB=")
        assertTrue(req.contains("AAA="))
        assertTrue(req.contains("BBB="))
        assertTrue(req.contains("DRIVING / VEHICLE HUD"))

        val fakeGeminiHttp = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "```json\n{\"on_foot\":[{\"index\":1,\"label\":\"Shoot\",\"gamepad_button\":\"BUTTON_R2\",\"role\":\"fire\",\"mode\":\"HOLD\",\"is_vehicle_toggle\":false},{\"index\":2,\"label\":\"Car Door\",\"gamepad_button\":\"BUTTON_Y\",\"role\":\"normal\",\"mode\":\"TAP\",\"is_vehicle_toggle\":true}],\"driving\":[{\"index\":1,\"label\":\"Accelerator\",\"gamepad_button\":\"BUTTON_R2\",\"role\":\"normal\",\"mode\":\"HOLD\",\"is_vehicle_toggle\":false}]}\n```"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val extracted = VisionAutoLabeler.parseGeminiResponseText(fakeGeminiHttp)
        assertNotNull(extracted)

        val profile = GameProfile(
            id = "p1",
            name = "Test",
            layers = mutableListOf(
                GameLayer(
                    id = "on_foot",
                    name = "On-Foot",
                    buttons = mutableListOf(
                        ButtonConfig("b1", "Btn 1", "BUTTON_A", 0.8f, 0.7f),
                        ButtonConfig("b2", "Btn 2", "BUTTON_X", 0.7f, 0.3f)
                    )
                ),
                GameLayer(
                    id = "driving",
                    name = "Driving",
                    buttons = mutableListOf(
                        ButtonConfig("d1", "Pedal", "BUTTON_A", 0.85f, 0.8f)
                    )
                )
            ),
            defaultLayerId = "on_foot"
        )

        val result = VisionAutoLabeler.applyAiLabelsToProfile(extracted!!, profile)
        assertEquals(3, result.updatedCount)

        val b1 = profile.layers[0].buttons[0]
        assertEquals("Shoot", b1.label)
        assertEquals("BUTTON_R2", b1.gamepadButton)
        assertEquals(ButtonRole.FIRE, b1.role)
        assertEquals(ButtonMode.HOLD, b1.mode)

        val b2 = profile.layers[0].buttons[1]
        assertEquals("Car Door", b2.label)
        assertEquals("BUTTON_Y", b2.gamepadButton)
        assertEquals("driving", b2.switchToLayerId)

        val d1 = profile.layers[1].buttons[0]
        assertEquals("Accelerator", d1.label)
        assertEquals("BUTTON_R2", d1.gamepadButton)
    }
}

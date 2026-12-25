package com.dictee.selfhosted.ext.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeConfigTest {

    @Test
    fun parsesHexColorsCorrectly() {
        assertEquals(0xFF141416.toInt(), parseColorHex("#141416", 0))
        assertEquals(0xFFA8C7FA.toInt(), parseColorHex("#A8C7FA", 0))
        assertEquals(0x80FFFFFF.toInt(), parseColorHex("#80FFFFFF", 0))
        assertEquals(0x12345678, parseColorHex("invalid", 0x12345678))
    }

    @Test
    fun parsesThemeJsonSafely() {
        val json = """
            {
              "id": "custom_test",
              "name": "Тестовая тема",
              "mode": "dark",
              "description": "Описание",
              "colors": {
                "background": "#141416",
                "surface": "#1C1C1E",
                "accent": "#A8C7FA",
                "bubbleIdleBg": "#353538",
                "bubbleIdleIcon": "#E3E3E5"
              },
              "geometry": {
                "cardCornerRadiusDp": 18,
                "buttonCornerRadiusDp": 14,
                "bubbleCornerRadiusDp": 999,
                "bubbleStrokeWidthDp": 1.5
              }
            }
        """.trimIndent()
        val result = ThemeJsonParser.parseResult(json)
        assertTrue(result.isSuccess)
        val cfg = result.getOrThrow()
        assertEquals("custom_test", cfg.id)
        assertEquals("Тестовая тема", cfg.name)
        assertEquals(ThemeMode.DARK.id, cfg.mode)
        assertEquals("#141416", cfg.colors.background)
        assertEquals("#A8C7FA", cfg.colors.accent)
        assertEquals(18f, cfg.geometry.cardCornerRadiusDp, 0.01f)
    }
}

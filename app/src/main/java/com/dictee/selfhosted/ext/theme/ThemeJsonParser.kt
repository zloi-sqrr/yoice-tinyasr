package com.dictee.selfhosted.ext.theme

import org.json.JSONObject

object ThemeJsonParser {

    fun parseResult(json: String, fallback: ThemeConfig = ThemeRegistry.fallbackDefault): Result<ThemeConfig> {
        return runCatching { parseOrThrow(json, fallback) }
    }

    fun parseOrThrow(json: String, fallback: ThemeConfig = ThemeRegistry.fallbackDefault): ThemeConfig {
        require(json.isNotBlank()) { "JSON темы пустой" }
        val root = JSONObject(json)

        val id = root.optString("id", "").trim()
        require(id.isNotEmpty()) { "Отсутствует обязательное поле id" }

        val name = root.optString("name", "").trim().ifEmpty { id }
        val rawMode = root.optString("mode", fallback.mode).trim().lowercase()
        val mode = if (rawMode == ThemeMode.LIGHT.id) ThemeMode.LIGHT.id else ThemeMode.DARK.id
        val description = root.optString("description", "").trim()

        val baseColors = fallback.colors
        val colorsObj = root.optJSONObject("colors")
        val colors = if (colorsObj != null) {
            ThemeColors(
                background = optColor(colorsObj, "background", baseColors.background),
                surface = optColor(colorsObj, "surface", baseColors.surface),
                surfaceElevated = optColor(colorsObj, "surfaceElevated", baseColors.surfaceElevated),
                stroke = optColor(colorsObj, "stroke", baseColors.stroke),
                textPrimary = optColor(colorsObj, "textPrimary", baseColors.textPrimary),
                textSecondary = optColor(colorsObj, "textSecondary", baseColors.textSecondary),
                accent = optColor(colorsObj, "accent", baseColors.accent),
                onAccent = optColor(colorsObj, "onAccent", baseColors.onAccent),
                bubbleIdleBg = optColor(colorsObj, "bubbleIdleBg", baseColors.bubbleIdleBg),
                bubbleIdleStroke = optColor(colorsObj, "bubbleIdleStroke", baseColors.bubbleIdleStroke),
                bubbleIdleIcon = optColor(colorsObj, "bubbleIdleIcon", baseColors.bubbleIdleIcon),
                bubbleRecordingBg = optColor(colorsObj, "bubbleRecordingBg", baseColors.bubbleRecordingBg),
                bubbleRecordingStroke = optColor(colorsObj, "bubbleRecordingStroke", baseColors.bubbleRecordingStroke),
                bubbleRecordingIcon = optColor(colorsObj, "bubbleRecordingIcon", baseColors.bubbleRecordingIcon),
                bubbleRing = optColor(colorsObj, "bubbleRing", baseColors.bubbleRing),
                actionBg = optColor(colorsObj, "actionBg", baseColors.actionBg),
                actionIcon = optColor(colorsObj, "actionIcon", baseColors.actionIcon),
                divider = optColor(colorsObj, "divider", baseColors.divider)
            )
        } else {
            baseColors
        }

        val baseGeom = fallback.geometry
        val geomObj = root.optJSONObject("geometry")
        val geometry = if (geomObj != null) {
            ThemeGeometry(
                cardCornerRadiusDp = optNonNegativeFloat(geomObj, "cardCornerRadiusDp", baseGeom.cardCornerRadiusDp),
                buttonCornerRadiusDp = optNonNegativeFloat(geomObj, "buttonCornerRadiusDp", baseGeom.buttonCornerRadiusDp),
                bubbleCornerRadiusDp = optNonNegativeFloat(geomObj, "bubbleCornerRadiusDp", baseGeom.bubbleCornerRadiusDp),
                bubbleStrokeWidthDp = optNonNegativeFloat(geomObj, "bubbleStrokeWidthDp", baseGeom.bubbleStrokeWidthDp)
            )
        } else {
            baseGeom
        }

        return ThemeConfig(
            id = id,
            name = name,
            mode = mode,
            description = description,
            colors = colors,
            geometry = geometry
        )
    }

    private fun optColor(obj: JSONObject, key: String, fallback: String): String {
        val raw = if (obj.has(key) && !obj.isNull(key)) obj.optString(key, "") else ""
        return normalizeHexColor(raw) ?: fallback
    }

    private fun optNonNegativeFloat(obj: JSONObject, key: String, fallback: Float): Float {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        val value = obj.optDouble(key, fallback.toDouble()).toFloat()
        return if (value.isFinite() && value >= 0f) value else fallback
    }
}

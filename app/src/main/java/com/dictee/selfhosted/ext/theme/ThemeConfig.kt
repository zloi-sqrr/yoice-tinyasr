package com.dictee.selfhosted.ext.theme

enum class ThemeMode(val id: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromId(id: String?): ThemeMode {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SYSTEM
        }
    }
}

data class ThemeColors(
    val background: String,
    val surface: String,
    val surfaceElevated: String,
    val stroke: String,
    val textPrimary: String,
    val textSecondary: String,
    val accent: String,
    val onAccent: String,
    val bubbleIdleBg: String,
    val bubbleIdleStroke: String,
    val bubbleIdleIcon: String,
    val bubbleRecordingBg: String,
    val bubbleRecordingStroke: String,
    val bubbleRecordingIcon: String,
    val bubbleRing: String,
    val actionBg: String,
    val actionIcon: String,
    val divider: String
)

data class ThemeGeometry(
    val cardCornerRadiusDp: Float = 20f,
    val buttonCornerRadiusDp: Float = 16f,
    val bubbleCornerRadiusDp: Float = 999f,
    val bubbleStrokeWidthDp: Float = 1.2f
)

data class ThemeConfig(
    val id: String,
    val name: String,
    val mode: String,
    val description: String,
    val colors: ThemeColors,
    val geometry: ThemeGeometry = ThemeGeometry()
) {
    val isDark: Boolean
        get() = !mode.equals(ThemeMode.LIGHT.id, ignoreCase = true)
}

/**
 * Pure Kotlin hex color parser returning ARGB Int.
 * Safe in JVM unit tests without depending on android.graphics.Color.parseColor.
 */
fun parseColorHex(hex: String?, fallback: Int): Int {
    if (hex.isNullOrBlank()) return fallback
    val cleaned = hex.trim().removePrefix("#")
    val expanded = when (cleaned.length) {
        3 -> buildString(8) {
            append("FF")
            for (c in cleaned) {
                append(c)
                append(c)
            }
        }
        4 -> buildString(8) {
            for (c in cleaned) {
                append(c)
                append(c)
            }
        }
        6 -> "FF$cleaned"
        8 -> cleaned
        else -> return fallback
    }
    val parsed = expanded.toLongOrNull(16) ?: return fallback
    return parsed.toInt()
}

fun parseColor(hex: String, fallback: Int): Int = parseColorHex(hex, fallback)

fun normalizeHexColor(hex: String?): String? {
    if (hex.isNullOrBlank()) return null
    val cleaned = hex.trim().removePrefix("#")
    val valid = (cleaned.length == 6 || cleaned.length == 8) &&
        cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    return if (valid) "#${cleaned.uppercase()}" else null
}

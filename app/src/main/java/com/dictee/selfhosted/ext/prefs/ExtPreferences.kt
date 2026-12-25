package com.dictee.selfhosted.ext.prefs

import android.content.Context
import android.content.SharedPreferences

class ExtPreferences(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var engineType: String
        get() = prefs.getString(KEY_ENGINE_TYPE, DEFAULT_ENGINE_TYPE) ?: DEFAULT_ENGINE_TYPE
        set(value) = prefs.edit().putString(KEY_ENGINE_TYPE, value).apply()

    var tinyAsrLangs: String
        get() {
            val raw = prefs.getString(KEY_TINYASR_LANGS, DEFAULT_TINYASR_LANGS)
            return com.dictee.selfhosted.ext.asr.TinyAsrRecognizer.sanitizeLangs(raw)
        }
        set(value) {
            val clean = com.dictee.selfhosted.ext.asr.TinyAsrRecognizer.sanitizeLangs(value)
            prefs.edit().putString(KEY_TINYASR_LANGS, clean).apply()
        }

    var tinyAsrBeam: Int
        get() = prefs.getInt(KEY_TINYASR_BEAM, DEFAULT_TINYASR_BEAM)
        set(value) = prefs.edit().putInt(KEY_TINYASR_BEAM, if (value == 1) 1 else 4).apply()

    var tinyAsrThreads: Int
        get() = prefs.getInt(KEY_TINYASR_THREADS, DEFAULT_TINYASR_THREADS)
        set(value) = prefs.edit().putInt(KEY_TINYASR_THREADS, value.coerceAtLeast(0)).apply()

    var bubbleSizeDp: Int
        get() = prefs.getInt(KEY_BUBBLE_SIZE_DP, DEFAULT_BUBBLE_SIZE_DP)
            .coerceIn(MIN_BUBBLE_SIZE_DP, MAX_BUBBLE_SIZE_DP)
        set(value) = prefs.edit()
            .putInt(KEY_BUBBLE_SIZE_DP, value.coerceIn(MIN_BUBBLE_SIZE_DP, MAX_BUBBLE_SIZE_DP))
            .apply()

    var bubbleAlphaPercent: Int
        get() = prefs.getInt(KEY_BUBBLE_ALPHA_PERCENT, DEFAULT_BUBBLE_ALPHA_PERCENT)
            .coerceIn(MIN_BUBBLE_ALPHA_PERCENT, MAX_BUBBLE_ALPHA_PERCENT)
        set(value) = prefs.edit()
            .putInt(KEY_BUBBLE_ALPHA_PERCENT, value.coerceIn(MIN_BUBBLE_ALPHA_PERCENT, MAX_BUBBLE_ALPHA_PERCENT))
            .apply()

    var bubblePositionPreset: String
        get() = prefs.getString(KEY_BUBBLE_POSITION_PRESET, DEFAULT_BUBBLE_POSITION_PRESET)
            ?: DEFAULT_BUBBLE_POSITION_PRESET
        set(value) = prefs.edit().putString(KEY_BUBBLE_POSITION_PRESET, value).apply()

    var bubbleCustomX: Int
        get() = prefs.getInt(KEY_BUBBLE_CUSTOM_X, DEFAULT_CUSTOM_COORD)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_CUSTOM_X, value).apply()

    var bubbleCustomY: Int
        get() = prefs.getInt(KEY_BUBBLE_CUSTOM_Y, DEFAULT_CUSTOM_COORD)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_CUSTOM_Y, value).apply()

    var showOnlyWithKeyboard: Boolean
        get() = prefs.getBoolean(KEY_SHOW_ONLY_WITH_KEYBOARD, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_ONLY_WITH_KEYBOARD, value).apply()

    var onlyGboard: Boolean
        get() = prefs.getBoolean(KEY_ONLY_GBOARD, false)
        set(value) = prefs.edit().putBoolean(KEY_ONLY_GBOARD, value).apply()

    var autoPasteWithoutPreview: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PASTE_WITHOUT_PREVIEW, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PASTE_WITHOUT_PREVIEW, value).apply()

    var smartSpacing: Boolean
        get() = prefs.getBoolean(KEY_SMART_SPACING, true)
        set(value) = prefs.edit().putBoolean(KEY_SMART_SPACING, value).apply()

    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, DEFAULT_THEME_MODE) ?: DEFAULT_THEME_MODE
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value).apply()

    var themeId: String
        get() = prefs.getString(KEY_THEME_ID, DEFAULT_THEME_ID) ?: DEFAULT_THEME_ID
        set(value) = prefs.edit().putString(KEY_THEME_ID, value).apply()

    var customColorsEnabled: Boolean
        get() = prefs.getBoolean(KEY_CUSTOM_COLORS_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_CUSTOM_COLORS_ENABLED, value).apply()

    var customBubbleBg: String
        get() = prefs.getString(KEY_CUSTOM_BUBBLE_BG, DEFAULT_CUSTOM_BUBBLE_BG) ?: DEFAULT_CUSTOM_BUBBLE_BG
        set(value) = prefs.edit().putString(KEY_CUSTOM_BUBBLE_BG, value).apply()

    var customBubbleIcon: String
        get() = prefs.getString(KEY_CUSTOM_BUBBLE_ICON, DEFAULT_CUSTOM_BUBBLE_ICON) ?: DEFAULT_CUSTOM_BUBBLE_ICON
        set(value) = prefs.edit().putString(KEY_CUSTOM_BUBBLE_ICON, value).apply()

    var customAccent: String
        get() = prefs.getString(KEY_CUSTOM_ACCENT, DEFAULT_CUSTOM_ACCENT) ?: DEFAULT_CUSTOM_ACCENT
        set(value) = prefs.edit().putString(KEY_CUSTOM_ACCENT, value).apply()

    var customSurface: String
        get() = prefs.getString(KEY_CUSTOM_SURFACE, DEFAULT_CUSTOM_SURFACE) ?: DEFAULT_CUSTOM_SURFACE
        set(value) = prefs.edit().putString(KEY_CUSTOM_SURFACE, value).apply()

    var shrinkWhenIdle: Boolean
        get() = prefs.getBoolean(KEY_SHRINK_WHEN_IDLE, true)
        set(value) = prefs.edit().putBoolean(KEY_SHRINK_WHEN_IDLE, value).apply()

    fun resetBubblePosition() {
        prefs.edit()
            .putString(KEY_BUBBLE_POSITION_PRESET, DEFAULT_BUBBLE_POSITION_PRESET)
            .putInt(KEY_BUBBLE_CUSTOM_X, DEFAULT_CUSTOM_COORD)
            .putInt(KEY_BUBBLE_CUSTOM_Y, DEFAULT_CUSTOM_COORD)
            .apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        const val PREFS_NAME = "yoice_ext_prefs"

        const val KEY_ENGINE_TYPE = "engine_type"
        const val KEY_TINYASR_LANGS = "tinyasr_langs"
        const val KEY_TINYASR_BEAM = "tinyasr_beam"
        const val KEY_TINYASR_THREADS = "tinyasr_threads"
        const val KEY_BUBBLE_SIZE_DP = "bubble_size_dp"
        const val KEY_BUBBLE_ALPHA_PERCENT = "bubble_alpha_percent"
        const val KEY_BUBBLE_POSITION_PRESET = "bubble_position_preset"
        const val KEY_BUBBLE_CUSTOM_X = "bubble_custom_x"
        const val KEY_BUBBLE_CUSTOM_Y = "bubble_custom_y"
        const val KEY_SHOW_ONLY_WITH_KEYBOARD = "show_only_with_keyboard"
        const val KEY_ONLY_GBOARD = "only_gboard"
        const val KEY_AUTO_PASTE_WITHOUT_PREVIEW = "auto_paste_without_preview"
        const val KEY_SMART_SPACING = "smart_spacing"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_THEME_ID = "theme_id"
        const val KEY_CUSTOM_COLORS_ENABLED = "custom_colors_enabled"
        const val KEY_CUSTOM_BUBBLE_BG = "custom_bubble_bg"
        const val KEY_CUSTOM_BUBBLE_ICON = "custom_bubble_icon"
        const val KEY_CUSTOM_ACCENT = "custom_accent"
        const val KEY_CUSTOM_SURFACE = "custom_surface"
        const val KEY_SHRINK_WHEN_IDLE = "shrink_when_idle"

        const val DEFAULT_ENGINE_TYPE = "tinyasr"
        const val DEFAULT_TINYASR_LANGS = "ru,en"
        const val DEFAULT_TINYASR_BEAM = 4
        const val DEFAULT_TINYASR_THREADS = 0
        const val DEFAULT_BUBBLE_SIZE_DP = 52
        const val MIN_BUBBLE_SIZE_DP = 40
        const val MAX_BUBBLE_SIZE_DP = 72
        const val DEFAULT_BUBBLE_ALPHA_PERCENT = 92
        const val MIN_BUBBLE_ALPHA_PERCENT = 35
        const val MAX_BUBBLE_ALPHA_PERCENT = 100
        const val DEFAULT_BUBBLE_POSITION_PRESET = "right"
        const val DEFAULT_CUSTOM_COORD = -1
        const val DEFAULT_THEME_MODE = "system"
        const val DEFAULT_THEME_ID = "gboard_dark"
        const val DEFAULT_CUSTOM_BUBBLE_BG = "#353538"
        const val DEFAULT_CUSTOM_BUBBLE_ICON = "#E3E3E5"
        const val DEFAULT_CUSTOM_ACCENT = "#A8C7FA"
        const val DEFAULT_CUSTOM_SURFACE = "#1C1C1E"
    }
}

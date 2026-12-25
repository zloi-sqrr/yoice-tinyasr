package com.dictee.selfhosted.ext.theme

import android.content.Context
import com.dictee.selfhosted.ext.prefs.ExtPreferences
import java.io.File

class ThemeRegistry(private val context: Context) {

    private val appContext = context.applicationContext
    private var cachedThemes: Map<String, ThemeConfig>? = null
    private var customThemeIds: Set<String> = emptySet()

    @Synchronized
    fun listThemes(): List<ThemeConfig> {
        val map = ensureLoaded()
        return map.values.sortedWith(
            compareBy<ThemeConfig>(
                { builtInOrder(it.id) },
                { it.name.lowercase() }
            )
        )
    }

    @Synchronized
    fun getThemeById(id: String): ThemeConfig? {
        return ensureLoaded()[id]
    }

    @Synchronized
    fun isCustomTheme(id: String): Boolean {
        ensureLoaded()
        return id in customThemeIds
    }

    @Synchronized
    fun reload() {
        cachedThemes = null
        customThemeIds = emptySet()
    }

    fun resolveActiveTheme(prefs: ExtPreferences, isSystemDark: Boolean): ThemeConfig {
        val mode = ThemeMode.fromId(prefs.themeMode)
        val wantDark = when (mode) {
            ThemeMode.SYSTEM -> isSystemDark
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
        }

        val selected = getThemeById(prefs.themeId)
        val baseTheme = when {
            selected != null && selected.isDark == wantDark -> selected
            selected?.id == ID_GBOARD_DARK && !wantDark ->
                getThemeById(ID_GBOARD_LIGHT) ?: firstThemeMatchingPolarity(false)
            selected?.id == ID_GBOARD_LIGHT && wantDark ->
                getThemeById(ID_GBOARD_DARK) ?: firstThemeMatchingPolarity(true)
            else -> firstThemeMatchingPolarity(wantDark)
        }

        return applyCustomOverrides(baseTheme, prefs)
    }

    fun saveCustomThemeJson(json: String): Result<ThemeConfig> {
        val parsedResult = ThemeJsonParser.parseResult(json)
        val theme = parsedResult.getOrElse { return Result.failure(it) }

        val safeId = theme.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        if (safeId.isBlank()) {
            return Result.failure(IllegalArgumentException("Недопустимый идентификатор темы"))
        }

        return runCatching {
            val dir = customThemesDir()
            if (!dir.exists() && !dir.mkdirs()) {
                throw IllegalStateException("Не удалось создать папку тем")
            }
            val normalizedTheme = if (theme.id == safeId) theme else theme.copy(id = safeId)
            val target = File(dir, "$safeId.json")
            target.writeText(json, Charsets.UTF_8)
            reload()
            normalizedTheme
        }
    }

    private fun firstThemeMatchingPolarity(wantDark: Boolean): ThemeConfig {
        val themes = listThemes()
        return themes.firstOrNull { it.isDark == wantDark } ?: fallbackDefault
    }

    private fun applyCustomOverrides(theme: ThemeConfig, prefs: ExtPreferences): ThemeConfig {
        if (!prefs.customColorsEnabled) return theme

        val colors = theme.colors
        val bubbleBg = normalizeHexColor(prefs.customBubbleBg) ?: colors.bubbleIdleBg
        val bubbleIcon = normalizeHexColor(prefs.customBubbleIcon) ?: colors.bubbleIdleIcon
        val accent = normalizeHexColor(prefs.customAccent) ?: colors.accent
        val surface = normalizeHexColor(prefs.customSurface) ?: colors.surface

        return theme.copy(
            colors = colors.copy(
                bubbleIdleBg = bubbleBg,
                bubbleIdleIcon = bubbleIcon,
                accent = accent,
                surface = surface
            )
        )
    }

    @Synchronized
    private fun ensureLoaded(): Map<String, ThemeConfig> {
        cachedThemes?.let { return it }

        val loaded = LinkedHashMap<String, ThemeConfig>()
        val customIds = LinkedHashSet<String>()

        // 1. Load bundled themes from assets/themes/
        runCatching {
            val files = appContext.assets.list(ASSET_THEMES_DIR).orEmpty()
                .filter { it.endsWith(".json", ignoreCase = true) }
                .sorted()
            for (fileName in files) {
                runCatching {
                    val json = appContext.assets.open("$ASSET_THEMES_DIR/$fileName")
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                    val theme = ThemeJsonParser.parseOrThrow(json)
                    loaded[theme.id] = theme
                }
            }
        }

        // 2. Load/override custom themes from filesDir/themes/
        val customDir = customThemesDir()
        if (customDir.exists() && customDir.isDirectory) {
            val files = customDir.listFiles { file ->
                file.isFile && file.name.endsWith(".json", ignoreCase = true)
            }.orEmpty().sortedBy { it.name }

            for (file in files) {
                runCatching {
                    val json = file.readText(Charsets.UTF_8)
                    val theme = ThemeJsonParser.parseOrThrow(json)
                    loaded[theme.id] = theme
                    customIds.add(theme.id)
                }
            }
        }

        if (loaded.isEmpty()) {
            loaded[fallbackDefault.id] = fallbackDefault
        }

        cachedThemes = loaded
        customThemeIds = customIds
        return loaded
    }

    private fun customThemesDir(): File = File(appContext.filesDir, CUSTOM_THEMES_DIR)

    private fun builtInOrder(id: String): Int {
        return when (id) {
            ID_GBOARD_DARK -> 0
            ID_GBOARD_LIGHT -> 1
            "amoled_mono" -> 2
            "graphite_minimal" -> 3
            else -> 10
        }
    }

    companion object {
        const val ASSET_THEMES_DIR = "themes"
        const val CUSTOM_THEMES_DIR = "themes"
        const val ID_GBOARD_DARK = "gboard_dark"
        const val ID_GBOARD_LIGHT = "gboard_light"

        val fallbackDefault: ThemeConfig = ThemeConfig(
            id = ID_GBOARD_DARK,
            name = "Gboard Тёмная",
            mode = ThemeMode.DARK.id,
            description = "Минималистичная тёмно-серая тема в стиле Gboard",
            colors = ThemeColors(
                background = "#141416",
                surface = "#1C1C1E",
                surfaceElevated = "#262629",
                stroke = "#2C2C2E",
                textPrimary = "#E3E3E5",
                textSecondary = "#9E9EA3",
                accent = "#A8C7FA",
                onAccent = "#0B1E38",
                bubbleIdleBg = "#353538",
                bubbleIdleStroke = "#4A4A4E",
                bubbleIdleIcon = "#E3E3E5",
                bubbleRecordingBg = "#3A2A2C",
                bubbleRecordingStroke = "#E57373",
                bubbleRecordingIcon = "#F2F2F4",
                bubbleRing = "#E57373",
                actionBg = "#2C2C2E",
                actionIcon = "#E3E3E5",
                divider = "#2C2C2E"
            ),
            geometry = ThemeGeometry(
                cardCornerRadiusDp = 20f,
                buttonCornerRadiusDp = 16f,
                bubbleCornerRadiusDp = 999f,
                bubbleStrokeWidthDp = 1.2f
            )
        )
    }
}

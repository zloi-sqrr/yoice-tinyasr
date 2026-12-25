package com.dictee.selfhosted

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dictee.selfhosted.asr.ModelManager
import com.dictee.selfhosted.ext.asr.AsrEngineType
import com.dictee.selfhosted.ext.asr.TinyAsrModelManager
import com.dictee.selfhosted.ext.prefs.ExtPreferences
import com.dictee.selfhosted.ext.theme.ThemeConfig
import com.dictee.selfhosted.ext.theme.ThemeMode
import com.dictee.selfhosted.ext.theme.ThemeUiHelper
import com.dictee.selfhosted.ext.theme.normalizeHexColor
import com.dictee.selfhosted.ext.theme.parseColorHex
import com.dictee.selfhosted.service.DictationAccessibilityService
import com.dictee.selfhosted.service.FloatingBubbleService
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Главный экран приложения Yoice (Главная / Настройки).
 * Весь интерфейс локализован на русском языке и динамически использует активную ThemeConfig.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val ACTION_REFRESH_STYLE = "com.dictee.selfhosted.action.REFRESH_STYLE"
        private const val MIN_THREADS = 0
        private const val MAX_THREADS = 8
        private const val POS_LEFT = "left"
        private const val POS_CENTER = "center"
        private const val POS_RIGHT = "right"
    }

    private lateinit var app: DicteeApp
    private lateinit var prefs: ExtPreferences
    private lateinit var currentTheme: ThemeConfig

    private var suppressUiCallbacks = false
    private var micPromptAttempted = false

    // Навигация и корневые контейнеры
    private lateinit var rootContainer: LinearLayout
    private lateinit var homeContent: View
    private lateinit var settingsContent: View
    private lateinit var bottomNavDivider: View
    private lateinit var bottomNav: BottomNavigationView

    // Главная
    private lateinit var homeLogoIcon: ImageView
    private lateinit var homeLogoTitle: TextView
    private lateinit var cardWordStats: LinearLayout
    private lateinit var wordCountBig: TextView
    private lateinit var dictationCountSmall: TextView
    private lateinit var homeHistoryHeader: TextView
    private lateinit var btnClearHistory: TextView
    private lateinit var historyContainer: LinearLayout

    // Заголовок настроек и карточки
    private lateinit var settingsTitle: TextView
    private lateinit var cardEngine: LinearLayout
    private lateinit var cardModels: LinearLayout
    private lateinit var subcardTinyAsrModel: LinearLayout
    private lateinit var subcardParakeetModel: LinearLayout
    private lateinit var cardBubble: LinearLayout
    private lateinit var cardAppearance: LinearLayout
    private lateinit var cardPermissions: LinearLayout

    // Секция движка ASR
    private lateinit var titleEngine: TextView
    private lateinit var rgEngine: RadioGroup
    private lateinit var rbEngineTinyAsr: RadioButton
    private lateinit var rbEngineParakeet: RadioButton
    private lateinit var tinyAsrOptionsContainer: LinearLayout
    private lateinit var dividerEngine: View
    private lateinit var labelTinyAsrLang: TextView
    private lateinit var rgTinyAsrLang: RadioGroup
    private lateinit var rbLangRu: RadioButton
    private lateinit var rbLangRuEn: RadioButton
    private lateinit var rbLangEn: RadioButton
    private lateinit var labelTinyAsrBeam: TextView
    private lateinit var rgTinyAsrBeam: RadioGroup
    private lateinit var rbBeam4: RadioButton
    private lateinit var rbBeam1: RadioButton
    private lateinit var labelTinyAsrThreads: TextView
    private lateinit var seekTinyAsrThreads: SeekBar

    // Секция моделей
    private lateinit var titleModels: TextView
    private lateinit var titleTinyAsrModel: TextView
    private lateinit var tinyAsrStatusText: TextView
    private lateinit var tinyAsrProgress: ProgressBar
    private lateinit var btnTinyAsrDownload: TextView
    private lateinit var btnTinyAsrImport: TextView
    private lateinit var btnTinyAsrDelete: TextView
    private lateinit var titleParakeetModel: TextView
    private lateinit var parakeetStatusText: TextView
    private lateinit var parakeetProgress: ProgressBar
    private lateinit var btnParakeetDownload: TextView
    private lateinit var btnParakeetImport: TextView

    // Секция плавающей кнопки
    private lateinit var titleBubble: TextView
    private lateinit var bubblePreviewContainer: FrameLayout
    private lateinit var bubblePreviewCircle: FrameLayout
    private lateinit var bubblePreviewIcon: ImageView
    private lateinit var labelBubbleSize: TextView
    private lateinit var seekBubbleSize: SeekBar
    private lateinit var labelBubbleAlpha: TextView
    private lateinit var seekBubbleAlpha: SeekBar
    private lateinit var labelBubblePosition: TextView
    private lateinit var rgBubblePosition: RadioGroup
    private lateinit var rbPosLeft: RadioButton
    private lateinit var rbPosCenter: RadioButton
    private lateinit var rbPosRight: RadioButton
    private lateinit var btnResetPosition: TextView
    private lateinit var dividerBubble: View
    private lateinit var switchOnlyKeyboard: SwitchCompat
    private lateinit var switchOnlyGboard: SwitchCompat
    private lateinit var switchAutoPaste: SwitchCompat
    private lateinit var switchSmartSpacing: SwitchCompat
    private lateinit var switchShrinkIdle: SwitchCompat

    // Секция тем
    private lateinit var titleAppearance: TextView
    private lateinit var labelThemeMode: TextView
    private lateinit var rgThemeMode: RadioGroup
    private lateinit var rbModeSystem: RadioButton
    private lateinit var rbModeDark: RadioButton
    private lateinit var rbModeLight: RadioButton
    private lateinit var labelSkin: TextView
    private lateinit var rgThemeSkins: RadioGroup
    private val skinRadioButtons = mutableListOf<Pair<String, RadioButton>>()
    private lateinit var dividerAppearance: View
    private lateinit var switchCustomColors: SwitchCompat
    private lateinit var customColorsContainer: LinearLayout
    private lateinit var labelColorBubbleBg: TextView
    private lateinit var inputColorBubbleBg: EditText
    private lateinit var labelColorBubbleIcon: TextView
    private lateinit var inputColorBubbleIcon: EditText
    private lateinit var labelColorAccent: TextView
    private lateinit var inputColorAccent: EditText
    private lateinit var labelColorSurface: TextView
    private lateinit var inputColorSurface: EditText
    private lateinit var btnApplyColors: TextView
    private lateinit var btnImportTheme: TextView
    private lateinit var themesHint: TextView

    // Секция разрешений
    private lateinit var titlePermissions: TextView
    private lateinit var hyperosHint: TextView
    private lateinit var rowPermMic: LinearLayout
    private lateinit var labelPermMic: TextView
    private lateinit var badgePermMic: TextView
    private lateinit var rowPermOverlay: LinearLayout
    private lateinit var labelPermOverlay: TextView
    private lateinit var badgePermOverlay: TextView
    private lateinit var rowPermAccessibility: LinearLayout
    private lateinit var labelPermAccessibility: TextView
    private lateinit var badgePermAccessibility: TextView
    private lateinit var rowPermBattery: LinearLayout
    private lateinit var labelPermBattery: TextView
    private lateinit var badgePermBattery: TextView
    private lateinit var rowPermAppInfo: LinearLayout
    private lateinit var labelPermAppInfo: TextView
    private lateinit var badgePermAppInfo: TextView

    // Лаунчеры разрешений и SAF
    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val status = getString(if (granted) R.string.perm_status_ok else R.string.perm_status_needed)
        Toast.makeText(
            this,
            "${getString(R.string.btn_perm_mic)}: $status",
            Toast.LENGTH_SHORT
        ).show()
        refreshPermissionBadges()
    }

    private val tinyAsrImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                app.releaseActiveEngine()
                app.tinyAsrModelManager.importFromFolder(uri)
            }
        }
    }

    private val parakeetImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                app.releaseActiveEngine()
                app.modelManager.importFromFolder(uri)
            }
        }
    }

    private val themeImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importThemeFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        app = application as DicteeApp
        prefs = app.extPrefs
        currentTheme = app.themeRegistry.resolveActiveTheme(prefs, ThemeUiHelper.isSystemDark(this))

        bindViews()
        setupBottomNavigation()
        setupEngineControls()
        setupModelControls()
        setupBubbleControls()
        setupAppearanceControls()
        setupPermissionControls()

        syncControlsFromPrefs()
        rebuildSkinSelector()
        applyTheme()
        observeModelStates()

        if (!isMicGranted() && !micPromptAttempted) {
            micPromptAttempted = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        startBubbleServiceIfPermitted()
    }

    override fun onResume() {
        super.onResume()
        app.tinyAsrModelManager.checkModelStatus()
        app.modelManager.checkModelStatus()
        currentTheme = app.themeRegistry.resolveActiveTheme(prefs, ThemeUiHelper.isSystemDark(this))
        applyTheme()
        refreshHistory()
        refreshPermissionBadges()
        startBubbleServiceIfPermitted()
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.root_container)
        homeContent = findViewById(R.id.home_content)
        settingsContent = findViewById(R.id.settings_content)
        bottomNavDivider = findViewById(R.id.bottom_nav_divider)
        bottomNav = findViewById(R.id.bottom_nav)

        homeLogoIcon = findViewById(R.id.home_logo_icon)
        homeLogoTitle = findViewById(R.id.home_logo_title)
        cardWordStats = findViewById(R.id.card_word_stats)
        wordCountBig = findViewById(R.id.word_count_big)
        dictationCountSmall = findViewById(R.id.dictation_count_small)
        homeHistoryHeader = findViewById(R.id.home_history_header)
        btnClearHistory = findViewById(R.id.btn_clear_history)
        historyContainer = findViewById(R.id.history_container)

        settingsTitle = findViewById(R.id.settings_title)
        cardEngine = findViewById(R.id.card_engine)
        cardModels = findViewById(R.id.card_models)
        subcardTinyAsrModel = findViewById(R.id.subcard_tinyasr_model)
        subcardParakeetModel = findViewById(R.id.subcard_parakeet_model)
        cardBubble = findViewById(R.id.card_bubble)
        cardAppearance = findViewById(R.id.card_appearance)
        cardPermissions = findViewById(R.id.card_permissions)

        titleEngine = findViewById(R.id.title_engine)
        rgEngine = findViewById(R.id.rg_engine)
        rbEngineTinyAsr = findViewById(R.id.rb_engine_tinyasr)
        rbEngineParakeet = findViewById(R.id.rb_engine_parakeet)
        tinyAsrOptionsContainer = findViewById(R.id.tinyasr_options_container)
        dividerEngine = findViewById(R.id.divider_engine)
        labelTinyAsrLang = findViewById(R.id.label_tinyasr_lang)
        rgTinyAsrLang = findViewById(R.id.rg_tinyasr_lang)
        rbLangRu = findViewById(R.id.rb_lang_ru)
        rbLangRuEn = findViewById(R.id.rb_lang_ru_en)
        rbLangEn = findViewById(R.id.rb_lang_en)
        labelTinyAsrBeam = findViewById(R.id.label_tinyasr_beam)
        rgTinyAsrBeam = findViewById(R.id.rg_tinyasr_beam)
        rbBeam4 = findViewById(R.id.rb_beam_4)
        rbBeam1 = findViewById(R.id.rb_beam_1)
        labelTinyAsrThreads = findViewById(R.id.label_tinyasr_threads)
        seekTinyAsrThreads = findViewById(R.id.seek_tinyasr_threads)

        titleModels = findViewById(R.id.title_models)
        titleTinyAsrModel = findViewById(R.id.title_tinyasr_model)
        tinyAsrStatusText = findViewById(R.id.tinyasr_status_text)
        tinyAsrProgress = findViewById(R.id.tinyasr_progress)
        btnTinyAsrDownload = findViewById(R.id.btn_tinyasr_download)
        btnTinyAsrImport = findViewById(R.id.btn_tinyasr_import)
        btnTinyAsrDelete = findViewById(R.id.btn_tinyasr_delete)
        titleParakeetModel = findViewById(R.id.title_parakeet_model)
        parakeetStatusText = findViewById(R.id.parakeet_status_text)
        parakeetProgress = findViewById(R.id.parakeet_progress)
        btnParakeetDownload = findViewById(R.id.btn_parakeet_download)
        btnParakeetImport = findViewById(R.id.btn_parakeet_import)

        titleBubble = findViewById(R.id.title_bubble)
        bubblePreviewContainer = findViewById(R.id.bubble_preview_container)
        bubblePreviewCircle = findViewById(R.id.bubble_preview_circle)
        bubblePreviewIcon = findViewById(R.id.bubble_preview_icon)
        labelBubbleSize = findViewById(R.id.label_bubble_size)
        seekBubbleSize = findViewById(R.id.seek_bubble_size)
        labelBubbleAlpha = findViewById(R.id.label_bubble_alpha)
        seekBubbleAlpha = findViewById(R.id.seek_bubble_alpha)
        labelBubblePosition = findViewById(R.id.label_bubble_position)
        rgBubblePosition = findViewById(R.id.rg_bubble_position)
        rbPosLeft = findViewById(R.id.rb_pos_left)
        rbPosCenter = findViewById(R.id.rb_pos_center)
        rbPosRight = findViewById(R.id.rb_pos_right)
        btnResetPosition = findViewById(R.id.btn_reset_position)
        dividerBubble = findViewById(R.id.divider_bubble)
        switchOnlyKeyboard = findViewById(R.id.switch_only_keyboard)
        switchOnlyGboard = findViewById(R.id.switch_only_gboard)
        switchAutoPaste = findViewById(R.id.switch_auto_paste)
        switchSmartSpacing = findViewById(R.id.switch_smart_spacing)
        switchShrinkIdle = findViewById(R.id.switch_shrink_idle)

        titleAppearance = findViewById(R.id.title_appearance)
        labelThemeMode = findViewById(R.id.label_theme_mode)
        rgThemeMode = findViewById(R.id.rg_theme_mode)
        rbModeSystem = findViewById(R.id.rb_mode_system)
        rbModeDark = findViewById(R.id.rb_mode_dark)
        rbModeLight = findViewById(R.id.rb_mode_light)
        labelSkin = findViewById(R.id.label_skin)
        rgThemeSkins = findViewById(R.id.rg_theme_skins)
        dividerAppearance = findViewById(R.id.divider_appearance)
        switchCustomColors = findViewById(R.id.switch_custom_colors)
        customColorsContainer = findViewById(R.id.custom_colors_container)
        labelColorBubbleBg = findViewById(R.id.label_color_bubble_bg)
        inputColorBubbleBg = findViewById(R.id.input_color_bubble_bg)
        labelColorBubbleIcon = findViewById(R.id.label_color_bubble_icon)
        inputColorBubbleIcon = findViewById(R.id.input_color_bubble_icon)
        labelColorAccent = findViewById(R.id.label_color_accent)
        inputColorAccent = findViewById(R.id.input_color_accent)
        labelColorSurface = findViewById(R.id.label_color_surface)
        inputColorSurface = findViewById(R.id.input_color_surface)
        btnApplyColors = findViewById(R.id.btn_apply_colors)
        btnImportTheme = findViewById(R.id.btn_import_theme)
        themesHint = findViewById(R.id.themes_hint)

        titlePermissions = findViewById(R.id.title_permissions)
        hyperosHint = findViewById(R.id.hyperos_hint)
        rowPermMic = findViewById(R.id.row_perm_mic)
        labelPermMic = findViewById(R.id.label_perm_mic)
        badgePermMic = findViewById(R.id.badge_perm_mic)
        rowPermOverlay = findViewById(R.id.row_perm_overlay)
        labelPermOverlay = findViewById(R.id.label_perm_overlay)
        badgePermOverlay = findViewById(R.id.badge_perm_overlay)
        rowPermAccessibility = findViewById(R.id.row_perm_accessibility)
        labelPermAccessibility = findViewById(R.id.label_perm_accessibility)
        badgePermAccessibility = findViewById(R.id.badge_perm_accessibility)
        rowPermBattery = findViewById(R.id.row_perm_battery)
        labelPermBattery = findViewById(R.id.label_perm_battery)
        badgePermBattery = findViewById(R.id.badge_perm_battery)
        rowPermAppInfo = findViewById(R.id.row_perm_app_info)
        labelPermAppInfo = findViewById(R.id.label_perm_app_info)
        badgePermAppInfo = findViewById(R.id.badge_perm_app_info)

        btnClearHistory.setOnClickListener { confirmClearHistory() }
    }

    private fun setupBottomNavigation() {
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> {
                    homeContent.visibility = View.VISIBLE
                    settingsContent.visibility = View.GONE
                    true
                }
                R.id.nav_settings -> {
                    homeContent.visibility = View.GONE
                    settingsContent.visibility = View.VISIBLE
                    refreshPermissionBadges()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupEngineControls() {
        rgEngine.setOnCheckedChangeListener { _, checkedId ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            val newEngine = when (checkedId) {
                R.id.rb_engine_parakeet -> AsrEngineType.PARAKEET
                else -> AsrEngineType.TINYASR
            }
            if (prefs.engineType != newEngine.id) {
                prefs.engineType = newEngine.id
                app.releaseActiveEngine()
            }
            tinyAsrOptionsContainer.visibility =
                if (newEngine == AsrEngineType.TINYASR) View.VISIBLE else View.GONE
        }

        rgTinyAsrLang.setOnCheckedChangeListener { _, checkedId ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            val lang = when (checkedId) {
                R.id.rb_lang_ru_en -> "ru,en"
                R.id.rb_lang_en -> "en"
                else -> "ru"
            }
            if (prefs.tinyAsrLangs != lang) {
                prefs.tinyAsrLangs = lang
                app.releaseActiveEngine()
            }
        }

        rgTinyAsrBeam.setOnCheckedChangeListener { _, checkedId ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            val beam = if (checkedId == R.id.rb_beam_1) 1 else 4
            if (prefs.tinyAsrBeam != beam) {
                prefs.tinyAsrBeam = beam
                app.releaseActiveEngine()
            }
        }

        seekTinyAsrThreads.max = MAX_THREADS - MIN_THREADS
        seekTinyAsrThreads.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val threads = progress.coerceIn(MIN_THREADS, MAX_THREADS)
                updateThreadsLabel(threads)
                if (fromUser && !suppressUiCallbacks) {
                    prefs.tinyAsrThreads = threads
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!suppressUiCallbacks) {
                    app.releaseActiveEngine()
                }
            }
        })
    }

    private fun setupModelControls() {
        btnTinyAsrDownload.setOnClickListener {
            lifecycleScope.launch {
                app.releaseActiveEngine()
                app.tinyAsrModelManager.downloadModel()
            }
        }

        btnTinyAsrImport.setOnClickListener {
            tinyAsrImportLauncher.launch(null)
        }

        btnTinyAsrDelete.setOnClickListener {
            if (!app.tinyAsrModelManager.isModelReady()) {
                app.tinyAsrModelManager.deleteModel()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.btn_delete_model)
                .setMessage(R.string.model_tinyasr_title)
                .setPositiveButton(R.string.home_delete) { _, _ ->
                    app.releaseActiveEngine()
                    app.tinyAsrModelManager.deleteModel()
                    Toast.makeText(this, R.string.model_deleted, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        btnParakeetDownload.setOnClickListener {
            if (app.modelManager.isModelReady()) {
                AlertDialog.Builder(this)
                    .setTitle(R.string.btn_redownload)
                    .setMessage(R.string.model_parakeet_title)
                    .setPositiveButton(R.string.btn_redownload) { _, _ ->
                        lifecycleScope.launch {
                            app.releaseActiveEngine()
                            app.modelManager.deleteModel()
                            app.modelManager.downloadModel()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                lifecycleScope.launch {
                    app.modelManager.downloadModel()
                }
            }
        }

        btnParakeetImport.setOnClickListener {
            if (app.modelManager.isModelReady()) {
                AlertDialog.Builder(this)
                    .setTitle(R.string.btn_import_folder)
                    .setMessage(R.string.model_parakeet_title)
                    .setPositiveButton(R.string.btn_import_folder) { _, _ ->
                        lifecycleScope.launch {
                            app.releaseActiveEngine()
                            app.modelManager.deleteModel()
                            parakeetImportLauncher.launch(null)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                parakeetImportLauncher.launch(null)
            }
        }
    }

    private fun setupBubbleControls() {
        seekBubbleSize.max = ExtPreferences.MAX_BUBBLE_SIZE_DP - ExtPreferences.MIN_BUBBLE_SIZE_DP
        seekBubbleSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sizeDp = ExtPreferences.MIN_BUBBLE_SIZE_DP + progress
                labelBubbleSize.text = getString(R.string.label_bubble_size, sizeDp)
                if (fromUser && !suppressUiCallbacks) {
                    prefs.bubbleSizeDp = sizeDp
                    updateBubblePreview()
                    notifyBubbleStyleChanged()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        seekBubbleAlpha.max = ExtPreferences.MAX_BUBBLE_ALPHA_PERCENT - ExtPreferences.MIN_BUBBLE_ALPHA_PERCENT
        seekBubbleAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val alphaPct = ExtPreferences.MIN_BUBBLE_ALPHA_PERCENT + progress
                labelBubbleAlpha.text = getString(R.string.label_bubble_alpha, alphaPct)
                if (fromUser && !suppressUiCallbacks) {
                    prefs.bubbleAlphaPercent = alphaPct
                    updateBubblePreview()
                    notifyBubbleStyleChanged()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        rgBubblePosition.setOnCheckedChangeListener { _, checkedId ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            val preset = when (checkedId) {
                R.id.rb_pos_left -> POS_LEFT
                R.id.rb_pos_center -> POS_CENTER
                else -> POS_RIGHT
            }
            prefs.bubblePositionPreset = preset
            prefs.bubbleCustomX = ExtPreferences.DEFAULT_CUSTOM_COORD
            prefs.bubbleCustomY = ExtPreferences.DEFAULT_CUSTOM_COORD
            notifyBubbleStyleChanged()
        }

        btnResetPosition.setOnClickListener {
            prefs.resetBubblePosition()
            suppressUiCallbacks = true
            when (prefs.bubblePositionPreset) {
                POS_LEFT -> rbPosLeft.isChecked = true
                POS_CENTER -> rbPosCenter.isChecked = true
                else -> rbPosRight.isChecked = true
            }
            suppressUiCallbacks = false
            notifyBubbleStyleChanged()
            Toast.makeText(this, R.string.btn_reset_position, Toast.LENGTH_SHORT).show()
        }

        switchOnlyKeyboard.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            prefs.showOnlyWithKeyboard = isChecked
            notifyBubbleStyleChanged()
        }

        switchOnlyGboard.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            prefs.onlyGboard = isChecked
            notifyBubbleStyleChanged()
        }

        switchAutoPaste.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            prefs.autoPasteWithoutPreview = isChecked
            notifyBubbleStyleChanged()
        }

        switchSmartSpacing.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            prefs.smartSpacing = isChecked
            notifyBubbleStyleChanged()
        }

        switchShrinkIdle.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            prefs.shrinkWhenIdle = isChecked
            notifyBubbleStyleChanged()
        }
    }

    private fun setupAppearanceControls() {
        rgThemeMode.setOnCheckedChangeListener { _, checkedId ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            val mode = when (checkedId) {
                R.id.rb_mode_dark -> ThemeMode.DARK
                R.id.rb_mode_light -> ThemeMode.LIGHT
                else -> ThemeMode.SYSTEM
            }
            prefs.themeMode = mode.id
            applyTheme()
            notifyBubbleStyleChanged()
        }

        rgThemeSkins.setOnCheckedChangeListener { group, checkedId ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            val selectedButton = group.findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
            val themeId = selectedButton.tag as? String ?: return@setOnCheckedChangeListener
            prefs.themeId = themeId
            // Автоматически согласуем полярность режима при явном выборе скина.
            val theme = app.themeRegistry.getThemeById(themeId)
            if (theme != null) {
                val targetMode = if (theme.isDark) ThemeMode.DARK else ThemeMode.LIGHT
                if (ThemeMode.fromId(prefs.themeMode) != ThemeMode.SYSTEM) {
                    prefs.themeMode = targetMode.id
                    suppressUiCallbacks = true
                    if (theme.isDark) rbModeDark.isChecked = true else rbModeLight.isChecked = true
                    suppressUiCallbacks = false
                }
            }
            applyTheme()
            notifyBubbleStyleChanged()
        }

        switchCustomColors.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            prefs.customColorsEnabled = isChecked
            customColorsContainer.visibility = if (isChecked) View.VISIBLE else View.GONE
            applyTheme()
            notifyBubbleStyleChanged()
        }

        btnApplyColors.setOnClickListener {
            val bubbleBg = validateHexField(inputColorBubbleBg) ?: return@setOnClickListener
            val bubbleIcon = validateHexField(inputColorBubbleIcon) ?: return@setOnClickListener
            val accent = validateHexField(inputColorAccent) ?: return@setOnClickListener
            val surface = validateHexField(inputColorSurface) ?: return@setOnClickListener

            prefs.customBubbleBg = bubbleBg
            prefs.customBubbleIcon = bubbleIcon
            prefs.customAccent = accent
            prefs.customSurface = surface
            prefs.customColorsEnabled = true

            suppressUiCallbacks = true
            switchCustomColors.isChecked = true
            customColorsContainer.visibility = View.VISIBLE
            inputColorBubbleBg.setText(bubbleBg)
            inputColorBubbleIcon.setText(bubbleIcon)
            inputColorAccent.setText(accent)
            inputColorSurface.setText(surface)
            suppressUiCallbacks = false

            applyTheme()
            notifyBubbleStyleChanged()
            Toast.makeText(this, R.string.msg_colors_applied, Toast.LENGTH_SHORT).show()
        }

        btnImportTheme.setOnClickListener {
            themeImportLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
    }

    private fun setupPermissionControls() {
        rowPermMic.setOnClickListener {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        rowPermOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            safeStartActivity(intent)
        }

        rowPermAccessibility.setOnClickListener {
            safeStartActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        rowPermBattery.setOnClickListener {
            val requestIntent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            if (!safeStartActivitySilent(requestIntent)) {
                safeStartActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        rowPermAppInfo.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            safeStartActivity(intent)
        }
    }

    private fun syncControlsFromPrefs() {
        suppressUiCallbacks = true

        // Движок
        val engine = AsrEngineType.fromId(prefs.engineType)
        if (engine == AsrEngineType.PARAKEET) {
            rbEngineParakeet.isChecked = true
        } else {
            rbEngineTinyAsr.isChecked = true
        }
        tinyAsrOptionsContainer.visibility =
            if (engine == AsrEngineType.TINYASR) View.VISIBLE else View.GONE

        when (prefs.tinyAsrLangs) {
            "ru,en" -> rbLangRuEn.isChecked = true
            "en" -> rbLangEn.isChecked = true
            else -> rbLangRu.isChecked = true
        }

        if (prefs.tinyAsrBeam == 1) rbBeam1.isChecked = true else rbBeam4.isChecked = true

        val threads = prefs.tinyAsrThreads.coerceIn(MIN_THREADS, MAX_THREADS)
        seekTinyAsrThreads.progress = threads
        updateThreadsLabel(threads)

        // Плавающая кнопка
        val sizeDp = prefs.bubbleSizeDp
        seekBubbleSize.progress = (sizeDp - ExtPreferences.MIN_BUBBLE_SIZE_DP).coerceAtLeast(0)
        labelBubbleSize.text = getString(R.string.label_bubble_size, sizeDp)

        val alphaPct = prefs.bubbleAlphaPercent
        seekBubbleAlpha.progress = (alphaPct - ExtPreferences.MIN_BUBBLE_ALPHA_PERCENT).coerceAtLeast(0)
        labelBubbleAlpha.text = getString(R.string.label_bubble_alpha, alphaPct)

        when (prefs.bubblePositionPreset) {
            POS_LEFT -> rbPosLeft.isChecked = true
            POS_CENTER -> rbPosCenter.isChecked = true
            else -> rbPosRight.isChecked = true
        }

        switchOnlyKeyboard.isChecked = prefs.showOnlyWithKeyboard
        switchOnlyGboard.isChecked = prefs.onlyGboard
        switchAutoPaste.isChecked = prefs.autoPasteWithoutPreview
        switchSmartSpacing.isChecked = prefs.smartSpacing
        switchShrinkIdle.isChecked = prefs.shrinkWhenIdle

        // Внешний вид
        when (ThemeMode.fromId(prefs.themeMode)) {
            ThemeMode.DARK -> rbModeDark.isChecked = true
            ThemeMode.LIGHT -> rbModeLight.isChecked = true
            ThemeMode.SYSTEM -> rbModeSystem.isChecked = true
        }

        switchCustomColors.isChecked = prefs.customColorsEnabled
        customColorsContainer.visibility = if (prefs.customColorsEnabled) View.VISIBLE else View.GONE
        inputColorBubbleBg.setText(prefs.customBubbleBg)
        inputColorBubbleIcon.setText(prefs.customBubbleIcon)
        inputColorAccent.setText(prefs.customAccent)
        inputColorSurface.setText(prefs.customSurface)

        suppressUiCallbacks = false
    }

    private fun rebuildSkinSelector() {
        suppressUiCallbacks = true
        rgThemeSkins.removeAllViews()
        skinRadioButtons.clear()

        val themes = app.themeRegistry.listThemes()
        val selectedId = prefs.themeId
        var matchedViewId = View.NO_ID
        val padH = ThemeUiHelper.dpToPx(this, 6f)
        val minH = ThemeUiHelper.dpToPx(this, 40f)

        themes.forEach { theme ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                tag = theme.id
                text = theme.name
                textSize = 14f
                minimumHeight = minH
                setPadding(padH, 0, padH, 0)
                layoutParams = RadioGroup.LayoutParams(
                    RadioGroup.LayoutParams.MATCH_PARENT,
                    RadioGroup.LayoutParams.WRAP_CONTENT
                )
            }
            rgThemeSkins.addView(rb)
            skinRadioButtons.add(theme.id to rb)
            if (theme.id == selectedId) {
                matchedViewId = rb.id
            }
        }

        if (matchedViewId != View.NO_ID) {
            rgThemeSkins.check(matchedViewId)
        } else if (skinRadioButtons.isNotEmpty()) {
            rgThemeSkins.check(skinRadioButtons.first().second.id)
        }
        suppressUiCallbacks = false
    }

    private fun observeModelStates() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.tinyAsrModelManager.downloadState.collect { state ->
                        updateTinyAsrUi(state)
                    }
                }
                launch {
                    app.modelManager.downloadState.collect { state ->
                        updateParakeetUi(state)
                    }
                }
            }
        }
    }

    private fun updateTinyAsrUi(state: TinyAsrModelManager.ModelDownloadState) {
        when (state) {
            is TinyAsrModelManager.ModelDownloadState.NotStarted -> {
                tinyAsrStatusText.text = getString(R.string.model_status_not_installed)
                tinyAsrProgress.visibility = View.GONE
                setButtonEnabled(btnTinyAsrDownload, true)
                setButtonEnabled(btnTinyAsrImport, true)
                setButtonEnabled(btnTinyAsrDelete, false)
                btnTinyAsrDownload.text = getString(R.string.btn_download)
            }
            is TinyAsrModelManager.ModelDownloadState.Downloading -> {
                tinyAsrStatusText.text = getString(R.string.model_status_downloading, state.fileName, state.progress)
                tinyAsrProgress.visibility = View.VISIBLE
                tinyAsrProgress.isIndeterminate = false
                tinyAsrProgress.progress = state.progress
                setButtonEnabled(btnTinyAsrDownload, false)
                setButtonEnabled(btnTinyAsrImport, false)
                setButtonEnabled(btnTinyAsrDelete, false)
                btnTinyAsrDownload.text = getString(R.string.btn_downloading)
            }
            is TinyAsrModelManager.ModelDownloadState.Extracting -> {
                tinyAsrStatusText.text = getString(R.string.model_status_extracting, state.fileName)
                tinyAsrProgress.visibility = View.VISIBLE
                tinyAsrProgress.isIndeterminate = true
                setButtonEnabled(btnTinyAsrDownload, false)
                setButtonEnabled(btnTinyAsrImport, false)
                setButtonEnabled(btnTinyAsrDelete, false)
                btnTinyAsrDownload.text = getString(R.string.btn_downloading)
            }
            is TinyAsrModelManager.ModelDownloadState.Copying -> {
                tinyAsrStatusText.text = getString(R.string.model_status_copying, state.progress)
                tinyAsrProgress.visibility = View.VISIBLE
                tinyAsrProgress.isIndeterminate = false
                tinyAsrProgress.progress = state.progress
                setButtonEnabled(btnTinyAsrDownload, false)
                setButtonEnabled(btnTinyAsrImport, false)
                setButtonEnabled(btnTinyAsrDelete, false)
                btnTinyAsrDownload.text = getString(R.string.btn_downloading)
            }
            is TinyAsrModelManager.ModelDownloadState.Ready -> {
                val sizeMb = app.tinyAsrModelManager.getTotalInstalledSizeBytes() / (1024.0 * 1024.0)
                tinyAsrStatusText.text = if (sizeMb > 0.0) {
                    getString(R.string.model_status_ready, sizeMb)
                } else {
                    getString(R.string.model_status_ready_simple)
                }
                tinyAsrProgress.visibility = View.GONE
                setButtonEnabled(btnTinyAsrDownload, true)
                setButtonEnabled(btnTinyAsrImport, true)
                setButtonEnabled(btnTinyAsrDelete, true)
                btnTinyAsrDownload.text = getString(R.string.btn_redownload)
            }
            is TinyAsrModelManager.ModelDownloadState.Error -> {
                tinyAsrStatusText.text = getString(R.string.model_status_error, state.message)
                tinyAsrProgress.visibility = View.GONE
                setButtonEnabled(btnTinyAsrDownload, true)
                setButtonEnabled(btnTinyAsrImport, true)
                setButtonEnabled(btnTinyAsrDelete, app.tinyAsrModelManager.isModelReady())
                btnTinyAsrDownload.text = getString(R.string.btn_download)
            }
        }
    }

    private fun updateParakeetUi(state: ModelManager.DownloadState) {
        when (state) {
            is ModelManager.DownloadState.NotStarted -> {
                parakeetStatusText.text = getString(R.string.model_status_not_installed)
                parakeetProgress.visibility = View.GONE
                setButtonEnabled(btnParakeetDownload, true)
                setButtonEnabled(btnParakeetImport, true)
                btnParakeetDownload.text = getString(R.string.btn_download)
            }
            is ModelManager.DownloadState.Downloading -> {
                parakeetStatusText.text = getString(R.string.model_status_downloading, "Parakeet", state.progress)
                parakeetProgress.visibility = View.VISIBLE
                parakeetProgress.isIndeterminate = false
                parakeetProgress.progress = state.progress
                setButtonEnabled(btnParakeetDownload, false)
                setButtonEnabled(btnParakeetImport, false)
                btnParakeetDownload.text = getString(R.string.btn_downloading)
            }
            is ModelManager.DownloadState.Copying -> {
                parakeetStatusText.text = getString(R.string.model_status_copying, state.progress)
                parakeetProgress.visibility = View.VISIBLE
                parakeetProgress.isIndeterminate = false
                parakeetProgress.progress = state.progress
                setButtonEnabled(btnParakeetDownload, false)
                setButtonEnabled(btnParakeetImport, false)
                btnParakeetDownload.text = getString(R.string.btn_downloading)
            }
            is ModelManager.DownloadState.Extracting -> {
                parakeetStatusText.text = getString(R.string.model_status_extracting, "Parakeet")
                parakeetProgress.visibility = View.VISIBLE
                parakeetProgress.isIndeterminate = true
                setButtonEnabled(btnParakeetDownload, false)
                setButtonEnabled(btnParakeetImport, false)
                btnParakeetDownload.text = getString(R.string.btn_downloading)
            }
            is ModelManager.DownloadState.Ready -> {
                val sizeMb = app.modelManager.getModelSize() / (1024.0 * 1024.0)
                parakeetStatusText.text = if (sizeMb > 0.0) {
                    getString(R.string.model_status_ready, sizeMb)
                } else {
                    getString(R.string.model_status_ready_simple)
                }
                parakeetProgress.visibility = View.GONE
                setButtonEnabled(btnParakeetDownload, true)
                setButtonEnabled(btnParakeetImport, true)
                btnParakeetDownload.text = getString(R.string.btn_redownload)
            }
            is ModelManager.DownloadState.Error -> {
                val msg = state.details?.takeIf { it.isNotBlank() } ?: state.type.name
                parakeetStatusText.text = getString(R.string.model_status_error, msg)
                parakeetProgress.visibility = View.GONE
                setButtonEnabled(btnParakeetDownload, true)
                setButtonEnabled(btnParakeetImport, true)
                btnParakeetDownload.text = getString(R.string.btn_download)
            }
        }
    }

    private fun refreshHistory() {
        val history = app.historyRepository
        val entries = history.getAll()
        val words = entries.sumOf { it.wordCount }
        val count = entries.size

        wordCountBig.text = resources.getQuantityString(R.plurals.words_count, words, words)
        dictationCountSmall.text = if (count == 0) {
            getString(R.string.home_no_dictations)
        } else {
            resources.getQuantityString(R.plurals.dictations_count, count, count)
        }

        btnClearHistory.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        historyContainer.removeAllViews()

        val theme = currentTheme
        val textPrimary = parseColorHex(theme.colors.textPrimary, Color.WHITE)
        val textSecondary = parseColorHex(theme.colors.textSecondary, Color.GRAY)
        val accent = parseColorHex(theme.colors.accent, Color.BLUE)

        if (entries.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ThemeUiHelper.createCardDrawable(this@MainActivity, theme)
                val pad = ThemeUiHelper.dpToPx(this@MainActivity, 20f)
                setPadding(pad, pad, pad, pad)
                addView(
                    TextView(this@MainActivity).apply {
                        text = getString(R.string.home_history_empty)
                        textSize = 14f
                        setTextColor(textSecondary)
                        setLineSpacing(ThemeUiHelper.dpToPxF(this@MainActivity, 2f), 1f)
                    }
                )
            }
            historyContainer.addView(emptyCard)
            return
        }

        val inflater = LayoutInflater.from(this)
        entries.take(25).forEach { entry ->
            val card = inflater.inflate(R.layout.history_item, historyContainer, false)
            card.background = ThemeUiHelper.createCardDrawable(this, theme)
            card.findViewById<TextView>(R.id.history_item_timestamp).apply {
                text = history.formatTimestamp(entry.timestampMs)
                setTextColor(textSecondary)
            }
            card.findViewById<TextView>(R.id.history_item_text).apply {
                text = entry.text
                setTextColor(textPrimary)
            }
            card.findViewById<Button>(R.id.history_item_copy).apply {
                setTextColor(accent)
                setOnClickListener {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), entry.text))
                    Toast.makeText(this@MainActivity, R.string.home_copied, Toast.LENGTH_SHORT).show()
                }
            }
            card.findViewById<Button>(R.id.history_item_delete).apply {
                setTextColor(textSecondary)
                setOnClickListener {
                    history.delete(entry.timestampMs)
                    refreshHistory()
                }
            }
            historyContainer.addView(card)
        }
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle(R.string.home_clear_history)
            .setMessage(R.string.home_clear_history_confirm)
            .setPositiveButton(R.string.home_delete) { _, _ ->
                app.historyRepository.clear()
                refreshHistory()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyTheme() {
        val theme = app.themeRegistry.resolveActiveTheme(prefs, ThemeUiHelper.isSystemDark(this))
        currentTheme = theme

        val bg = parseColorHex(theme.colors.background, Color.BLACK)
        val surface = parseColorHex(theme.colors.surface, Color.DKGRAY)
        val surfaceElevated = parseColorHex(theme.colors.surfaceElevated, Color.DKGRAY)
        val stroke = parseColorHex(theme.colors.stroke, Color.GRAY)
        val divider = parseColorHex(theme.colors.divider, stroke)
        val textPrimary = parseColorHex(theme.colors.textPrimary, Color.WHITE)
        val textSecondary = parseColorHex(theme.colors.textSecondary, Color.GRAY)
        val accent = parseColorHex(theme.colors.accent, Color.BLUE)
        val rippleColor = ColorUtils.setAlphaComponent(accent, 40)

        // Окно, статус-бар и системная навигация
        window.decorView.setBackgroundColor(bg)
        window.statusBarColor = bg
        window.navigationBarColor = surface
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !theme.isDark
            isAppearanceLightNavigationBars = !theme.isDark
        }
        rootContainer.setBackgroundColor(bg)

        // Нижняя панель навигации
        bottomNavDivider.setBackgroundColor(divider)
        bottomNav.setBackgroundColor(surface)
        val navStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked)
        )
        val navColors = ColorStateList(navStates, intArrayOf(accent, textSecondary))
        bottomNav.itemIconTintList = navColors
        bottomNav.itemTextColor = navColors
        bottomNav.itemRippleColor = ColorStateList.valueOf(rippleColor)

        // Главная вкладка
        ThemeUiHelper.applyIconTint(homeLogoIcon, textPrimary)
        homeLogoTitle.setTextColor(textPrimary)
        cardWordStats.background = ThemeUiHelper.createCardDrawable(this, theme)
        wordCountBig.setTextColor(textPrimary)
        dictationCountSmall.setTextColor(textSecondary)
        homeHistoryHeader.setTextColor(textPrimary)
        applySecondaryButton(btnClearHistory, theme)

        // Карточки настроек
        settingsTitle.setTextColor(textPrimary)
        listOf(cardEngine, cardModels, cardBubble, cardAppearance, cardPermissions).forEach {
            it.background = ThemeUiHelper.createCardDrawable(this, theme)
        }
        listOf(subcardTinyAsrModel, subcardParakeetModel).forEach {
            it.background = ThemeUiHelper.createCardDrawable(this, theme, elevated = true)
        }

        // Разделители
        listOf(dividerEngine, dividerBubble, dividerAppearance).forEach {
            it.setBackgroundColor(divider)
        }

        // Заголовки и текст
        listOf(
            titleEngine, titleModels, titleTinyAsrModel, titleParakeetModel,
            titleBubble, titleAppearance, titlePermissions,
            labelTinyAsrLang, labelTinyAsrBeam, labelTinyAsrThreads,
            labelBubbleSize, labelBubbleAlpha, labelBubblePosition,
            labelThemeMode, labelSkin
        ).forEach { it.setTextColor(textPrimary) }

        listOf(
            tinyAsrStatusText, parakeetStatusText,
            labelColorBubbleBg, labelColorBubbleIcon, labelColorAccent, labelColorSurface,
            themesHint, hyperosHint
        ).forEach { it.setTextColor(textSecondary) }

        // Кнопки
        applyPrimaryButton(btnTinyAsrDownload, theme)
        applySecondaryButton(btnTinyAsrImport, theme)
        applySecondaryButton(btnTinyAsrDelete, theme)
        applyPrimaryButton(btnParakeetDownload, theme)
        applySecondaryButton(btnParakeetImport, theme)
        applySecondaryButton(btnResetPosition, theme)
        applyPrimaryButton(btnApplyColors, theme)
        applySecondaryButton(btnImportTheme, theme)

        // RadioButton & SwitchCompat
        val checkTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(-android.R.attr.state_checked)),
            intArrayOf(accent, textSecondary)
        )
        val allRadios = buildList {
            add(rbEngineTinyAsr)
            add(rbEngineParakeet)
            add(rbLangRu)
            add(rbLangRuEn)
            add(rbLangEn)
            add(rbBeam4)
            add(rbBeam1)
            add(rbPosLeft)
            add(rbPosCenter)
            add(rbPosRight)
            add(rbModeSystem)
            add(rbModeDark)
            add(rbModeLight)
            skinRadioButtons.forEach { add(it.second) }
        }
        allRadios.forEach { rb ->
            rb.setTextColor(textPrimary)
            rb.buttonTintList = checkTint
        }

        val switchThumbTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(-android.R.attr.state_checked)),
            intArrayOf(accent, textSecondary)
        )
        val switchTrackTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(-android.R.attr.state_checked)),
            intArrayOf(ColorUtils.setAlphaComponent(accent, 110), stroke)
        )
        listOf(
            switchOnlyKeyboard, switchOnlyGboard, switchAutoPaste,
            switchSmartSpacing, switchShrinkIdle, switchCustomColors
        ).forEach { sw ->
            sw.setTextColor(textPrimary)
            sw.thumbTintList = switchThumbTint
            sw.trackTintList = switchTrackTint
        }

        // SeekBars и ProgressBars
        listOf(seekTinyAsrThreads, seekBubbleSize, seekBubbleAlpha).forEach { sb ->
            sb.progressTintList = ColorStateList.valueOf(accent)
            sb.thumbTintList = ColorStateList.valueOf(accent)
            sb.progressBackgroundTintList = ColorStateList.valueOf(stroke)
        }
        listOf(tinyAsrProgress, parakeetProgress).forEach { pb ->
            pb.progressTintList = ColorStateList.valueOf(accent)
            pb.indeterminateTintList = ColorStateList.valueOf(accent)
            pb.progressBackgroundTintList = ColorStateList.valueOf(stroke)
        }

        // Поля HEX-цветов
        val inputRadius = ThemeUiHelper.dpToPxF(this, 12f)
        val strokePx = ThemeUiHelper.dpToPx(this, 1f).coerceAtLeast(1)
        listOf(
            inputColorBubbleBg, inputColorBubbleIcon, inputColorAccent, inputColorSurface
        ).forEach { et ->
            et.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = inputRadius
                setColor(surfaceElevated)
                setStroke(strokePx, stroke)
            }
            et.setTextColor(textPrimary)
            et.setHintTextColor(textSecondary)
        }

        // Превью-контейнер плавающей кнопки
        bubblePreviewContainer.background = ThemeUiHelper.createCardDrawable(this, theme, elevated = true)
        updateBubblePreview()

        // Строки разрешений
        val permRowRadius = ThemeUiHelper.dpToPxF(this, theme.geometry.buttonCornerRadiusDp)
        listOf(
            rowPermMic, rowPermOverlay, rowPermAccessibility, rowPermBattery, rowPermAppInfo
        ).forEach { row ->
            val base = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = permRowRadius
                setColor(surfaceElevated)
                setStroke(strokePx, stroke)
            }
            row.background = RippleDrawable(ColorStateList.valueOf(rippleColor), base, base)
        }
        listOf(
            labelPermMic, labelPermOverlay, labelPermAccessibility, labelPermBattery, labelPermAppInfo
        ).forEach { it.setTextColor(textPrimary) }
        badgePermAppInfo.setTextColor(textSecondary)

        // Обновляем зависимые от темы списки
        refreshPermissionBadges()
        refreshHistory()
    }

    private fun updateBubblePreview() {
        val theme = currentTheme
        val sizeDp = prefs.bubbleSizeDp
        val sizePx = ThemeUiHelper.dpToPx(this, sizeDp.toFloat())
        val lp = bubblePreviewCircle.layoutParams
        lp.width = sizePx
        lp.height = sizePx
        bubblePreviewCircle.layoutParams = lp
        bubblePreviewCircle.alpha = (prefs.bubbleAlphaPercent / 100f).coerceIn(0.35f, 1f)
        bubblePreviewCircle.background = ThemeUiHelper.createBubbleDrawable(
            context = this,
            theme = theme,
            isRecording = false
        )

        val iconSizePx = ThemeUiHelper.dpToPx(this, (sizeDp * 0.44f).coerceIn(18f, 30f))
        val iconLp = bubblePreviewIcon.layoutParams
        iconLp.width = iconSizePx
        iconLp.height = iconSizePx
        bubblePreviewIcon.layoutParams = iconLp
        ThemeUiHelper.applyIconTint(
            bubblePreviewIcon,
            parseColorHex(theme.colors.bubbleIdleIcon, Color.WHITE)
        )
    }

    private fun refreshPermissionBadges() {
        applyBadge(badgePermMic, isMicGranted())
        applyBadge(badgePermOverlay, Settings.canDrawOverlays(this))
        applyBadge(badgePermAccessibility, isAccessibilityServiceEnabled())
        applyBadge(badgePermBattery, isIgnoringBatteryOptimizations())
    }

    private fun applyBadge(badge: TextView, granted: Boolean) {
        val theme = currentTheme
        val accent = parseColorHex(theme.colors.accent, Color.BLUE)
        val okBg = ColorUtils.setAlphaComponent(accent, if (theme.isDark) 52 else 36)
        val neededColor = parseColorHex(theme.colors.bubbleRing, Color.RED)
        val neededBg = ColorUtils.setAlphaComponent(neededColor, if (theme.isDark) 52 else 30)

        badge.text = getString(if (granted) R.string.perm_status_ok else R.string.perm_status_needed)
        badge.setTextColor(if (granted) accent else neededColor)
        badge.background = ThemeUiHelper.createPillDrawable(
            context = this,
            bgColor = if (granted) okBg else neededBg
        )
    }

    private fun importThemeFromUri(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val json = contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Пустой файл")
                    app.themeRegistry.saveCustomThemeJson(json).getOrThrow()
                }
            }
            result.onSuccess { imported ->
                prefs.themeId = imported.id
                prefs.themeMode = if (imported.isDark) ThemeMode.DARK.id else ThemeMode.LIGHT.id
                suppressUiCallbacks = true
                if (imported.isDark) rbModeDark.isChecked = true else rbModeLight.isChecked = true
                suppressUiCallbacks = false
                rebuildSkinSelector()
                applyTheme()
                notifyBubbleStyleChanged()
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.msg_theme_imported, imported.name),
                    Toast.LENGTH_SHORT
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.model_status_error, err.message ?: "JSON"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun validateHexField(field: EditText): String? {
        val normalized = normalizeHexColor(field.text?.toString())
        if (normalized == null) {
            field.error = "#RRGGBB"
            field.requestFocus()
            return null
        }
        field.error = null
        return normalized
    }

    private fun updateThreadsLabel(threads: Int) {
        val value = if (threads <= 0) getString(R.string.threads_auto) else threads.toString()
        labelTinyAsrThreads.text = getString(R.string.label_tinyasr_threads, value)
    }

    private fun applyPrimaryButton(button: TextView, theme: ThemeConfig) {
        ThemeUiHelper.applyButtonStyle(button, theme, primary = true)
        val base = button.background
        val ripple = ColorUtils.setAlphaComponent(parseColorHex(theme.colors.onAccent, Color.WHITE), 45)
        button.background = RippleDrawable(ColorStateList.valueOf(ripple), base, base)
        button.alpha = if (button.isEnabled) 1f else 0.5f
    }

    private fun applySecondaryButton(button: TextView, theme: ThemeConfig) {
        ThemeUiHelper.applyButtonStyle(button, theme, primary = false)
        val base = button.background
        val ripple = ColorUtils.setAlphaComponent(parseColorHex(theme.colors.accent, Color.BLUE), 40)
        button.background = RippleDrawable(ColorStateList.valueOf(ripple), base, base)
        button.alpha = if (button.isEnabled) 1f else 0.5f
    }

    private fun setButtonEnabled(button: TextView, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.5f
    }

    private fun isMicGranted(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        if (DictationAccessibilityService.instance != null) return true
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val fullName = "$packageName/${DictationAccessibilityService::class.java.name}"
        val shortName = "$packageName/.service.DictationAccessibilityService"
        return enabled.split(':').any {
            it.equals(fullName, ignoreCase = true) || it.equals(shortName, ignoreCase = true)
        }
    }

    private fun safeStartActivity(intent: Intent) {
        if (!safeStartActivitySilent(intent)) {
            Toast.makeText(this, R.string.msg_open_settings_error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun safeStartActivitySilent(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun notifyBubbleStyleChanged() {
        val service = FloatingBubbleService.instance
        if (service != null) {
            service.refreshStyle()
            return
        }
        if (!Settings.canDrawOverlays(this)) return
        val intent = Intent(this, FloatingBubbleService::class.java).apply {
            action = FloatingBubbleService.ACTION_REFRESH_STYLE
        }
        runCatching { ContextCompat.startForegroundService(this, intent) }
    }

    private fun startBubbleServiceIfPermitted() {
        if (!Settings.canDrawOverlays(this)) return
        val intent = Intent(this, FloatingBubbleService::class.java)
        runCatching { ContextCompat.startForegroundService(this, intent) }
    }
}

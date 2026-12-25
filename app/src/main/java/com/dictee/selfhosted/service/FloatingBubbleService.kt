package com.dictee.selfhosted.service

import android.Manifest
import android.animation.ObjectAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.dictee.selfhosted.DicteeApp
import com.dictee.selfhosted.MainActivity
import com.dictee.selfhosted.R
import com.dictee.selfhosted.ext.prefs.ExtPreferences
import com.dictee.selfhosted.ext.theme.ThemeConfig
import com.dictee.selfhosted.ext.theme.ThemeUiHelper
import com.dictee.selfhosted.ext.theme.parseColorHex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

/**
 * Сервис плавающей кнопки диктовки (глобальный overlay).
 *
 * Поддерживает два жеста:
 * 1. **Короткое нажатие (переключатель)**: клик 1 = старт, клик 2 = стоп + распознавание.
 * 2. **Долгое нажатие (push-to-talk)**: удержание = запись, отпускание = стоп + распознавание.
 *
 * Поведение после распознавания зависит от `extPrefs.autoPasteWithoutPreview`:
 * - `true` (по умолчанию) — текст сразу вставляется в активное поле;
 * - `false` — открывается панель предпросмотра `X | текст | ✓`.
 */
class FloatingBubbleService : Service() {

    companion object {
        const val CHANNEL_ID = "dictee_bubble"
        const val NOTIFICATION_ID = 1
        const val ACTION_SHOW = "com.dictee.selfhosted.action.SHOW"
        const val ACTION_HIDE = "com.dictee.selfhosted.action.HIDE"
        const val ACTION_REFRESH_STYLE = "com.dictee.selfhosted.action.REFRESH_STYLE"

        /** Порог (px) между нажатием и перетаскиванием (обновляется из ViewConfiguration). */
        var CLICK_THRESHOLD = 24f

        /** Максимальная длительность одной диктовки: 5 минут. */
        const val MAX_DICTATION_MS = 5 * 60 * 1000L

        /** Параметры уменьшения кнопки в состоянии покоя. */
        const val SHRINK_DELAY_MS = 2500L
        const val SHRINK_SCALE = 0.62f
        const val SHRINK_ALPHA = 0.55f

        /** Отступ (dp) над клавиатурой / от края экрана. */
        const val KEYBOARD_MARGIN_DP = 16

        @Volatile
        var instance: FloatingBubbleService? = null
            private set
    }

    private enum class UiState { IDLE, RECORDING, TRANSCRIBING, PREVIEW }

    private val app: DicteeApp
        get() = application as DicteeApp

    private lateinit var windowManager: WindowManager

    // Плавающая кнопка
    private var bubbleView: View? = null
    private var bubbleLayoutParams: WindowManager.LayoutParams? = null

    // Панель предпросмотра
    private var previewBarView: View? = null
    private var previewBarLayoutParams: WindowManager.LayoutParams? = null

    @Volatile
    private var currentState = UiState.IDLE

    // Длительность записи
    private var recordingStartTime = 0L

    // Распознавание и анимации
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var transcriptionJob: Job? = null
    private val eqAnimators = mutableListOf<ObjectAnimator>()
    private var ringAnimator: ObjectAnimator? = null

    // Подтверждение копирования при недоступном поле в панели предпросмотра
    private var awaitingCopyConfirmation = false

    // --- Обработка жестов ---
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isDragging = false
    private var longPressTriggered = false
    private var pushToTalkActive = false
    private var stopRetried = false

    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var initialBubbleX = 0
    private var initialBubbleY = 0

    // --- Позиция кнопки ---
    private var userMovedBubble = false
    private var lastBubbleX = 0
    private var lastBubbleY = 0

    // --- Определение клавиатуры (probe-окно как fallback) ---
    private var keyboardProbeView: View? = null
    private var keyboardHeight = 0
    private var lastProbeHeight = 0

    private val durationTicker = object : Runnable {
        override fun run() {
            val elapsed = (SystemClock.elapsedRealtime() - recordingStartTime) / 1000
            val minutes = elapsed / 60
            val seconds = elapsed % 60
            bubbleView?.findViewById<TextView>(R.id.bubble_duration)?.text =
                String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
            bubbleView?.postDelayed(this, 500)
        }
    }

    private val longPressRunnable = Runnable {
        if (currentState == UiState.IDLE && !isDragging && !pushToTalkActive) {
            longPressTriggered = true
            // pushToTalkActive должен быть true ДО startDictation(), чтобы setState(RECORDING)
            // не показывал кнопки отмены/подтверждения в режиме push-to-talk.
            pushToTalkActive = true
            if (!startDictation()) pushToTalkActive = false
        }
    }

    private val maxDurationRunnable = Runnable {
        Toast.makeText(
            this@FloatingBubbleService,
            getString(R.string.msg_max_duration),
            Toast.LENGTH_SHORT
        ).show()
        pushToTalkActive = false
        stopDictationAndTranscribe()
    }

    private var isBubbleShrunk = false
    private val shrinkRunnable = Runnable { shrinkBubble() }

    private fun scheduleShrink() {
        mainHandler.removeCallbacks(shrinkRunnable)
        if (!app.extPrefs.shrinkWhenIdle) return
        mainHandler.postDelayed(shrinkRunnable, SHRINK_DELAY_MS)
    }

    private fun shrinkBubble() {
        if (!app.extPrefs.shrinkWhenIdle || currentState != UiState.IDLE || isBubbleShrunk) return
        val container = bubbleView?.findViewById<View>(R.id.mic_container) ?: return
        isBubbleShrunk = true
        container.animate()
            .scaleX(SHRINK_SCALE)
            .scaleY(SHRINK_SCALE)
            .alpha(SHRINK_ALPHA)
            .setDuration(220)
            .start()
    }

    private fun cancelShrinkAndExpand() {
        mainHandler.removeCallbacks(shrinkRunnable)
        val container = bubbleView?.findViewById<View>(R.id.mic_container)
        if (!isBubbleShrunk) {
            container?.scaleX = 1f
            container?.scaleY = 1f
            container?.alpha = 1f
            return
        }
        isBubbleShrunk = false
        container?.animate()
            ?.scaleX(1f)
            ?.scaleY(1f)
            ?.alpha(1f)
            ?.setDuration(180)
            ?.start()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        CLICK_THRESHOLD = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        startForegroundCompat()
        setupKeyboardProbe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> showBubble()
            ACTION_HIDE -> hideBubble()
            ACTION_REFRESH_STYLE -> refreshStyle()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(maxDurationRunnable)
        mainHandler.removeCallbacks(shrinkRunnable)
        mainHandler.removeCallbacksAndMessages(null)
        transcriptionJob?.cancel()
        serviceScope.cancel()
        RecordingService.cancelRecording(this)
        removeBubble()
        removePreviewBar()
        removeKeyboardProbe()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_bubble_channel),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_bubble_channel_desc)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)

        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_bubble_text))
            .setSmallIcon(R.drawable.ic_launcher_glyph)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    // ---------------------------------------------------------------------
    //  Темизация и динамический стиль
    // ---------------------------------------------------------------------

    private fun resolveActiveTheme(): ThemeConfig {
        return app.themeRegistry.resolveActiveTheme(app.extPrefs, ThemeUiHelper.isSystemDark(this))
    }

    private fun bubbleAlphaFloat(): Float {
        val percent = app.extPrefs.bubbleAlphaPercent.coerceIn(
            ExtPreferences.MIN_BUBBLE_ALPHA_PERCENT,
            ExtPreferences.MAX_BUBBLE_ALPHA_PERCENT
        )
        return percent / 100f
    }

    /** Немедленно обновляет тему, размер, прозрачность и поведение кнопки и предпросмотра. */
    fun refreshStyle() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { refreshStyle() }
            return
        }

        val theme = resolveActiveTheme()
        userMovedBubble = isCustomPositionSaved()

        bubbleView?.let { view ->
            view.animate().cancel()
            view.alpha = bubbleAlphaFloat()
            applyBubbleSizeAndTheme(view, theme)
            updateBubbleVisuals()
            bubbleLayoutParams?.let { lp ->
                if (userMovedBubble) {
                    lp.x = app.extPrefs.bubbleCustomX
                    lp.y = app.extPrefs.bubbleCustomY
                    clampBubblePosition(lp, reserveForButtons = shouldShowQuickActions())
                    safeUpdateViewLayout(view, lp)
                    lastBubbleX = lp.x
                    lastBubbleY = lp.y
                } else {
                    positionBubbleAboveKeyboard()
                }
            }
        }

        previewBarView?.let { preview ->
            applyPreviewTheme(preview, theme)
        }

        if (!app.extPrefs.shrinkWhenIdle) {
            cancelShrinkAndExpand()
        } else if (currentState == UiState.IDLE && bubbleView != null && !isBubbleShrunk) {
            scheduleShrink()
        }
    }

    private fun applyBubbleSizeAndTheme(view: View, theme: ThemeConfig) {
        val sizeDp = app.extPrefs.bubbleSizeDp
        val sizePx = ThemeUiHelper.dpToPx(this, sizeDp.toFloat())
        val container = view.findViewById<View>(R.id.mic_container)
        val mic = view.findViewById<ImageView>(R.id.bubble_mic)
        val ring = view.findViewById<ImageView>(R.id.bubble_ring)
        val progress = view.findViewById<ProgressBar>(R.id.bubble_progress)
        val duration = view.findViewById<TextView>(R.id.bubble_duration)
        val cancelBtn = view.findViewById<ImageButton>(R.id.bubble_cancel)
        val confirmBtn = view.findViewById<ImageButton>(R.id.bubble_confirm)

        container?.layoutParams?.let { lp ->
            if (lp.width != sizePx || lp.height != sizePx) {
                lp.width = sizePx
                lp.height = sizePx
                container.layoutParams = lp
            }
        }

        mic?.let {
            val padPx = ThemeUiHelper.dpToPx(this, sizeDp * 0.25f)
            it.setPadding(padPx, padPx, padPx, padPx)
            val idleIconColor = parseColorHex(theme.colors.bubbleIdleIcon, Color.WHITE)
            ThemeUiHelper.applyIconTint(it, idleIconColor)
        }

        val recordingIconColor = parseColorHex(theme.colors.bubbleRecordingIcon, Color.WHITE)
        val ringColor = parseColorHex(theme.colors.bubbleRing, Color.RED)
        val actionBg = parseColorHex(theme.colors.actionBg, Color.DKGRAY)
        val actionIcon = parseColorHex(theme.colors.actionIcon, Color.WHITE)
        val strokeColor = parseColorHex(theme.colors.stroke, Color.GRAY)
        val accentColor = parseColorHex(theme.colors.accent, Color.BLUE)
        val onAccentColor = parseColorHex(theme.colors.onAccent, Color.WHITE)

        ring?.let { ThemeUiHelper.applyIconTint(it, ringColor) }

        val eqBarIds = listOf(R.id.eq_bar_1, R.id.eq_bar_2, R.id.eq_bar_3, R.id.eq_bar_4, R.id.eq_bar_5)
        val eqTint = ColorStateList.valueOf(recordingIconColor)
        eqBarIds.forEach { id ->
            view.findViewById<View>(id)?.backgroundTintList = eqTint
        }

        progress?.let {
            val progSizePx = ThemeUiHelper.dpToPx(this, (sizeDp * 0.5f).coerceAtLeast(18f))
            it.layoutParams?.let { lp ->
                if (lp.width != progSizePx || lp.height != progSizePx) {
                    lp.width = progSizePx
                    lp.height = progSizePx
                    it.layoutParams = lp
                }
            }
            it.indeterminateTintList = ColorStateList.valueOf(recordingIconColor)
        }

        duration?.setTextColor(recordingIconColor)

        cancelBtn?.let {
            it.background = ThemeUiHelper.createCircleDrawable(this, actionBg, strokeColor, 1f)
            ThemeUiHelper.applyIconTint(it, actionIcon)
        }

        confirmBtn?.let {
            it.background = ThemeUiHelper.createCircleDrawable(this, accentColor, null, 0f)
            ThemeUiHelper.applyIconTint(it, onAccentColor)
        }
    }

    private fun applyPreviewTheme(view: View, theme: ThemeConfig) {
        val root = view.findViewById<View>(R.id.preview_bar_root) ?: view
        root.background = ThemeUiHelper.createCardDrawable(this, theme, elevated = true)

        val textPrimary = parseColorHex(theme.colors.textPrimary, Color.WHITE)
        val textSecondary = parseColorHex(theme.colors.textSecondary, Color.LTGRAY)
        val actionIcon = parseColorHex(theme.colors.actionIcon, textPrimary)
        val accent = parseColorHex(theme.colors.accent, textPrimary)

        view.findViewById<EditText>(R.id.preview_text)?.let { edit ->
            edit.setTextColor(textPrimary)
            edit.setHintTextColor(textSecondary)
        }
        view.findViewById<ImageView>(R.id.preview_cancel)?.let {
            ThemeUiHelper.applyIconTint(it, actionIcon)
        }
        view.findViewById<ImageView>(R.id.preview_confirm)?.let {
            ThemeUiHelper.applyIconTint(it, accent)
        }
    }

    // ---------------------------------------------------------------------
    //  Показ / скрытие кнопки и позиция относительно клавиатуры
    // ---------------------------------------------------------------------

    private fun isCustomPositionSaved(): Boolean {
        return app.extPrefs.bubblePositionPreset == "custom" &&
            app.extPrefs.bubbleCustomX >= 0 &&
            app.extPrefs.bubbleCustomY >= 0
    }

    private fun computePresetX(preset: String): Int {
        val screenWidth = resources.displayMetrics.widthPixels
        val sizePx = ThemeUiHelper.dpToPx(this, app.extPrefs.bubbleSizeDp.toFloat())
        val margin = ThemeUiHelper.dpToPx(this, KEYBOARD_MARGIN_DP.toFloat())
        return when (preset) {
            "left" -> margin
            "center" -> ((screenWidth - sizePx) / 2).coerceAtLeast(0)
            "right" -> (screenWidth - sizePx - margin).coerceAtLeast(0)
            else -> (screenWidth - sizePx - margin).coerceAtLeast(0)
        }
    }

    /** Получает обновления видимости и высоты клавиатуры от [DictationAccessibilityService]. */
    fun onKeyboardStateChanged(isVisible: Boolean, heightPx: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onKeyboardStateChanged(isVisible, heightPx) }
            return
        }

        if (heightPx > 0) {
            keyboardHeight = heightPx
        }

        if (app.extPrefs.showOnlyWithKeyboard) {
            if (!isVisible && currentState == UiState.IDLE) {
                hideBubble()
                return
            }
            if (isVisible && bubbleView != null && !userMovedBubble) {
                positionBubbleAboveKeyboard()
            }
        } else if (isVisible && bubbleView != null && !userMovedBubble) {
            positionBubbleAboveKeyboard()
        }

        if (isVisible && previewBarView != null) {
            repositionPreviewBarAboveKeyboard()
        }
    }

    /** Показывает кнопку (без эффекта, если уже отображается). */
    fun showBubble() {
        if (bubbleView != null) return

        val view = themedInflater().inflate(R.layout.bubble_layout, null)
        bubbleView = view

        val theme = resolveActiveTheme()
        applyBubbleSizeAndTheme(view, theme)

        userMovedBubble = isCustomPositionSaved()
        val margin = ThemeUiHelper.dpToPx(this, KEYBOARD_MARGIN_DP.toFloat())
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            if (userMovedBubble) {
                x = app.extPrefs.bubbleCustomX
                y = app.extPrefs.bubbleCustomY
            } else {
                x = computePresetX(app.extPrefs.bubblePositionPreset)
                y = keyboardHeight + margin
            }
        }
        clampBubblePosition(lp)
        lastBubbleX = lp.x
        lastBubbleY = lp.y
        bubbleLayoutParams = lp

        view.alpha = 0f
        view.findViewById<View>(R.id.mic_container).setOnTouchListener(bubbleTouchListener)
        view.findViewById<View>(R.id.bubble_cancel).setOnClickListener { cancelActiveRecording() }
        view.findViewById<View>(R.id.bubble_confirm).setOnClickListener {
            if (currentState == UiState.RECORDING) {
                pushToTalkActive = false
                stopDictationAndTranscribe()
            }
        }

        if (!android.provider.Settings.canDrawOverlays(this)) {
            bubbleView = null
            return
        }
        try {
            windowManager.addView(view, lp)
        } catch (_: Exception) {
            bubbleView = null
            bubbleLayoutParams = null
            return
        }
        view.animate().alpha(bubbleAlphaFloat()).setDuration(200).start()
        updateBubbleVisuals()
        isBubbleShrunk = false
        if (currentState == UiState.IDLE) scheduleShrink()
    }

    /** Скрывает кнопку (игнорируется во время активной диктовки). */
    fun hideBubble() {
        if (currentState != UiState.IDLE) return
        removeBubble()
    }

    private fun removeBubble() {
        mainHandler.removeCallbacks(shrinkRunnable)
        bubbleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        bubbleView = null
        bubbleLayoutParams = null
        isBubbleShrunk = false
        stopDurationTicker()
    }

    private fun shouldShowQuickActions(): Boolean {
        return currentState == UiState.RECORDING && !pushToTalkActive
    }

    private fun maxBubbleRowWidthPx(): Int {
        val sizeDp = app.extPrefs.bubbleSizeDp
        return ThemeUiHelper.dpToPx(this, (sizeDp + 8 + 38 + 8 + 38).toFloat())
    }

    private fun clampBubblePosition(lp: WindowManager.LayoutParams, reserveForButtons: Boolean = false) {
        val sizePx = ThemeUiHelper.dpToPx(this, app.extPrefs.bubbleSizeDp.toFloat())
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val currentWidth = bubbleView?.width?.takeIf { it > 0 } ?: sizePx
        val reservedWidth = if (reserveForButtons) maxBubbleRowWidthPx() else currentWidth
        val maxX = (screenWidth - reservedWidth).coerceAtLeast(0)
        val maxY = (screenHeight - sizePx).coerceAtLeast(0)
        lp.x = lp.x.coerceIn(0, maxX)
        lp.y = lp.y.coerceIn(0, maxY)
    }

    private fun safeUpdateViewLayout(view: View, lp: WindowManager.LayoutParams) {
        try {
            windowManager.updateViewLayout(view, lp)
        } catch (_: IllegalArgumentException) {
        }
    }

    // ---------------------------------------------------------------------
    //  Жесты (короткий тап / долгое нажатие / перетаскивание)
    // ---------------------------------------------------------------------

    private val bubbleTouchListener = View.OnTouchListener { _, event ->
        val lp = bubbleLayoutParams ?: return@OnTouchListener false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelShrinkAndExpand()
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                initialBubbleX = lp.x
                initialBubbleY = lp.y
                isDragging = false
                longPressTriggered = false
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.postDelayed(
                    longPressRunnable,
                    ViewConfiguration.getLongPressTimeout().toLong()
                )
                true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.rawX - initialTouchX)
                val dy = abs(event.rawY - initialTouchY)
                if (dx > CLICK_THRESHOLD || dy > CLICK_THRESHOLD) {
                    if (!pushToTalkActive && !isDragging) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        isDragging = true
                    }
                }
                if (isDragging && !pushToTalkActive) {
                    // При gravity BOTTOM координата y отсчитывается снизу вверх.
                    lp.x = initialBubbleX + (event.rawX - initialTouchX).toInt()
                    lp.y = initialBubbleY - (event.rawY - initialTouchY).toInt()
                    clampBubblePosition(lp)
                    bubbleView?.let { safeUpdateViewLayout(it, lp) }
                    lastBubbleX = lp.x
                    lastBubbleY = lp.y
                    userMovedBubble = true
                }
                true
            }

            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                when {
                    isDragging -> {
                        saveCustomBubblePosition(lp.x, lp.y)
                    }
                    longPressTriggered -> {
                        if (pushToTalkActive) {
                            pushToTalkActive = false
                            stopDictationAndTranscribe()
                        }
                    }
                    else -> {
                        handleShortTap()
                    }
                }
                isDragging = false
                if (currentState == UiState.IDLE) scheduleShrink()
                true
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                if (isDragging) {
                    saveCustomBubblePosition(lp.x, lp.y)
                }
                if (pushToTalkActive) {
                    pushToTalkActive = false
                    stopDictationAndTranscribe()
                }
                isDragging = false
                if (currentState == UiState.IDLE) scheduleShrink()
                true
            }

            else -> false
        }
    }

    private fun saveCustomBubblePosition(x: Int, y: Int) {
        lastBubbleX = x
        lastBubbleY = y
        userMovedBubble = true
        app.extPrefs.bubbleCustomX = x
        app.extPrefs.bubbleCustomY = y
        app.extPrefs.bubblePositionPreset = "custom"
    }

    private fun handleShortTap() {
        when (currentState) {
            UiState.IDLE -> startDictation()
            UiState.RECORDING -> {
                if (!pushToTalkActive) stopDictationAndTranscribe()
            }
            UiState.TRANSCRIBING -> cancelActiveTranscription()
            UiState.PREVIEW -> { /* обрабатывается панелью предпросмотра */ }
        }
    }

    // ---------------------------------------------------------------------
    //  Жизненный цикл диктовки
    // ---------------------------------------------------------------------

    private fun startDictation(): Boolean {
        val captured = DictationAccessibilityService.instance?.captureFocusedField() == true
        if (!captured) {
            Toast.makeText(this, getString(R.string.msg_no_editable_field), Toast.LENGTH_SHORT).show()
            return false
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, getString(R.string.msg_mic_permission_missing), Toast.LENGTH_SHORT).show()
            return false
        }

        RecordingService.startRecording(this)

        recordingStartTime = SystemClock.elapsedRealtime()
        awaitingCopyConfirmation = false
        stopRetried = false
        setState(UiState.RECORDING)
        startDurationTicker()

        mainHandler.removeCallbacks(maxDurationRunnable)
        mainHandler.postDelayed(maxDurationRunnable, MAX_DICTATION_MS)
        return true
    }

    private fun stopDictationAndTranscribe() {
        stopDurationTicker()
        mainHandler.removeCallbacks(maxDurationRunnable)

        if (!RecordingService.isRecordingStarted && !stopRetried) {
            stopRetried = true
            mainHandler.postDelayed({ stopDictationAndTranscribe() }, 150)
            return
        }
        stopRetried = false

        val samples = RecordingService.stopRecording(this)
        if (samples == null) {
            Toast.makeText(this, getString(R.string.msg_no_audio), Toast.LENGTH_SHORT).show()
            setState(UiState.IDLE)
            return
        }
        startTranscription(samples)
    }

    private fun startTranscription(samples: ShortArray) {
        setState(UiState.TRANSCRIBING)

        var enteredPreview = false
        transcriptionJob = serviceScope.launch {
            try {
                // Lazy-init + transcribe off the main thread so model loading never causes ANR.
                val text = withContext(Dispatchers.Default) {
                    val recognizer = app.getOrCreateActiveRecognizer() ?: return@withContext null
                    recognizer.transcribe(samples)
                }
                if (text == null && !app.isActiveEngineModelReady()) {
                    Toast.makeText(
                        this@FloatingBubbleService,
                        getString(R.string.msg_model_not_ready),
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                val finalText = text.orEmpty()
                if (finalText.isBlank()) {
                    return@launch
                }
                if (app.extPrefs.autoPasteWithoutPreview) {
                    injectTranscribedText(finalText)
                } else {
                    enteredPreview = true
                    setState(UiState.PREVIEW)
                    showPreviewBar(finalText)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    this@FloatingBubbleService,
                    getString(R.string.msg_transcription_error, e.message ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                if (!enteredPreview) {
                    setState(UiState.IDLE)
                }
                transcriptionJob = null
            }
        }
    }

    private fun injectTranscribedText(text: String) {
        if (text.isBlank()) return
        app.historyRepository.append(text)
        val service = DictationAccessibilityService.instance
        if (service == null) {
            Toast.makeText(this, getString(R.string.msg_accessibility_disabled), Toast.LENGTH_SHORT).show()
            return
        }
        when (service.injectTextAtCursor(text)) {
            InjectionResult.SUCCESS -> { /* текст уже вставлен в поле */ }
            InjectionResult.FIELD_INVALID, InjectionResult.FAILED -> {
                copyTextToClipboard(text)
                Toast.makeText(this, getString(R.string.msg_copied_fallback), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun cancelActiveTranscription() {
        mainHandler.removeCallbacks(maxDurationRunnable)
        transcriptionJob?.cancel()
        transcriptionJob = null
        setState(UiState.IDLE)
        Toast.makeText(this, getString(R.string.msg_transcription_cancelled), Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------------
    //  Панель предпросмотра (X | текст | ✓)
    // ---------------------------------------------------------------------

    private fun showPreviewBar(text: String) {
        val theme = resolveActiveTheme()
        if (previewBarView == null) {
            val view = themedInflater().inflate(R.layout.preview_bar_layout, null)
            previewBarView = view

            view.findViewById<View>(R.id.preview_cancel).setOnClickListener { onPreviewCancel() }
            view.findViewById<View>(R.id.preview_confirm).setOnClickListener { onPreviewConfirm() }
            applyPreviewTheme(view, theme)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = keyboardHeight + ThemeUiHelper.dpToPx(this@FloatingBubbleService, 8f)
                horizontalMargin = 0.05f
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            previewBarLayoutParams = lp
            if (!android.provider.Settings.canDrawOverlays(this)) {
                previewBarView = null
                previewBarLayoutParams = null
                return
            }
            try {
                windowManager.addView(view, lp)
            } catch (_: Exception) {
                previewBarView = null
                previewBarLayoutParams = null
                return
            }
        } else {
            previewBarView?.let { applyPreviewTheme(it, theme) }
            repositionPreviewBarAboveKeyboard()
        }

        val edit = previewBarView?.findViewById<EditText>(R.id.preview_text)
        edit?.setText(text)
        edit?.setSelection(text.length)
        edit?.requestFocus()

        previewBarView?.postDelayed({
            edit?.let {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 300)
    }

    private fun removePreviewBar() {
        previewBarView?.let { view ->
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            view.findViewById<EditText>(R.id.preview_text)?.let { edit ->
                imm.hideSoftInputFromWindow(edit.windowToken, 0)
            }
            try {
                windowManager.removeView(view)
            } catch (_: IllegalArgumentException) {
            }
        }
        previewBarView = null
        previewBarLayoutParams = null
    }

    private fun onPreviewCancel() {
        transcriptionJob?.cancel()
        transcriptionJob = null
        awaitingCopyConfirmation = false
        removePreviewBar()
        setState(UiState.IDLE)
    }

    private fun onPreviewConfirm() {
        val edit = previewBarView?.findViewById<EditText>(R.id.preview_text)
        val text = edit?.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            removePreviewBar()
            setState(UiState.IDLE)
            return
        }

        val service = DictationAccessibilityService.instance
        if (service == null) {
            Toast.makeText(this, getString(R.string.msg_accessibility_disabled), Toast.LENGTH_SHORT).show()
            return
        }

        when (service.injectTextAtCursor(text)) {
            InjectionResult.SUCCESS -> {
                app.historyRepository.append(text)
                removePreviewBar()
                awaitingCopyConfirmation = false
                setState(UiState.IDLE)
            }
            InjectionResult.FIELD_INVALID -> {
                if (awaitingCopyConfirmation) {
                    app.historyRepository.append(text)
                    copyTextToClipboard(text)
                    removePreviewBar()
                    awaitingCopyConfirmation = false
                    setState(UiState.IDLE)
                    Toast.makeText(this, getString(R.string.msg_copied_clipboard), Toast.LENGTH_SHORT).show()
                } else {
                    awaitingCopyConfirmation = true
                    Toast.makeText(this, getString(R.string.msg_confirm_copy_again), Toast.LENGTH_LONG).show()
                }
            }
            InjectionResult.FAILED -> {
                Toast.makeText(this, getString(R.string.msg_insert_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyTextToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
    }

    // ---------------------------------------------------------------------
    //  Визуальное состояние и анимации
    // ---------------------------------------------------------------------

    private fun setState(state: UiState) {
        currentState = state
        updateBubbleVisuals()
        if (state != UiState.PREVIEW) {
            removePreviewBar()
        }
        if (state == UiState.IDLE) {
            scheduleShrink()
        } else {
            cancelShrinkAndExpand()
        }
    }

    private fun updateBubbleVisuals() {
        val view = bubbleView ?: return
        val container = view.findViewById<View>(R.id.mic_container) ?: return
        val mic = view.findViewById<View>(R.id.bubble_mic) ?: return
        val equalizer = view.findViewById<View>(R.id.bubble_equalizer)
        val ring = view.findViewById<View>(R.id.bubble_ring)
        val progress = view.findViewById<ProgressBar>(R.id.bubble_progress)
        val duration = view.findViewById<TextView>(R.id.bubble_duration)
        val cancelBtn = view.findViewById<View>(R.id.bubble_cancel)
        val confirmBtn = view.findViewById<View>(R.id.bubble_confirm)

        val theme = resolveActiveTheme()
        val showQuickActions = shouldShowQuickActions()
        cancelBtn?.visibility = if (showQuickActions) View.VISIBLE else View.GONE
        confirmBtn?.visibility = if (showQuickActions) View.VISIBLE else View.GONE

        when (currentState) {
            UiState.IDLE, UiState.PREVIEW -> {
                container.background = ThemeUiHelper.createBubbleDrawable(this, theme, isRecording = false)
                mic.visibility = View.VISIBLE
                equalizer?.visibility = View.GONE
                ring?.visibility = View.GONE
                progress?.visibility = View.GONE
                duration?.visibility = View.GONE
                stopEqualizerAnimation()
                stopRingAnimation()
            }
            UiState.RECORDING -> {
                container.background = ThemeUiHelper.createBubbleDrawable(this, theme, isRecording = true)
                mic.visibility = View.GONE
                equalizer?.visibility = View.VISIBLE
                ring?.visibility = View.VISIBLE
                progress?.visibility = View.GONE
                duration?.visibility = View.VISIBLE
                startEqualizerAnimation()
                startRingAnimation()
            }
            UiState.TRANSCRIBING -> {
                container.background = ThemeUiHelper.createBubbleDrawable(this, theme, isRecording = true)
                mic.visibility = View.GONE
                equalizer?.visibility = View.GONE
                ring?.visibility = View.GONE
                progress?.visibility = View.VISIBLE
                duration?.visibility = View.GONE
                stopEqualizerAnimation()
                stopRingAnimation()
            }
        }

        bubbleLayoutParams?.let { lp ->
            if (showQuickActions) {
                clampBubblePosition(lp, reserveForButtons = true)
            } else if (!userMovedBubble) {
                lp.x = computePresetX(app.extPrefs.bubblePositionPreset)
                clampBubblePosition(lp, reserveForButtons = false)
            } else if (isCustomPositionSaved()) {
                lp.x = app.extPrefs.bubbleCustomX
                clampBubblePosition(lp, reserveForButtons = false)
            } else {
                clampBubblePosition(lp, reserveForButtons = false)
            }
            safeUpdateViewLayout(view, lp)
            lastBubbleX = lp.x
            lastBubbleY = lp.y
        }
    }

    private fun startEqualizerAnimation() {
        if (eqAnimators.isNotEmpty()) return
        val barIds = listOf(R.id.eq_bar_1, R.id.eq_bar_2, R.id.eq_bar_3, R.id.eq_bar_4, R.id.eq_bar_5)
        val durations = listOf(420L, 360L, 300L, 380L, 440L)
        val maxScales = listOf(1.6f, 2.1f, 2.6f, 2.1f, 1.6f)
        barIds.forEachIndexed { i, id ->
            val bar = bubbleView?.findViewById<View>(id) ?: return@forEachIndexed
            val anim = ObjectAnimator.ofFloat(bar, View.SCALE_Y, 0.5f, maxScales[i]).apply {
                duration = durations[i]
                repeatMode = ObjectAnimator.REVERSE
                repeatCount = ObjectAnimator.INFINITE
                startDelay = i * 60L
                start()
            }
            eqAnimators.add(anim)
        }
    }

    private fun startRingAnimation() {
        if (ringAnimator != null) return
        val ring = bubbleView?.findViewById<View>(R.id.bubble_ring) ?: return
        ringAnimator = ObjectAnimator.ofFloat(ring, View.ROTATION, 0f, 360f).apply {
            duration = 1400
            repeatMode = ObjectAnimator.RESTART
            repeatCount = ObjectAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
    }

    private fun stopRingAnimation() {
        ringAnimator?.cancel()
        ringAnimator = null
        bubbleView?.findViewById<View>(R.id.bubble_ring)?.rotation = 0f
    }

    private fun stopEqualizerAnimation() {
        eqAnimators.forEach { it.cancel() }
        eqAnimators.clear()
        listOf(R.id.eq_bar_1, R.id.eq_bar_2, R.id.eq_bar_3, R.id.eq_bar_4, R.id.eq_bar_5).forEach { id ->
            bubbleView?.findViewById<View>(id)?.scaleY = 1f
        }
    }

    private fun cancelActiveRecording() {
        if (currentState != UiState.RECORDING) return
        mainHandler.removeCallbacks(maxDurationRunnable)
        stopDurationTicker()
        pushToTalkActive = false
        RecordingService.cancelRecording(this)
        setState(UiState.IDLE)
    }

    private fun startDurationTicker() {
        stopDurationTicker()
        bubbleView?.post(durationTicker)
    }

    private fun stopDurationTicker() {
        bubbleView?.removeCallbacks(durationTicker)
    }

    private fun themedInflater(): LayoutInflater {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_DicteeVocale)
        return LayoutInflater.from(themedContext)
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    // ---------------------------------------------------------------------
    //  Определение клавиатуры (fallback probe-окно)
    // ---------------------------------------------------------------------

    private fun setupKeyboardProbe() {
        val probe = View(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            1,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        probe.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val location = IntArray(2)
            probe.getLocationOnScreen(location)
            val screenH = resources.displayMetrics.heightPixels
            val probeHeight = (screenH - location[1]).coerceAtLeast(0)
            if (probeHeight != lastProbeHeight) {
                lastProbeHeight = probeHeight
                keyboardHeight = probeHeight

                if (!userMovedBubble && bubbleView != null && currentState == UiState.IDLE) {
                    positionBubbleAboveKeyboard()
                }
                if (previewBarView != null) {
                    repositionPreviewBarAboveKeyboard()
                }
            }
        }

        if (!android.provider.Settings.canDrawOverlays(this)) return
        keyboardProbeView = probe
        try {
            windowManager.addView(probe, params)
        } catch (_: Exception) {
            keyboardProbeView = null
        }
    }

    private fun repositionPreviewBarAboveKeyboard() {
        val lp = previewBarLayoutParams ?: return
        val view = previewBarView ?: return
        lp.y = keyboardHeight + ThemeUiHelper.dpToPx(this, 8f)
        safeUpdateViewLayout(view, lp)
    }

    private fun positionBubbleAboveKeyboard() {
        val lp = bubbleLayoutParams ?: return
        val view = bubbleView ?: return
        val margin = ThemeUiHelper.dpToPx(this, KEYBOARD_MARGIN_DP.toFloat())
        lp.gravity = Gravity.BOTTOM or Gravity.START
        lp.x = computePresetX(app.extPrefs.bubblePositionPreset)
        lp.y = keyboardHeight + margin
        clampBubblePosition(lp, reserveForButtons = shouldShowQuickActions())
        safeUpdateViewLayout(view, lp)
        lastBubbleX = lp.x
        lastBubbleY = lp.y
    }

    private fun removeKeyboardProbe() {
        keyboardProbeView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        keyboardProbeView = null
    }
}

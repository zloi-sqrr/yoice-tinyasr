package com.dictee.selfhosted.service

import android.Manifest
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
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.dictee.selfhosted.DicteeApp
import com.dictee.selfhosted.MainActivity
import com.dictee.selfhosted.R
import android.animation.ObjectAnimator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Service de bulle flottante (overlay global).
 *
 * Deux gestes de dictée, comme Wispr Flow Android :
 * 1. **Appui bref (bascule)** : clic 1 = démarrage, clic 2 = arrêt + transcription.
 * 2. **Appui long (push-to-talk)** : maintenir = enregistrement, relâcher = arrêt + transcription.
 *
 * Après transcription, la barre `X | texte éditable | ✓` s'affiche toujours :
 * - **X** annule (aucune injection) ;
 * - **✓** insère le texte (éventuellement modifié) au curseur du champ capturé.
 *
 * Aucune injection automatique n'est effectuée.
 */
class FloatingBubbleService : Service() {

    companion object {
        const val CHANNEL_ID = "dictee_bubble"
        const val NOTIFICATION_ID = 1
        const val ACTION_SHOW = "com.dictee.selfhosted.action.SHOW"
        const val ACTION_HIDE = "com.dictee.selfhosted.action.HIDE"

        /** Seuil (px) en-deçà duquel un geste est un appui (pas un drag).
         *  Calculé dynamiquement via ViewConfiguration.scaledTouchSlop (voir onCreate) :
         *  10px bruts fixes était bien trop serré (~2-3dp), un tremblement naturel du
         *  doigt le dépassait presque systématiquement, annulant appuis ET appui long. */
        var CLICK_THRESHOLD = 24f

        /** Durée maximale d'une dictée : 5 minutes. */
        const val MAX_DICTATION_MS = 5 * 60 * 1000L

        /** Délai d'inactivité avant que la bulle se réduise (façon Wispr Flow). */
        const val SHRINK_DELAY_MS = 2500L
        const val SHRINK_SCALE = 0.62f
        const val SHRINK_ALPHA = 0.55f

        /** Marge (dp) au-dessus du clavier / du bas de l'écran. */
        const val KEYBOARD_MARGIN_DP = 16

        @Volatile
        var instance: FloatingBubbleService? = null
            private set
    }

    /** États visuels de la session de dictée. */
    private enum class UiState { IDLE, RECORDING, TRANSCRIBING, PREVIEW }

    private val app: DicteeApp
        get() = application as DicteeApp

    private lateinit var windowManager: WindowManager

    // Bulle flottante
    private var bubbleView: View? = null
    private var bubbleLayoutParams: WindowManager.LayoutParams? = null

    // Barre de prévisualisation
    private var previewBarView: View? = null
    private var previewBarLayoutParams: WindowManager.LayoutParams? = null

    @Volatile
    private var currentState = UiState.IDLE

    // Durée d'enregistrement
    private var recordingStartTime = 0L

    // Transcription en cours
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var transcriptionJob: Job? = null
    private val eqAnimators = mutableListOf<ObjectAnimator>()
    private var ringAnimator: ObjectAnimator? = null

    // Confirmation de copie quand le champ est invalide
    private var awaitingCopyConfirmation = false

    // --- Gestion des gestes (source de vérité unique) ---
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isDragging = false
    private var longPressTriggered = false
    private var pushToTalkActive = false
    private var stopRetried = false

    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var initialBubbleX = 0
    private var initialBubbleY = 0

    // --- Position de la bulle (préservée entre les apparitions) ---
    private var userMovedBubble = false
    private var lastBubbleX = 0
    private var lastBubbleY = 0

    // --- Détection du clavier (vue de mesure en bas de l'écran) ---
    private var keyboardProbeView: View? = null
    private var keyboardHeight = 0

    private val durationTicker = object : Runnable {
        override fun run() {
            val elapsed = (SystemClock.elapsedRealtime() - recordingStartTime) / 1000
            val minutes = elapsed / 60
            val seconds = elapsed % 60
            bubbleView?.findViewById<TextView>(R.id.bubble_duration)?.text =
                String.format(Locale.FRENCH, "%d:%02d", minutes, seconds)
            bubbleView?.postDelayed(this, 500)
        }
    }

    /** Déclenché si le doigt reste posé sans bouger pendant le délai de long press. */
    private val longPressRunnable = Runnable {
        if (currentState == UiState.IDLE && !isDragging && !pushToTalkActive) {
            longPressTriggered = true
            // pushToTalkActive doit etre vrai AVANT startDictation() : celui-ci appelle
            // setState(RECORDING) en interne, qui lit pushToTalkActive pour savoir s il
            // doit afficher les boutons annuler/valider (jamais en push-to-talk). Avec
            // l ancien ordre (pushToTalkActive = startDictation()), le flag etait encore
            // faux au moment de setState() -> les boutons s affichaient a tort.
            pushToTalkActive = true
            if (!startDictation()) pushToTalkActive = false
        }
    }

    /** Arrêt automatique à la durée maximale, puis transcription. */
    private val maxDurationRunnable = Runnable {
        Toast.makeText(this@FloatingBubbleService, "Durée maximale atteinte (5 min)", Toast.LENGTH_SHORT).show()
        pushToTalkActive = false
        stopDictationAndTranscribe()
    }

    /** Réduit la bulle après un délai d'inactivité en IDLE (discrétion, façon Wispr Flow). */
    private var isBubbleShrunk = false
    private val shrinkRunnable = Runnable { shrinkBubble() }

    private fun scheduleShrink() {
        mainHandler.removeCallbacks(shrinkRunnable)
        mainHandler.postDelayed(shrinkRunnable, SHRINK_DELAY_MS)
    }

    private fun shrinkBubble() {
        if (currentState != UiState.IDLE || isBubbleShrunk) return
        val container = bubbleView?.findViewById<View>(R.id.mic_container) ?: return
        isBubbleShrunk = true
        container.animate().scaleX(SHRINK_SCALE).scaleY(SHRINK_SCALE).alpha(SHRINK_ALPHA).setDuration(220).start()
    }

    /** Annule le minuteur de réduction et restaure la taille normale immédiatement. */
    private fun cancelShrinkAndExpand() {
        mainHandler.removeCallbacks(shrinkRunnable)
        if (!isBubbleShrunk) return
        isBubbleShrunk = false
        val container = bubbleView?.findViewById<View>(R.id.mic_container) ?: return
        container.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180).start()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // Seuil tap/drag base sur la vraie valeur systeme (~8dp), pas une constante en px bruts.
        CLICK_THRESHOLD = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        startForegroundCompat()
        setupKeyboardProbe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> showBubble()
            ACTION_HIDE -> hideBubble()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(maxDurationRunnable)
        mainHandler.removeCallbacks(shrinkRunnable)
        transcriptionJob?.cancel()
        RecordingService.cancelRecording(this)
        removeBubble()
        removePreviewBar()
        removeKeyboardProbe()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        // Foreground « normal » : le type microphone n'est activé que pendant
        // l'enregistrement, via le service dédié RecordingService.
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Yoice",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Service de bulle flottante"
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
            .setContentTitle("Yoice")
            .setContentText("Bulle flottante active")
            .setSmallIcon(R.drawable.ic_launcher_glyph)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    // ---------------------------------------------------------------------
    //  Affichage / masquage de la bulle
    // ---------------------------------------------------------------------

    /** Affiche la bulle (sans effet si déjà visible). */
    fun showBubble() {
        if (bubbleView != null) return

        val view = themedInflater().inflate(R.layout.bubble_layout, null)
        bubbleView = view

        val margin = (KEYBOARD_MARGIN_DP * resources.displayMetrics.density).toInt()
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
                x = lastBubbleX
                y = lastBubbleY
            } else {
                x = margin
                y = keyboardHeight + margin
            }
        }
        clampBubblePosition(lp)
        bubbleLayoutParams = lp

        view.alpha = 0f
        // Une seule source de vérité pour les gestes : le OnTouchListener,
        // attaché au cercle du micro (pas à la racine, qui contient aussi
        // les boutons annuler/valider affichés pendant l enregistrement).
        view.findViewById<View>(R.id.mic_container).setOnTouchListener(bubbleTouchListener)
        view.findViewById<View>(R.id.bubble_cancel).setOnClickListener { cancelActiveRecording() }
        view.findViewById<View>(R.id.bubble_confirm).setOnClickListener {
            if (currentState == UiState.RECORDING) {
                pushToTalkActive = false
                stopDictationAndTranscribe()
            }
        }

        windowManager.addView(view, lp)
        view.animate().alpha(1f).setDuration(200).start()
        updateBubbleVisuals()
        isBubbleShrunk = false
        if (currentState == UiState.IDLE) scheduleShrink()
    }

    /** Masque la bulle (ignoré pendant une dictée en cours). */
    fun hideBubble() {
        if (currentState != UiState.IDLE) return
        removeBubble()
    }

    private fun removeBubble() {
        bubbleView?.let { windowManager.removeView(it) }
        bubbleView = null
        bubbleLayoutParams = null
        stopDurationTicker()
    }

    /**
     * Largeur max possible de la rangee bulle : cercle micro + les 2 boutons
     * annuler/valider avec leurs marges (meme si masques actuellement). On clamp
     * sur cette largeur max (pas la largeur mesuree du moment) pour garantir que
     * la bulle ne deborde jamais de l ecran meme quand les boutons apparaissent
     * pendant l enregistrement (mode bascule).
     */
    private fun maxBubbleRowWidthPx(): Int {
        val d = resources.displayMetrics.density
        return ((64 + 8 + 40 + 8 + 40) * d).toInt()
    }

    /**
     * Empeche la bulle de sortir de l ecran (a droite/gauche/haut/bas).
     * [reserveForButtons] : true pour reserver la place des boutons annuler/valider
     * meme masques (utilise quand on est sur le point de les afficher) ; false pour
     * clamp sur la largeur reellement affichee (drag normal, boutons caches).
     */
    private fun clampBubblePosition(lp: WindowManager.LayoutParams, reserveForButtons: Boolean = false) {
        val density = resources.displayMetrics.density
        val bubbleHeight = (64 * density).toInt()
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val currentWidth = bubbleView?.width?.takeIf { it > 0 } ?: (64 * density).toInt()
        val reservedWidth = if (reserveForButtons) maxBubbleRowWidthPx() else currentWidth
        val maxX = (screenWidth - reservedWidth).coerceAtLeast(0)
        val maxY = (screenHeight - bubbleHeight).coerceAtLeast(0)
        lp.x = lp.x.coerceIn(0, maxX)
        lp.y = lp.y.coerceIn(0, maxY)
    }

    // ---------------------------------------------------------------------
    //  Gestes (appui bref / appui long / drag)
    // ---------------------------------------------------------------------

    private val bubbleTouchListener = View.OnTouchListener { view, event ->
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
                val dx = Math.abs(event.rawX - initialTouchX)
                val dy = Math.abs(event.rawY - initialTouchY)
                if (dx > CLICK_THRESHOLD || dy > CLICK_THRESHOLD) {
                    // Le geste devient un drag : on annule le long press.
                    if (!pushToTalkActive && !isDragging) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        isDragging = true
                    }
                }
                if (isDragging && !pushToTalkActive) {
                    // Avec gravity BOTTOM, y est la distance depuis le bas : signe inversé.
                    lp.x = initialBubbleX + (event.rawX - initialTouchX).toInt()
                    lp.y = initialBubbleY - (event.rawY - initialTouchY).toInt()
                    clampBubblePosition(lp)
                    windowManager.updateViewLayout(bubbleView, lp)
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
                        // Drag : aucun déclenchement.
                    }
                    longPressTriggered -> {
                        // Appui long : on arrête et on transcrit au relâchement.
                        if (pushToTalkActive) {
                            pushToTalkActive = false
                            stopDictationAndTranscribe()
                        }
                        // Si le démarrage a échoué (pushToTalkActive == false), on ne fait rien.
                    }
                    else -> {
                        // Appui bref : comportement bascule selon l'état.
                        handleShortTap()
                    }
                }
                isDragging = false
                // Un drag (ou tout geste qui ne change pas d'etat, ex: tap pendant TRANSCRIBING
                // qui annule vers IDLE) ne passe pas forcement par setState() -> sans ce filet,
                // le minuteur de reduction restait annule indefiniment apres un simple glissement
                // (cause probable du "rétrécissement qui ne marche pas toujours").
                if (currentState == UiState.IDLE) scheduleShrink()
                true
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                // Geste annulé par le système : on arrête proprement un éventuel push-to-talk.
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

    /** Appui bref : mode bascule. */
    private fun handleShortTap() {
        when (currentState) {
            UiState.IDLE -> startDictation()
            UiState.RECORDING -> {
                if (!pushToTalkActive) stopDictationAndTranscribe()
            }
            UiState.TRANSCRIBING -> cancelActiveTranscription()
            UiState.PREVIEW -> { /* géré par la barre de prévisualisation */ }
        }
    }

    // ---------------------------------------------------------------------
    //  Cycle de vie de la dictée
    // ---------------------------------------------------------------------

    /**
     * Démarre une dictée : capture le champ cible, vérifie la permission micro
     * puis lance le service d'enregistrement.
     *
     * @return `true` si l'enregistrement a démarré, `false` sinon.
     */
    private fun startDictation(): Boolean {
        // Capture le champ texte cible AVANT de démarrer l'enregistrement.
        val captured = DictationAccessibilityService.instance?.captureFocusedField() == true
        if (!captured) {
            Toast.makeText(this, "Aucun champ texte éditable disponible", Toast.LENGTH_SHORT).show()
            return false
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Permission micro manquante", Toast.LENGTH_SHORT).show()
            return false
        }

        // Démarre le service d'enregistrement (foreground de type microphone) :
        // c'est lui qui lance le micro après s'être déclaré en premier plan.
        RecordingService.startRecording(this)

        recordingStartTime = SystemClock.elapsedRealtime()
        awaitingCopyConfirmation = false
        stopRetried = false
        setState(UiState.RECORDING)
        startDurationTicker()

        // Durée maximale de dictée.
        mainHandler.removeCallbacks(maxDurationRunnable)
        mainHandler.postDelayed(maxDurationRunnable, MAX_DICTATION_MS)
        return true
    }

    private fun stopDictationAndTranscribe() {
        stopDurationTicker()
        mainHandler.removeCallbacks(maxDurationRunnable)

        // Course possible : un appui très bref peut arrêter avant que le micro ait
        // réellement démarré (RecordingService démarre de façon asynchrone).
        // On réessaie une seule fois après un court délai.
        if (!RecordingService.isRecordingStarted && !stopRetried) {
            stopRetried = true
            mainHandler.postDelayed({ stopDictationAndTranscribe() }, 150)
            return
        }
        stopRetried = false

        val samples = RecordingService.stopRecording(this)
        if (samples == null) {
            Toast.makeText(this, "Aucun son enregistré", Toast.LENGTH_SHORT).show()
            setState(UiState.IDLE)
            return
        }
        startTranscription(samples)
    }

    private fun startTranscription(samples: ShortArray) {
        setState(UiState.TRANSCRIBING)

        val recognizer = app.getOrCreateRecognizer()
        if (recognizer == null) {
            Toast.makeText(this, "Modèle vocal non téléchargé — ouvre l'app pour le télécharger", Toast.LENGTH_LONG).show()
            setState(UiState.IDLE)
            return
        }

        transcriptionJob = serviceScope.launch {
            try {
                // transcribe() est bloquant (CPU) : hors du thread principal, comme
                // asyncio.to_thread côté serveur avant.
                val text = withContext(Dispatchers.Default) { recognizer.transcribe(samples) }
                injectTranscribedText(text.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@FloatingBubbleService, "Erreur de transcription : ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                setState(UiState.IDLE)
                transcriptionJob = null
            }
        }
    }

    /**
     * Colle directement le texte transcrit au curseur du champ capturé, sans étape
     * de confirmation manuelle (comportement Wispr Flow : on valide en relâchant/
     * en appuyant sur ✓ pendant l enregistrement, pas après coup dans une barre à part).
     */
    private fun injectTranscribedText(text: String) {
        if (text.isBlank()) {
            // Silencieux : pas de toast quand start/stop est déclenché sans rien dire.
            return
        }
        app.historyRepository.append(text)
        val service = DictationAccessibilityService.instance
        if (service == null) {
            Toast.makeText(this, "Service d'accessibilité non activé", Toast.LENGTH_SHORT).show()
            return
        }
        when (service.injectTextAtCursor(text)) {
            InjectionResult.SUCCESS -> { /* silencieux : le texte est déjà dans le champ */ }
            InjectionResult.FIELD_INVALID, InjectionResult.FAILED -> {
                copyTextToClipboard(text)
                Toast.makeText(this, "Champ indisponible — texte copié dans le presse-papiers", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Annulation pendant la transcription (appui bref) : aucune injection. */
    private fun cancelActiveTranscription() {
        mainHandler.removeCallbacks(maxDurationRunnable)
        transcriptionJob?.cancel()
        transcriptionJob = null
        setState(UiState.IDLE)
        Toast.makeText(this, "Transcription annulée", Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------------
    //  Barre de prévisualisation (X | texte | ✓)
    // ---------------------------------------------------------------------

    private fun showPreviewBar(text: String) {
        if (previewBarView == null) {
            val view = themedInflater().inflate(R.layout.preview_bar_layout, null)
            previewBarView = view

            view.findViewById<View>(R.id.preview_cancel).setOnClickListener { onPreviewCancel() }
            view.findViewById<View>(R.id.preview_confirm).setOnClickListener { onPreviewConfirm() }

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = keyboardHeight + (8 * resources.displayMetrics.density).toInt()
                horizontalMargin = 0.05f
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            previewBarLayoutParams = lp
            windowManager.addView(view, lp)
        } else {
            // Barre déjà affichée (nouvelle transcription) : recale au cas où le clavier a changé.
            repositionPreviewBarAboveKeyboard()
        }

        val edit = previewBarView?.findViewById<EditText>(R.id.preview_text)
        edit?.setText(text)
        edit?.setSelection(text.length)
        edit?.requestFocus()

        // Affiche le clavier virtuel pour permettre l'édition avant validation.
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
            windowManager.removeView(view)
        }
        previewBarView = null
        previewBarLayoutParams = null
    }

    private fun onPreviewCancel() {
        // Annule immédiatement une éventuelle transcription encore en cours.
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
            Toast.makeText(this, "Service d'accessibilité non activé", Toast.LENGTH_SHORT).show()
            return
        }

        when (service.injectTextAtCursor(text)) {
            InjectionResult.SUCCESS -> {
                removePreviewBar()
                awaitingCopyConfirmation = false
                setState(UiState.IDLE)
            }
            InjectionResult.FIELD_INVALID -> {
                if (awaitingCopyConfirmation) {
                    // Second appui sur ✓ : l'utilisateur demande explicitement la copie.
                    copyTextToClipboard(text)
                    removePreviewBar()
                    awaitingCopyConfirmation = false
                    setState(UiState.IDLE)
                    Toast.makeText(this, "Texte copié dans le presse-papiers", Toast.LENGTH_SHORT).show()
                } else {
                    awaitingCopyConfirmation = true
                    Toast.makeText(
                        this,
                        "Champ indisponible — appuyez à nouveau sur ✓ pour copier le texte",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            InjectionResult.FAILED -> {
                Toast.makeText(this, "Insertion impossible dans ce champ", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyTextToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("dictée", text))
    }

    // ---------------------------------------------------------------------
    //  État visuel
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
        val container = bubbleView?.findViewById<View>(R.id.mic_container) ?: return
        val mic = bubbleView?.findViewById<View>(R.id.bubble_mic) ?: return
        val equalizer = bubbleView?.findViewById<View>(R.id.bubble_equalizer)
        val ring = bubbleView?.findViewById<View>(R.id.bubble_ring)
        val progress = bubbleView?.findViewById<ProgressBar>(R.id.bubble_progress)
        val duration = bubbleView?.findViewById<TextView>(R.id.bubble_duration)
        val cancelBtn = bubbleView?.findViewById<View>(R.id.bubble_cancel)
        val confirmBtn = bubbleView?.findViewById<View>(R.id.bubble_confirm)

        // Boutons annuler/valider : uniquement en enregistrement mode bascule
        // (en push-to-talk le doigt maintient déjà la bulle, un tap séparé n est pas possible).
        val showQuickActions = currentState == UiState.RECORDING && !pushToTalkActive
        cancelBtn?.visibility = if (showQuickActions) View.VISIBLE else View.GONE
        confirmBtn?.visibility = if (showQuickActions) View.VISIBLE else View.GONE

        when (currentState) {
            UiState.IDLE, UiState.PREVIEW -> {
                container.setBackgroundResource(R.drawable.bg_bubble_idle)
                mic.visibility = View.VISIBLE
                equalizer?.visibility = View.GONE
                ring?.visibility = View.GONE
                progress?.visibility = View.GONE
                duration?.visibility = View.GONE
                stopEqualizerAnimation()
                stopRingAnimation()
            }
            UiState.RECORDING -> {
                container.setBackgroundResource(R.drawable.bg_bubble_recording)
                mic.visibility = View.GONE
                equalizer?.visibility = View.VISIBLE
                ring?.visibility = View.VISIBLE
                progress?.visibility = View.GONE
                duration?.visibility = View.VISIBLE
                startEqualizerAnimation()
                startRingAnimation()
            }
            UiState.TRANSCRIBING -> {
                mic.visibility = View.GONE
                equalizer?.visibility = View.GONE
                ring?.visibility = View.GONE
                progress?.visibility = View.VISIBLE
                duration?.visibility = View.GONE
                stopEqualizerAnimation()
                stopRingAnimation()
            }
        }

        // La visibilité annuler/valider change la largeur de la fenêtre (WRAP_CONTENT) :
        // on force un relayout pour que la fenêtre overlay se redimensionne réellement,
        // en reclampant d abord pour ne jamais déborder de l écran.
        bubbleView?.let { v ->
            bubbleLayoutParams?.let { lp ->
                clampBubblePosition(lp, reserveForButtons = true)
                windowManager.updateViewLayout(v, lp)
                lastBubbleX = lp.x
                lastBubbleY = lp.y
            }
        }
    }

    /**
     * Anime les 5 barres de l equaliseur pendant l enregistrement (facon Wispr Flow),
     * chacune avec une duree/amplitude legerement differente pour un effet naturel.
     * Reste dans les bornes fixes du cercle (pas de scale du cercle lui-meme) :
     * evite le rognage qu'on avait avec l'ancienne pulsation du micro.
     */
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
                startDelay = (i * 60L)
                start()
            }
            eqAnimators.add(anim)
        }
    }

    /** Anneau violet qui tourne dans le sens des aiguilles d'une montre pendant l'enregistrement. */
    private fun startRingAnimation() {
        if (ringAnimator != null) return
        val ring = bubbleView?.findViewById<View>(R.id.bubble_ring) ?: return
        ringAnimator = ObjectAnimator.ofFloat(ring, View.ROTATION, 0f, 360f).apply {
            duration = 1400
            repeatMode = ObjectAnimator.RESTART
            repeatCount = ObjectAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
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

    /** Annule l enregistrement en cours (mode bascule) sans transcrire. */
    private fun cancelActiveRecording() {
        if (currentState != UiState.RECORDING) return
        mainHandler.removeCallbacks(maxDurationRunnable)
        stopDurationTicker()
        pushToTalkActive = false
        RecordingService.cancelRecording(this)
        setState(UiState.IDLE)
        // Silencieux volontairement : Yoann ne veut pas de toast a chaque annulation.
    }

    private fun startDurationTicker() {
        stopDurationTicker()
        bubbleView?.post(durationTicker)
    }

    private fun stopDurationTicker() {
        bubbleView?.removeCallbacks(durationTicker)
    }

    /**
     * LayoutInflater lie au theme de l app (ContextThemeWrapper), pas au Service brut.
     * Sans ca, les attributs de theme comme ?attr/selectableItemBackgroundBorderless
     * (utilise dans preview_bar_layout.xml) ne se resolvent pas et l inflation leve
     * une InflateException — c etait la cause de la barre de previsualisation invisible.
     */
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
    //  Détection du clavier (best effort)
    // ---------------------------------------------------------------------

    /**
     * Vue de mesure (1 px) ancrée en bas de l'écran. Quand le clavier s'ouvre,
     * cette fenêtre est redimensionnée (SOFT_INPUT_ADJUST_RESIZE) et on en déduit
     * la hauteur du clavier pour positionner la bulle au-dessus.
     */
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
            keyboardHeight = (screenH - location[1]).coerceAtLeast(0)

            // Repositionne la bulle au-dessus du clavier tant que l'utilisateur
            // ne l'a pas déplacée manuellement.
            if (!userMovedBubble && bubbleView != null && currentState == UiState.IDLE) {
                positionBubbleAboveKeyboard()
            }
            // La barre de prévisualisation ouvre elle-même le clavier : sans ce recalage,
            // elle reste sous le clavier (donc invisible) car ajoutée avec un y approximatif.
            if (previewBarView != null) {
                repositionPreviewBarAboveKeyboard()
            }
        }

        keyboardProbeView = probe
        windowManager.addView(probe, params)
    }

    private fun repositionPreviewBarAboveKeyboard() {
        val lp = previewBarLayoutParams ?: return
        val view = previewBarView ?: return
        lp.y = keyboardHeight + (8 * resources.displayMetrics.density).toInt()
        windowManager.updateViewLayout(view, lp)
    }

    private fun positionBubbleAboveKeyboard() {
        val lp = bubbleLayoutParams ?: return
        val view = bubbleView ?: return
        val margin = (KEYBOARD_MARGIN_DP * resources.displayMetrics.density).toInt()
        lp.gravity = Gravity.BOTTOM or Gravity.START
        lp.x = margin
        lp.y = keyboardHeight + margin
        windowManager.updateViewLayout(bubbleView, lp)
        lastBubbleX = lp.x
        lastBubbleY = lp.y
    }

    private fun removeKeyboardProbe() {
        keyboardProbeView?.let { windowManager.removeView(it) }
        keyboardProbeView = null
    }
}

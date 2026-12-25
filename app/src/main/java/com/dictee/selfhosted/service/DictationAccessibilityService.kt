package com.dictee.selfhosted.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import com.dictee.selfhosted.DicteeApp
import com.dictee.selfhosted.ext.ime.KeyboardVisibilityDetector
import com.dictee.selfhosted.ext.ime.SmartTextJoiner

/** Résultat d'une tentative d'injection de texte. */
enum class InjectionResult {
    /** Texte inséré au curseur avec succès. */
    SUCCESS,

    /** Le champ cible a disparu, a changé ou n'est plus éditable. */
    FIELD_INVALID,

    /** Le champ est valide mais l'insertion a échoué (app restrictive). */
    FAILED
}

/**
 * Service d'accessibilité.
 *
 * Rôles :
 * 1. Détecter quand un champ de saisie est focalisé pour afficher/masquer la bulle.
 * 2. Capturer le champ éditable au **démarrage** d'une dictée.
 * 3. Vérifier au moment de la validation que ce champ est encore valide.
 * 4. Insérer le texte **au curseur** (sans écraser le contenu existant).
 *
 * L'instance active est exposée via [instance].
 */
class DictationAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: DictationAccessibilityService? = null
            private set
    }

    // Champ actuellement focalisé (pour l'affichage de la bulle).
    private var focusedEditText: AccessibilityNodeInfo? = null

    // Champ capturé au démarrage de la dictée (cible de l'injection).
    private var capturedNode: AccessibilityNodeInfo? = null
    private var capturedViewId: String? = null
    private var capturedWindowId: Int = -1
    private var capturedPackage: String? = null

    // Sauvegarde du presse-papiers pour restauration après insertion.
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clipboardToken = Any()
    private var previousClip: ClipData? = null
    private var lastInsertedText: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        mainHandler.removeCallbacksAndMessages(clipboardToken)
        @Suppress("DEPRECATION")
        focusedEditText?.recycle()
        focusedEditText = null
        @Suppress("DEPRECATION")
        capturedNode?.recycle()
        capturedNode = null
        previousClip = null
        lastInsertedText = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(clipboardToken)
        @Suppress("DEPRECATION")
        focusedEditText?.recycle()
        focusedEditText = null
        @Suppress("DEPRECATION")
        capturedNode?.recycle()
        capturedNode = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val prefs = (application as? DicteeApp)?.extPrefs
        val showOnlyWithKeyboard = prefs?.showOnlyWithKeyboard ?: true
        val onlyGboard = prefs?.onlyGboard ?: false

        // Актуализируем состояние клавиатуры (Gboard / системная IME) через интерактивные окна.
        val screenH = resources.displayMetrics.heightPixels
        val kbState = KeyboardVisibilityDetector.detect(
            windows = try { windows } catch (_: Exception) { null },
            screenHeightPx = screenH,
            onlyGboard = onlyGboard
        )

        FloatingBubbleService.instance?.onKeyboardStateChanged(kbState.isVisible, kbState.heightPx)

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                val node = event.source
                if (node != null && isValidEditableField(node)) {
                    setFocusedNode(node, shouldShow = !showOnlyWithKeyboard || kbState.isVisible)
                } else if (!kbState.isVisible) {
                    clearFocusedNode()
                }
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val root = try { rootInActiveWindow } catch (_: Exception) { null }
                val focused = try { root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (_: Exception) { null }
                val validField = focused != null && isValidEditableField(focused)
                if (validField && focused != null) {
                    setFocusedNode(focused, shouldShow = !showOnlyWithKeyboard || kbState.isVisible)
                } else {
                    if (focused != null) {
                        @Suppress("DEPRECATION")
                        focused.recycle()
                    }
                    if (showOnlyWithKeyboard && kbState.isVisible) {
                        // Клавиатура открыта (например, в приложении с WebView/compose-полем): показываем кнопку.
                        showBubble()
                    } else {
                        clearFocusedNode()
                    }
                }
                if (root != null) {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
        }
    }

    /**
     * Un champ est une cible de dictée valide s'il est :
     * - éditable et actif ;
     * - non « mot de passe » (flag `isPassword` ou variation password) ;
     * - non téléphone, non numérique, non date/heure.
     */
    private fun isValidEditableField(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEditable || !node.isEnabled || node.isPassword) return false

        val inputType = node.inputType
        val cls = inputType and InputType.TYPE_MASK_CLASS
        return when (cls) {
            InputType.TYPE_CLASS_TEXT -> {
                val variation = inputType and InputType.TYPE_MASK_VARIATION
                variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
                    variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
                    variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            }
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_DATETIME -> false
            else -> true
        }
    }

    private fun setFocusedNode(node: AccessibilityNodeInfo, shouldShow: Boolean = true) {
        if (focusedEditText != null && focusedEditText !== node) {
            focusedEditText?.recycle()
        }
        focusedEditText = node
        if (shouldShow) {
            showBubble()
        } else {
            hideBubble()
        }
    }

    private fun clearFocusedNode() {
        focusedEditText?.recycle()
        focusedEditText = null
        hideBubble()
    }

    override fun onInterrupt() {
        // Service passif : rien à faire.
    }

    /**
     * Capture le champ éditable actuellement focalisé comme cible de la dictée.
     * À appeler au démarrage de l'enregistrement.
     *
     * @return `true` si un champ valide a été capturé, `false` sinon.
     */
    fun captureFocusedField(): Boolean {
        val node = findCurrentEditableFocus() ?: return false
        if (!isValidEditableField(node)) return false

        capturedNode?.recycle()
        capturedNode = AccessibilityNodeInfo.obtain(node)
        capturedViewId = node.viewIdResourceName
        capturedWindowId = node.windowId
        capturedPackage = node.packageName?.toString()
        return true
    }

    private fun findCurrentEditableFocus(): AccessibilityNodeInfo? {
        focusedEditText?.let { if (isValidEditableField(it)) return it }
        val root = rootInActiveWindow ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return if (focused != null && isValidEditableField(focused)) focused else null
    }

    /**
     * Résout le nœud cible à utiliser pour l'insertion.
     *
     * - Si [capturedNode] est encore valide (refresh + éditable + non sensible),
     *   il est retourné tel quel.
     * - Sinon, on tente de retrouver le champ courant par identité (viewId + windowId).
     *   S'il est retrouvé, [capturedNode] est **remplacé** par une copie fraîche du champ
     *   courant, puis retourné (évite de coller dans un nœud obsolète).
     * - Sinon, retourne `null` (champ disparu, changé ou sécurisé).
     */
    private fun resolveTargetNode(): AccessibilityNodeInfo? {
        val node = capturedNode ?: return null
        return try {
            val refreshed = node.refresh()
            if (refreshed && isValidEditableField(node) && node.packageName?.toString() == capturedPackage) {
                node
            } else {
                val current = findCurrentEditableFocus()
                if (current != null && isValidEditableField(current) &&
                    capturedViewId != null && current.viewIdResourceName == capturedViewId &&
                    current.windowId == capturedWindowId
                ) {
                    // Remplace le nœud obsolète par une copie fraîche du champ courant.
                    capturedNode?.recycle()
                    capturedNode = AccessibilityNodeInfo.obtain(current)
                    capturedNode
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Insère [text] **au curseur** du champ capturé, sans écraser le contenu
     * existant. Android ne propose pas d'action d'accessibilité standard
     * « insérer au curseur » autre que `ACTION_PASTE` : on dépose donc le texte
     * dans le presse-papiers puis on colle. L'ancien presse-papiers est
     * sauvegardé puis restauré après un court délai.
     *
     * `ACTION_SET_TEXT` n'est **jamais** utilisé ici (il remplacerait tout le champ).
     */
    fun injectTextAtCursor(text: String): InjectionResult {
        val node = resolveTargetNode() ?: return InjectionResult.FIELD_INVALID

        // Recentre le focus sur le champ cible (le curseur peut avoir bougé).
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        val smartSpacing = (application as? DicteeApp)?.extPrefs?.smartSpacing ?: true
        val existingText = node.text
        val selStart = node.textSelectionStart
        val textBeforeCursor = if (existingText != null && selStart in 0..existingText.length) {
            existingText.subSequence(0, selStart)
        } else {
            existingText
        }
        val preparedText = SmartTextJoiner.prepareTextForInsertion(textBeforeCursor, text, smartSpacing)

        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // Only save previousClip when we are not already waiting to restore from a rapid previous paste.
        if (lastInsertedText == null) {
            previousClip = clipboard.primaryClip
        }
        lastInsertedText = preparedText
        clipboard.setPrimaryClip(ClipData.newPlainText("yoice", preparedText))

        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)

        scheduleClipboardRestore()

        return if (pasted) InjectionResult.SUCCESS else InjectionResult.FAILED
    }

    /**
     * Restaure l'ancien presse-papiers après 2,5 s, uniquement si le
     * presse-papiers contient encore notre texte (pour ne pas écraser une
     * copie faite par l'utilisateur entre-temps).
     */
    private fun scheduleClipboardRestore() {
        val restoreRunnable = Runnable {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val currentText = if (clipboard.primaryClip?.itemCount ?: 0 > 0) {
                clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            } else null
            if (currentText == lastInsertedText) {
                if (previousClip != null) {
                    clipboard.setPrimaryClip(previousClip!!)
                } else {
                    clipboard.clearPrimaryClip()
                }
            }
            previousClip = null
            lastInsertedText = null
        }
        mainHandler.removeCallbacksAndMessages(clipboardToken)
        mainHandler.postAtTime(restoreRunnable, clipboardToken, android.os.SystemClock.uptimeMillis() + 2500)
    }

    // --- Affichage / masquage de la bulle flottante ---

    private fun showBubble() {
        val bubble = FloatingBubbleService.instance
        if (bubble != null) {
            bubble.showBubble()
        } else {
            if (!android.provider.Settings.canDrawOverlays(this)) return
            val intent = Intent(this, FloatingBubbleService::class.java).apply {
                action = FloatingBubbleService.ACTION_SHOW
            }
            runCatching { ContextCompat.startForegroundService(this, intent) }
        }
    }

    private fun hideBubble() {
        FloatingBubbleService.instance?.hideBubble()
    }
}

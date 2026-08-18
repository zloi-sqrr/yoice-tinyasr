package com.dictee.selfhosted

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dictee.selfhosted.asr.ModelManager
import com.dictee.selfhosted.service.FloatingBubbleService
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.launch

/**
 * Écran principal, navigation par onglets (Accueil / Réglages) façon Wispr Flow.
 *
 * Accueil : compteur de mots mis en avant + historique récent.
 * Réglages : téléchargement du modèle vocal local (Parakeet TDT v3) et permissions.
 * Aucune connexion réseau requise pour dicter : tout tourne sur l'appareil.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var homeContent: View
    private lateinit var settingsContent: View
    private lateinit var wordCountBig: TextView
    private lateinit var dictationCountSmall: TextView
    private lateinit var historyContainer: LinearLayout

    private lateinit var modelStatusText: TextView
    private lateinit var modelProgress: ProgressBar
    private lateinit var downloadModelButton: Button

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        Toast.makeText(
            this,
            if (granted) "Permission micro accordée" else "Permission micro refusée",
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val app = application as DicteeApp

        homeContent = findViewById(R.id.home_content)
        settingsContent = findViewById(R.id.settings_content)
        wordCountBig = findViewById(R.id.word_count_big)
        dictationCountSmall = findViewById(R.id.dictation_count_small)
        historyContainer = findViewById(R.id.history_container)

        modelStatusText = findViewById(R.id.model_status_text)
        modelProgress = findViewById(R.id.model_progress)
        downloadModelButton = findViewById(R.id.download_model_button)
        val micButton: Button = findViewById(R.id.mic_button)
        val accessibilityButton: Button = findViewById(R.id.accessibility_button)
        val overlayButton: Button = findViewById(R.id.overlay_button)

        val bottomNav: BottomNavigationView = findViewById(R.id.bottom_nav)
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
                    true
                }
                else -> false
            }
        }

        downloadModelButton.setOnClickListener {
            lifecycleScope.launch { app.modelManager.downloadModel() }
        }

        lifecycleScope.launch {
            app.modelManager.downloadState.collect { state -> updateModelUi(state) }
        }

        micButton.setOnClickListener { requestMicPermission() }

        accessibilityButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        overlayButton.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        startBubbleServiceIfPermitted()
    }

    override fun onResume() {
        super.onResume()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestMicPermission()
        }
        (application as DicteeApp).modelManager.checkModelStatus()
        refreshHistory()
        // Retente au retour des réglages overlay (permission accordée entre-temps).
        startBubbleServiceIfPermitted()
    }

    /** Recharge le compteur de mots et les dernières dictées (appelé à chaque retour sur l'écran). */
    private fun refreshHistory() {
        val history = (application as DicteeApp).historyRepository
        val entries = history.getAll()
        wordCountBig.text = "${history.totalWordCount()} mots"
        dictationCountSmall.text = if (entries.isEmpty()) "Aucune dictée" else
            "${entries.size} dictée${if (entries.size > 1) "s" else ""}"

        historyContainer.removeAllViews()
        if (entries.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Aucune dictée pour l'instant."
                textSize = 13f
                setTextColor(0xFF888888.toInt())
            }
            historyContainer.addView(empty)
            return
        }
        val inflater = LayoutInflater.from(this)
        entries.take(15).forEach { entry ->
            val card = inflater.inflate(R.layout.history_item, historyContainer, false)
            card.findViewById<TextView>(R.id.history_item_timestamp).text =
                history.formatTimestamp(entry.timestampMs)
            card.findViewById<TextView>(R.id.history_item_text).text = entry.text
            card.findViewById<Button>(R.id.history_item_copy).setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("dictée", entry.text))
                Toast.makeText(this, "Copié", Toast.LENGTH_SHORT).show()
            }
            card.findViewById<Button>(R.id.history_item_delete).setOnClickListener {
                history.delete(entry.timestampMs)
                refreshHistory()
            }
            historyContainer.addView(card)
        }
    }

    private fun updateModelUi(state: ModelManager.DownloadState) {
        when (state) {
            is ModelManager.DownloadState.NotStarted -> {
                modelStatusText.text = "État : modèle non téléchargé"
                modelProgress.visibility = View.GONE
                downloadModelButton.isEnabled = true
                downloadModelButton.text = "Télécharger le modèle (~600 Mo)"
            }
            is ModelManager.DownloadState.Downloading -> {
                modelStatusText.text = "Téléchargement… ${state.progress}%"
                modelProgress.visibility = View.VISIBLE
                modelProgress.progress = state.progress
                downloadModelButton.isEnabled = false
                downloadModelButton.text = "Téléchargement en cours…"
            }
            is ModelManager.DownloadState.Copying -> {
                modelStatusText.text = "Copie… ${state.progress}%"
                modelProgress.visibility = View.VISIBLE
                modelProgress.progress = state.progress
                downloadModelButton.isEnabled = false
            }
            is ModelManager.DownloadState.Extracting -> {
                modelStatusText.text = "Extraction en cours…"
                downloadModelButton.isEnabled = false
            }
            is ModelManager.DownloadState.Ready -> {
                modelStatusText.text = "État : modèle prêt ✅"
                modelProgress.visibility = View.GONE
                downloadModelButton.isEnabled = true
                downloadModelButton.text = "Re-télécharger le modèle"
            }
            is ModelManager.DownloadState.Error -> {
                modelStatusText.text = "Erreur (${state.type}) : ${state.details ?: "voir logs"}"
                modelProgress.visibility = View.GONE
                downloadModelButton.isEnabled = true
                downloadModelButton.text = "Réessayer le téléchargement"
            }
        }
    }

    private fun requestMicPermission() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startBubbleServiceIfPermitted() {
        // Le service de bulle affiche une vue overlay (TYPE_APPLICATION_OVERLAY) :
        // sans la permission SYSTEM_ALERT_WINDOW, WindowManager.addView() lève une
        // SecurityException. Sur une install fraiche, cette permission n'est jamais
        // accordee par defaut : on ne demarre donc le service qu'une fois accordee.
        if (!Settings.canDrawOverlays(this)) return
        val intent = Intent(this, FloatingBubbleService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }
}

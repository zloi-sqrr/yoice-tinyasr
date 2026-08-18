package com.dictee.selfhosted

import android.app.Application
import com.dictee.selfhosted.asr.ModelManager
import com.dictee.selfhosted.asr.ParakeetRecognizer
import com.dictee.selfhosted.audio.AudioRecorderManager
import com.dictee.selfhosted.data.HistoryRepository

/**
 * Application principale.
 *
 * Joue le rôle de conteneur de dépendances (injection manuelle simple) :
 * les composants partagés (modèle vocal, audio) sont instanciés une seule
 * fois ici et accessibles via [DicteeApp].
 *
 * Reconnaissance vocale 100% locale (NVIDIA Parakeet TDT v3 via sherpa-onnx,
 * adapté de TranSlander) : plus de serveur, plus de clé API, plus de Tailscale
 * requis pour dicter.
 */
class DicteeApp : Application() {

    lateinit var modelManager: ModelManager
        private set
    lateinit var audioRecorder: AudioRecorderManager
        private set
    lateinit var historyRepository: HistoryRepository
        private set

    // Créé une seule fois, à la demande, une fois le modèle prêt (chargement ~1-2s).
    private var parakeetRecognizer: ParakeetRecognizer? = null

    override fun onCreate() {
        super.onCreate()
        modelManager = ModelManager(this)
        audioRecorder = AudioRecorderManager()
        historyRepository = HistoryRepository(this)
    }

    /**
     * Retourne le recognizer Parakeet, en l'initialisant au premier appel si le
     * modèle est prêt. Retourne `null` si le modèle n'est pas encore téléchargé.
     */
    fun getOrCreateRecognizer(): ParakeetRecognizer? {
        if (!modelManager.isModelReady()) return null
        var recognizer = parakeetRecognizer
        if (recognizer == null || !recognizer.isReady()) {
            recognizer = ParakeetRecognizer(modelManager.getModelPath())
            parakeetRecognizer = recognizer
        }
        return recognizer
    }
}

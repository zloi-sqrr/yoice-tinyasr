package com.dictee.selfhosted.asr

import android.util.Log
import com.dictee.selfhosted.audio.AudioRecorderManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File

/**
 * Reconnaissance vocale 100% locale via NVIDIA Parakeet TDT v3 (sherpa-onnx).
 *
 * Adapté de TranSlander (github.com/hatsch/TranSlander, Apache 2.0).
 * Modèle Parakeet TDT sous licence CC-BY-4.0 (NVIDIA), conversion ONNX par k2-fsa/sherpa-onnx.
 *
 * Décodage "greedy" (pas de beam search) : c'est ce qui rend l'inférence rapide,
 * même en mode batch (pas de streaming, tout l'audio est décodé en un seul passage
 * une fois l'enregistrement terminé).
 */
class ParakeetRecognizer(private val modelPath: String) {

    companion object {
        private const val TAG = "ParakeetRecognizer"
    }

    private var recognizer: OfflineRecognizer? = null

    init {
        initializeRecognizer()
    }

    private fun initializeRecognizer() {
        try {
            val modelDir = File(modelPath)
            if (!modelDir.exists()) {
                Log.e(TAG, "Dossier du modèle introuvable : $modelPath")
                return
            }

            val encoderPath = File(modelDir, "encoder.onnx").absolutePath
            val decoderPath = File(modelDir, "decoder.onnx").absolutePath
            val joinerPath = File(modelDir, "joiner.onnx").absolutePath
            val tokensPath = File(modelDir, "tokens.txt").absolutePath

            val transducerConfig = OfflineTransducerModelConfig(
                encoder = encoderPath,
                decoder = decoderPath,
                joiner = joinerPath
            )

            val modelConfig = OfflineModelConfig(
                transducer = transducerConfig,
                tokens = tokensPath,
                numThreads = 4,
                debug = false,
                provider = "cpu",
                modelType = "nemo_transducer"
            )

            val featureConfig = FeatureConfig(
                sampleRate = AudioRecorderManager.SAMPLE_RATE,
                featureDim = 80
            )

            val config = OfflineRecognizerConfig(
                featConfig = featureConfig,
                modelConfig = modelConfig,
                decodingMethod = "greedy_search"
            )

            recognizer = OfflineRecognizer(null, config)
            Log.i(TAG, "Recognizer Parakeet initialisé")
        } catch (e: Exception) {
            Log.e(TAG, "Échec d'initialisation du recognizer", e)
            recognizer = null
        }
    }

    /** Transcrit des échantillons PCM 16 kHz / 16 bits / mono en texte français. */
    fun transcribe(audioData: ShortArray): String? {
        val rec = recognizer ?: return null
        if (audioData.isEmpty()) return null

        var stream: com.k2fsa.sherpa.onnx.OfflineStream? = null
        return try {
            val floatSamples = FloatArray(audioData.size) { i -> audioData[i] / 32768.0f }

            stream = rec.createStream()
            stream.acceptWaveform(floatSamples, AudioRecorderManager.SAMPLE_RATE)
            rec.decode(stream)

            val result = rec.getResult(stream)
            result.text.trim().ifEmpty { null }
        } catch (e: Exception) {
            Log.e(TAG, "Échec de la transcription", e)
            null
        } finally {
            stream?.release()
        }
    }

    fun release() {
        recognizer?.release()
        recognizer = null
    }

    fun isReady(): Boolean = recognizer != null
}

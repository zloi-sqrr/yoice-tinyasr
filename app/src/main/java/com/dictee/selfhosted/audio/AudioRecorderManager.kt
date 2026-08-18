package com.dictee.selfhosted.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Enregistreur audio : une session = un tableau d'échantillons PCM 16 kHz / 16 bits / mono.
 *
 * Le microphone n'est actif qu'entre [start] et [stop] (ou [cancel]).
 * Tous les échantillons sont accumulés en mémoire pendant la session, puis [stop]
 * les retourne directement en `ShortArray` (format attendu par le moteur Parakeet/
 * sherpa-onnx en local — plus besoin d'encoder un fichier WAV depuis qu'il n'y a
 * plus d'envoi HTTP vers un serveur).
 */
class AudioRecorderManager {

    companion object {
        const val SAMPLE_RATE = 16000
    }

    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null

    // Accumulateur PCM brut, protégé par un verrou (écrit par le thread de lecture).
    private val pcmBuffer = ByteArrayOutputStream()
    private val bufferLock = Any()

    @Volatile
    private var isRecording = false

    private val _recordingState = MutableStateFlow(false)

    /** État d'enregistrement observable (`true` pendant une session). */
    val recordingState: StateFlow<Boolean> = _recordingState

    /**
     * Démarre une session d'enregistrement.
     *
     * @return `true` si l'enregistrement a démarré, `false` sinon
     *         (permission micro manquante, déjà en cours ou erreur d'initialisation).
     */
    @SuppressLint("MissingPermission")
    fun start(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (isRecording) return false

        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferSize <= 0) return false

        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBufferSize * 2
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }

        synchronized(bufferLock) { pcmBuffer.reset() }

        audioRecord = record
        record.startRecording()
        isRecording = true
        _recordingState.value = true

        recordingThread = Thread {
            val buffer = ByteArray(minBufferSize)
            while (isRecording) {
                val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
                if (read > 0) {
                    synchronized(bufferLock) { pcmBuffer.write(buffer, 0, read) }
                }
            }
        }.apply {
            name = "AudioRecorderThread"
            start()
        }

        return true
    }

    /**
     * Arrête la session et retourne les échantillons PCM accumulés.
     *
     * @return Les échantillons 16 kHz / 16 bits / mono, ou `null` si aucun son
     *         n'a été enregistré ou si aucune session n'était active.
     */
    fun stop(): ShortArray? {
        if (!isRecording) return null
        isRecording = false
        joinAndRelease()

        val pcm = synchronized(bufferLock) {
            val data = pcmBuffer.toByteArray()
            pcmBuffer.reset()
            data
        }
        if (pcm.isEmpty()) return null
        return bytesToShorts(pcm)
    }

    /** Annule la session en cours sans produire de résultat. */
    fun cancel() {
        if (!isRecording) return
        isRecording = false
        joinAndRelease()
        synchronized(bufferLock) { pcmBuffer.reset() }
    }

    private fun joinAndRelease() {
        try {
            recordingThread?.join(1000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        recordingThread = null

        audioRecord?.run {
            try {
                stop()
            } catch (_: IllegalStateException) {
                // L'enregistrement était déjà arrêté : rien à faire.
            }
            release()
        }
        audioRecord = null
        _recordingState.value = false
    }

    /** Convertit un tampon PCM 16 bits little-endian en tableau de Short. */
    private fun bytesToShorts(pcm: ByteArray): ShortArray {
        val shorts = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        return shorts
    }
}

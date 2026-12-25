package com.dictee.selfhosted

import android.app.Application
import com.dictee.selfhosted.asr.ModelManager
import com.dictee.selfhosted.asr.ParakeetRecognizer
import com.dictee.selfhosted.audio.AudioRecorderManager
import com.dictee.selfhosted.data.HistoryRepository
import com.dictee.selfhosted.ext.asr.AsrEngineType
import com.dictee.selfhosted.ext.asr.ParakeetEngineAdapter
import com.dictee.selfhosted.ext.asr.SpeechRecognizerEngine
import com.dictee.selfhosted.ext.asr.TinyAsrModelManager
import com.dictee.selfhosted.ext.asr.TinyAsrRecognizer
import com.dictee.selfhosted.ext.prefs.ExtPreferences
import com.dictee.selfhosted.ext.theme.ThemeRegistry

/**
 * Контейнер общих зависимостей приложения Yoice (TinyASR Edition).
 */
class DicteeApp : Application() {

    lateinit var modelManager: ModelManager
        private set
    lateinit var audioRecorder: AudioRecorderManager
        private set
    lateinit var historyRepository: HistoryRepository
        private set

    // Изолированные расширения (TinyASR, настройки, темы)
    lateinit var extPrefs: ExtPreferences
        private set
    lateinit var tinyAsrModelManager: TinyAsrModelManager
        private set
    lateinit var themeRegistry: ThemeRegistry
        private set

    private var parakeetRecognizer: ParakeetRecognizer? = null
    private var activeEngine: SpeechRecognizerEngine? = null
    private var activeEngineKey: String? = null
    private val engineLock = Any()

    override fun onCreate() {
        super.onCreate()
        modelManager = ModelManager(this)
        audioRecorder = AudioRecorderManager()
        historyRepository = HistoryRepository(this)
        extPrefs = ExtPreferences(this)
        tinyAsrModelManager = TinyAsrModelManager(this)
        themeRegistry = ThemeRegistry(this)
    }

    /** Совместимость со старым API Yoice (Parakeet). */
    fun getOrCreateRecognizer(): ParakeetRecognizer? {
        if (!modelManager.isModelReady()) return null
        var recognizer = parakeetRecognizer
        if (recognizer == null || !recognizer.isReady()) {
            recognizer = ParakeetRecognizer(modelManager.getModelPath())
            parakeetRecognizer = recognizer
        }
        return recognizer
    }

    /** Возвращает активный ASR-движок (TinyASR или Parakeet) с пересозданием при смене настроек. */
    fun getOrCreateActiveRecognizer(): SpeechRecognizerEngine? = synchronized(engineLock) {
        val type = AsrEngineType.fromId(extPrefs.engineType)
        when (type) {
            AsrEngineType.TINYASR -> {
                if (!tinyAsrModelManager.isModelReady()) return null
                val key = "tinyasr|${extPrefs.tinyAsrLangs}|${extPrefs.tinyAsrBeam}|${extPrefs.tinyAsrThreads}"
                val current = activeEngine
                if (current != null && activeEngineKey == key && current.isReady()) {
                    return current
                }
                releaseActiveEngineLocked()
                val engine = TinyAsrRecognizer(
                    modelDir = tinyAsrModelManager.getModelDir(),
                    langs = extPrefs.tinyAsrLangs,
                    beam = extPrefs.tinyAsrBeam,
                    requestedThreads = extPrefs.tinyAsrThreads
                )
                if (!engine.isReady()) {
                    engine.release()
                    return null
                }
                activeEngine = engine
                activeEngineKey = key
                engine
            }
            AsrEngineType.PARAKEET -> {
                if (!modelManager.isModelReady()) return null
                val key = "parakeet|${modelManager.getModelPath()}"
                val current = activeEngine
                if (current != null && activeEngineKey == key && current.isReady()) {
                    return current
                }
                releaseActiveEngineLocked()
                val parakeet = getOrCreateRecognizer() ?: return null
                val adapter = ParakeetEngineAdapter(parakeet)
                activeEngine = adapter
                activeEngineKey = key
                adapter
            }
        }
    }

    fun isActiveEngineModelReady(): Boolean = when (AsrEngineType.fromId(extPrefs.engineType)) {
        AsrEngineType.TINYASR -> tinyAsrModelManager.isModelReady()
        AsrEngineType.PARAKEET -> modelManager.isModelReady()
    }

    fun releaseActiveEngine() = synchronized(engineLock) {
        releaseActiveEngineLocked()
    }

    private fun releaseActiveEngineLocked() {
        try {
            activeEngine?.release()
        } catch (_: Exception) {
        }
        if (activeEngine is ParakeetEngineAdapter) {
            parakeetRecognizer = null
        }
        activeEngine = null
        activeEngineKey = null
    }
}

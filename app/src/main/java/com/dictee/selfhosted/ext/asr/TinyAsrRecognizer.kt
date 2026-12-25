package com.dictee.selfhosted.ext.asr

import android.os.Process
import android.util.Log
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class TinyAsrRecognizer(
    private val modelDir: File,
    langs: String = DEFAULT_LANGS,
    private val beam: Int = 4,
    private val requestedThreads: Int = 0
) : SpeechRecognizerEngine {

    private val langs: String = sanitizeLangs(langs)

    companion object {
        private const val TAG = "TinyAsrRecognizer"
        private const val WORKER_THREAD_NAME = "TinyAsrWorker"
        private const val DEFAULT_ASR_MODEL = "en-ru-uk.tzf"
        private const val VAD_MODEL = "silero_vad.onnx"
        private const val PARA_MODEL = "tinypar.tpar"
        private const val RELEASE_TIMEOUT_SECONDS = 2L
        const val DEFAULT_LANGS = "ru,en"
        private val ALLOWED_LANGS = setOf("ru", "en")

        /**
         * Нормализует список языков TinyASR: разрешены только `ru` и `en` (`uk` жёстко отключён).
         * При пустом/невалидном вводе возвращает `"ru,en"` (русский первый — приоритет).
         */
        fun sanitizeLangs(raw: String?): String {
            if (raw.isNullOrBlank()) return DEFAULT_LANGS
            val filtered = raw.split(',')
                .map { it.trim().lowercase() }
                .filter { it in ALLOWED_LANGS }
                .distinct()
            return if (filtered.isEmpty()) DEFAULT_LANGS else filtered.joinToString(",")
        }
    }

    override val engineType: AsrEngineType = AsrEngineType.TINYASR

    val activeConfigKey: String = "$langs|$beam|$requestedThreads|${modelDir.absolutePath}"

    private val released = AtomicBoolean(false)
    @Volatile private var handle: Long = 0L
    @Volatile private var ready: Boolean = false

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
            } catch (_: Throwable) {
                // Non-fatal on restricted environments
            }
            runnable.run()
        }, WORKER_THREAD_NAME).apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
        }
    }

    init {
        initializeOnWorker()
    }

    private fun initializeOnWorker() {
        try {
            val initFuture = executor.submit {
                try {
                    if (!TinyAsrNative.isAvailable) {
                        Log.e(TAG, "TinyASR JNI недоступен: ${TinyAsrNative.loadError}")
                        return@submit
                    }

                    if (!modelDir.isDirectory) {
                        Log.e(TAG, "Папка модели TinyASR не найдена: ${modelDir.absolutePath}")
                        return@submit
                    }

                    val bigCores = try {
                        TinyAsrNative.nativePinBigCores()
                    } catch (t: Throwable) {
                        Log.w(TAG, "Не удалось закрепить поток на больших ядрах", t)
                        1
                    }
                    Log.i(TAG, "Закрепление потока на больших ядрах: обнаружено $bigCores")

                    val asrFile = resolveAsrModelFile()
                    val vadFile = File(modelDir, VAD_MODEL)
                    val paraFile = File(modelDir, PARA_MODEL)

                    if (asrFile == null || !asrFile.isFile || asrFile.length() == 0L) {
                        Log.e(TAG, "Файл ASR-модели (.tzf) не найден в ${modelDir.absolutePath}")
                        return@submit
                    }
                    if (!vadFile.isFile || vadFile.length() == 0L) {
                        Log.e(TAG, "Файл VAD-модели ($VAD_MODEL) не найден в ${modelDir.absolutePath}")
                        return@submit
                    }

                    val asrBytes = asrFile.readBytes()
                    val vadBytes = vadFile.readBytes()
                    val paraBytes = if (paraFile.isFile && paraFile.length() > 0L) {
                        paraFile.readBytes()
                    } else {
                        null
                    }

                    val loadedHandle = TinyAsrNative.nativeLoad(asrBytes, vadBytes, paraBytes)
                    if (loadedHandle == 0L) {
                        Log.e(TAG, "nativeLoad вернул 0 для ${asrFile.name}")
                        return@submit
                    }

                    val effectiveThreads = if (requestedThreads > 0) {
                        requestedThreads
                    } else {
                        bigCores.coerceIn(1, 4)
                    }
                    TinyAsrNative.nativeSetThreads(loadedHandle, effectiveThreads)

                    val supportedLangs = try {
                        TinyAsrNative.nativeLanguages(loadedHandle)
                    } catch (_: Throwable) {
                        null
                    }

                    handle = loadedHandle
                    ready = true
                    Log.i(
                        TAG,
                        "TinyASR инициализирован: model=${asrFile.name}, langs=$langs, " +
                            "beam=$beam, threads=$effectiveThreads, para=${paraBytes != null}, " +
                            "supported=${supportedLangs ?: "n/a"}, nativeVer=${runCatching { TinyAsrNative.nativeVersion() }.getOrNull()}"
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "Ошибка инициализации TinyASR", t)
                    ready = false
                    handle = 0L
                }
            }
            initFuture.get()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Log.w(TAG, "Инициализация TinyASR прервана", e)
        } catch (e: ExecutionException) {
            Log.e(TAG, "Исключение во время инициализации TinyASR", e.cause ?: e)
        } catch (e: RejectedExecutionException) {
            Log.w(TAG, "Исполнитель TinyASR уже остановлен", e)
        }
    }

    private fun resolveAsrModelFile(): File? {
        val preferred = File(modelDir, DEFAULT_ASR_MODEL)
        if (preferred.isFile && preferred.length() > 0L) return preferred
        return modelDir.listFiles()
            ?.firstOrNull { it.isFile && it.name.endsWith(".tzf", ignoreCase = true) && it.length() > 0L }
    }

    override fun isReady(): Boolean = !released.get() && ready && handle != 0L

    override fun transcribe(audioData: ShortArray): String? {
        if (released.get() || !ready || audioData.isEmpty()) return null

        return try {
            executor.submit(Callable {
                val h = handle
                if (released.get() || h == 0L) return@Callable null

                val floats = FloatArray(audioData.size + 4800) // +0.3с тишины в начале для прогрева Silero VAD
                for (i in audioData.indices) {
                    floats[i + 4800] = audioData[i] / 32768.0f
                }
                val rawJson = TinyAsrNative.nativeTranscribe(h, floats, langs, beam)
                val formatted = TinyAsrTextFormatter.formatJsonPieces(rawJson)
                formatted.ifEmpty { null }
            }).get()
        } catch (e: RejectedExecutionException) {
            Log.w(TAG, "Задача распознавания отклонена: TinyASR освобождён")
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Log.w(TAG, "Распознавание TinyASR прервано", e)
            null
        } catch (e: ExecutionException) {
            Log.e(TAG, "Ошибка выполнения распознавания TinyASR", e.cause ?: e)
            null
        } catch (t: Throwable) {
            Log.e(TAG, "Непредвиденная ошибка TinyASR", t)
            null
        }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        ready = false

        try {
            executor.submit {
                val h = handle
                handle = 0L
                if (h != 0L) {
                    try {
                        TinyAsrNative.nativeFree(h)
                        Log.i(TAG, "Ресурсы TinyASR освобождены")
                    } catch (t: Throwable) {
                        Log.e(TAG, "Ошибка при освобождении native handle TinyASR", t)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // Executor already shutting down
        }

        executor.shutdown()
        try {
            if (!executor.awaitTermination(RELEASE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                executor.shutdownNow()
            }
        } catch (_: InterruptedException) {
            executor.shutdownNow()
            Thread.currentThread().interrupt()
        }
    }
}

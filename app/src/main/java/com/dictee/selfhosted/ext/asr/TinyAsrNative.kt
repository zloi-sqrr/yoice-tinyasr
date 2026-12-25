package com.dictee.selfhosted.ext.asr

import android.util.Log

object TinyAsrNative {
    private const val TAG = "TinyAsrNative"
    private const val LIB_NAME = "tinyasr_jni"

    val isAvailable: Boolean
    val loadError: String?

    init {
        var loaded = false
        var error: String? = null
        try {
            System.loadLibrary(LIB_NAME)
            loaded = true
            Log.i(TAG, "Библиотека lib$LIB_NAME.so успешно загружена")
        } catch (t: Throwable) {
            error = t.message ?: t::class.java.simpleName
            Log.e(TAG, "Не удалось загрузить lib$LIB_NAME.so: $error", t)
        }
        isAvailable = loaded
        loadError = error
    }

    external fun nativeVersion(): Int
    external fun nativeLoad(asr: ByteArray, vad: ByteArray, para: ByteArray?): Long
    external fun nativeFree(handle: Long)
    external fun nativePinBigCores(): Int
    external fun nativeSetThreads(handle: Long, threads: Int)
    external fun nativeLanguages(handle: Long): String?
    external fun nativeTranscribe(handle: Long, pcm: FloatArray, langs: String, beam: Int): String?
}

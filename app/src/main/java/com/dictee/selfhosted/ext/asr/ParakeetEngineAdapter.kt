package com.dictee.selfhosted.ext.asr

import com.dictee.selfhosted.asr.ParakeetRecognizer

class ParakeetEngineAdapter(
    private val delegate: ParakeetRecognizer
) : SpeechRecognizerEngine {

    constructor(modelPath: String) : this(ParakeetRecognizer(modelPath))

    override val engineType: AsrEngineType = AsrEngineType.PARAKEET

    override fun isReady(): Boolean = delegate.isReady()

    override fun transcribe(audioData: ShortArray): String? = delegate.transcribe(audioData)

    override fun release() = delegate.release()
}

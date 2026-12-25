package com.dictee.selfhosted.ext.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrRecognizerLangsTest {

    @Test
    fun defaultsToRussianPriorityWithEnglish() {
        assertEquals("ru,en", TinyAsrRecognizer.sanitizeLangs(null))
        assertEquals("ru,en", TinyAsrRecognizer.sanitizeLangs(""))
        assertEquals("ru,en", TinyAsrRecognizer.sanitizeLangs("   "))
        assertEquals("ru,en", TinyAsrRecognizer.sanitizeLangs("uk"))
        assertEquals("ru,en", TinyAsrRecognizer.sanitizeLangs("UK, de"))
    }

    @Test
    fun stripsUkrainianAndPreservesOrder() {
        assertEquals("ru,en", TinyAsrRecognizer.sanitizeLangs("ru,uk,en"))
        assertEquals("ru,en", TinyAsrRecognizer.sanitizeLangs("ru, uk, en, ru"))
        assertEquals("en", TinyAsrRecognizer.sanitizeLangs("en,uk"))
        assertEquals("ru", TinyAsrRecognizer.sanitizeLangs("ru,uk"))
        assertEquals("ru", TinyAsrRecognizer.sanitizeLangs("RU"))
        assertEquals("en", TinyAsrRecognizer.sanitizeLangs("EN"))
    }
}

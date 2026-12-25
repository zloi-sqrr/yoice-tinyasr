package com.dictee.selfhosted.ext.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrTextFormatterTest {

    @Test
    fun formatsNestedChunkArraysWithPunctuation() {
        val json = """[
            [{"text":"Привет","start":0.1,"end":0.4},{"text":",","start":0.4,"end":0.45,"join":true},{"text":"мир","start":0.5,"end":0.8},{"text":"!","start":0.8,"end":0.85}]
        ]"""
        assertEquals("Привет, мир!", TinyAsrTextFormatter.formatJsonPieces(json))
    }

    @Test
    fun formatsMultipleChunksAndParagraphBreaks() {
        val json = """[
            [{"text":"Первая","start":0.0,"end":0.3},{"text":"строка.","start":0.3,"end":0.6}],
            [{"text":"\n\n","start":0.7,"end":0.7,"join":true},{"text":"Второй","start":0.8,"end":1.1},{"text":"абзац","start":1.1,"end":1.4}]
        ]"""
        assertEquals("Первая строка.\n\nВторой абзац", TinyAsrTextFormatter.formatJsonPieces(json))
    }

    @Test
    fun formatsFlatWordArray() {
        val json = """[{"text":"Тест"},{"text":"распознавания"},{"text":"("},{"text":"русский"},{"text":")"}]"""
        assertEquals("Тест распознавания (русский)", TinyAsrTextFormatter.formatJsonPieces(json))
    }

    @Test
    fun handlesEmptyOrInvalidJson() {
        assertEquals("", TinyAsrTextFormatter.formatJsonPieces(null))
        assertEquals("", TinyAsrTextFormatter.formatJsonPieces(""))
        assertEquals("", TinyAsrTextFormatter.formatJsonPieces("[]"))
        assertEquals("", TinyAsrTextFormatter.formatJsonPieces("{broken"))
    }
}

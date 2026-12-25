package com.dictee.selfhosted.ext.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class SmartTextJoinerTest {

    @Test
    fun addsSpaceAfterExistingWord() {
        assertEquals(" мир", SmartTextJoiner.prepareTextForInsertion("Привет", "мир", true))
    }

    @Test
    fun doesNotAddSpaceAfterExistingSpace() {
        assertEquals("мир", SmartTextJoiner.prepareTextForInsertion("Привет ", "мир", true))
    }

    @Test
    fun doesNotAddSpaceBeforePunctuation() {
        assertEquals(",", SmartTextJoiner.prepareTextForInsertion("Привет", ",", true))
        assertEquals(".", SmartTextJoiner.prepareTextForInsertion("Привет", ".", true))
    }

    @Test
    fun preservesTextWhenDisabledOrEmptyBefore() {
        assertEquals("Привет", SmartTextJoiner.prepareTextForInsertion("", "Привет", true))
        assertEquals("Привет", SmartTextJoiner.prepareTextForInsertion(null, "Привет", true))
        assertEquals("мир", SmartTextJoiner.prepareTextForInsertion("Привет", "мир", false))
    }

    @Test
    fun doesNotAddSpaceAfterOpeningBracketOrNewline() {
        assertEquals("текст", SmartTextJoiner.prepareTextForInsertion("(", "текст", true))
        assertEquals("строка", SmartTextJoiner.prepareTextForInsertion("Первая\n", "строка", true))
    }
}

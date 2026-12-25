package com.dictee.selfhosted.ext.ime

object SmartTextJoiner {

    private val NO_SPACE_AFTER = setOf('(', '[', '{', '«', '"', '\'', '\n', '—', '-')
    private val NO_SPACE_BEFORE = setOf(',', '.', '!', '?', ':', ';', ')', ']', '}', '»')

    fun prepareTextForInsertion(
        textBeforeCursor: CharSequence?,
        newText: String,
        smartSpacing: Boolean
    ): String {
        if (newText.isEmpty() || !smartSpacing || textBeforeCursor.isNullOrEmpty()) {
            return newText
        }

        val lastChar = textBeforeCursor[textBeforeCursor.length - 1]
        val firstNewChar = newText[0]

        if (lastChar.isWhitespace()) {
            return if (lastChar == ' ') newText.trimStart(' ') else newText
        }
        if (lastChar in NO_SPACE_AFTER) {
            return newText
        }
        if (firstNewChar.isWhitespace() || firstNewChar in NO_SPACE_BEFORE) {
            return newText
        }

        return " $newText"
    }
}

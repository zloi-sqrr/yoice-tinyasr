package com.dictee.selfhosted.ext.asr

/**
 * Pure Kotlin formatter for TinyASR JSON output (no Android runtime dependency).
 *
 * Accepts either:
 *  - a JSON array of word-piece arrays: `[[{"text":"...","join":false}, ...], ...]`
 *  - a flat JSON array of word objects: `[{"text":"...","join":false}, ...]`
 */
object TinyAsrTextFormatter {

    private data class WordPiece(val text: String, val join: Boolean)

    private val NO_SPACE_BEFORE_CHARS = setOf(',', '.', '!', '?', ':', ';', ')', ']', '»')
    private val NO_SPACE_AFTER_CHARS = setOf('(', '[', '«', '\n')

    fun formatJsonPieces(jsonPieces: String?): String {
        if (jsonPieces.isNullOrBlank()) return ""
        val root = try {
            JsonParser(jsonPieces).parse()
        } catch (_: IllegalArgumentException) {
            return ""
        }

        val pieces = mutableListOf<WordPiece>()
        if (root !is List<*>) return ""

        for (item in root) {
            when (item) {
                is List<*> -> {
                    for (nested in item) {
                        extractWordPiece(nested)?.let(pieces::add)
                    }
                }
                is Map<*, *> -> {
                    extractWordPiece(item)?.let(pieces::add)
                }
            }
        }

        if (pieces.isEmpty()) return ""

        val sb = StringBuilder()
        for (piece in pieces) {
            val text = piece.text
            if (text.isEmpty()) continue

            val isNewline = text == "\n" || text == "\n\n"
            if (sb.isEmpty()) {
                if (!isNewline) {
                    sb.append(text)
                }
                continue
            }

            if (isNewline) {
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
                    sb.deleteCharAt(sb.length - 1)
                }
                sb.append(text)
                continue
            }

            val prevChar = sb[sb.length - 1]
            val firstChar = text[0]
            val skipSpace = piece.join ||
                firstChar in NO_SPACE_BEFORE_CHARS ||
                prevChar in NO_SPACE_AFTER_CHARS ||
                prevChar.isWhitespace() ||
                firstChar.isWhitespace()

            if (!skipSpace) {
                sb.append(' ')
            }
            sb.append(text)
        }

        return sb.toString().trim()
    }

    private fun extractWordPiece(node: Any?): WordPiece? {
        val obj = node as? Map<*, *> ?: return null
        val text = obj["text"] as? String ?: return null
        val join = obj["join"] as? Boolean ?: false
        return WordPiece(text = text, join = join)
    }

    /** Minimal RFC 8259 JSON parser so this class is JVM unit-testable without Android org.json stubs. */
    private class JsonParser(private val src: String) {
        private var pos = 0

        fun parse(): Any? {
            skipWhitespace()
            val value = parseValue()
            skipWhitespace()
            if (pos != src.length) {
                throw IllegalArgumentException("Unexpected trailing characters at $pos")
            }
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[pos]) {
                '[' -> parseArray()
                '{' -> parseObject()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '${src[pos]}' at $pos")
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw IllegalArgumentException("Expected string key at $pos")
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                        val esc = src[pos++]
                        when (esc) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid hex '$hex'")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                        }
                    }
                    else -> {
                        if (c < '\u0020') throw IllegalArgumentException("Unescaped control char at $pos")
                        sb.append(c)
                    }
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!src.startsWith(literal, pos)) {
                throw IllegalArgumentException("Expected '$literal' at $pos")
            }
            pos += literal.length
            return value
        }

        private fun parseNumber(): Double {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= src.length || !src[pos].isDigit()) {
                throw IllegalArgumentException("Invalid number at $pos")
            }
            if (src[pos] == '0') {
                pos++
            } else {
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && src[pos] == '.') {
                pos++
                if (pos >= src.length || !src[pos].isDigit()) {
                    throw IllegalArgumentException("Invalid fraction at $pos")
                }
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || !src[pos].isDigit()) {
                    throw IllegalArgumentException("Invalid exponent at $pos")
                }
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            return src.substring(start, pos).toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid number token")
        }

        private fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        private fun expect(ch: Char) {
            if (pos >= src.length || src[pos] != ch) {
                throw IllegalArgumentException("Expected '$ch' at $pos")
            }
            pos++
        }

        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'
    }
}

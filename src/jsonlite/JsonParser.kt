package jsonlite

/**
 * Parses a JSON string whose top-level value must be a JSON object (`{ ... }`).
 *
 * @param json Raw JSON text.
 * @param maxDepth Maximum allowed container nesting depth to prevent stack overflow.
 * @throws JsonParseException if the input is malformed, exceeds [maxDepth], or is not an object.
 */
fun parseJsonObject(json: String, maxDepth: Int = DEFAULT_MAX_DEPTH): JMMap {
    val value = JsonParser(json, maxDepth).parseRoot()
    return value as? JMMap
        ?: throw JsonParseException(
            "Expected top-level JSON object, got ${value?.let { it::class.simpleName } ?: "null"}",
            position = 0
        )
}

/**
 * Parses any valid JSON value (object, array, string, number, boolean, or `null`).
 *
 * @param json Raw JSON text.
 * @param maxDepth Maximum allowed container nesting depth to prevent stack overflow.
 * @throws JsonParseException if the input is malformed or exceeds [maxDepth].
 */
fun parseJsonAny(json: String, maxDepth: Int = DEFAULT_MAX_DEPTH): Any? =
    JsonParser(json, maxDepth).parseRoot()

private const val DEFAULT_MAX_DEPTH = 512

/**
 * Zero-dependency recursive-descent JSON parser following RFC 8259.
 */
private class JsonParser(
    private val src: String,
    private val maxDepth: Int
) {
    private var pos = 0
    private var depth = 0

    fun parseRoot(): Any? {
        skipWhitespace()
        val result = parseValue()
        skipWhitespace()
        if (pos != src.length) {
            fail("Unexpected trailing character '${src[pos]}'")
        }
        return result
    }

    private fun parseValue(): Any? {
        skipWhitespace()
        if (pos >= src.length) fail("Unexpected end of JSON input")

        return when (val ch = src[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> expectLiteral("true", true)
            'f' -> expectLiteral("false", false)
            'n' -> expectLiteral("null", null)
            '-', in '0'..'9' -> parseNumber()
            else -> fail("Unexpected character '$ch'")
        }
    }

    private fun parseObject(): JMMap {
        enterContainer()
        expect('{')
        skipWhitespace()

        val map: JMMap = LinkedHashMap()
        if (peek('}')) {
            pos++
            exitContainer()
            return map
        }

        while (true) {
            skipWhitespace()
            if (!peek('"')) fail("Expected string key")
            val key = parseString()
            skipWhitespace()
            expect(':')
            map[key] = parseValue()
            skipWhitespace()

            when {
                peek(',') -> pos++
                peek('}') -> {
                    pos++
                    exitContainer()
                    return map
                }
                else -> fail("Expected ',' or '}'")
            }
        }
    }

    private fun parseArray(): MutableList<Any?> {
        enterContainer()
        expect('[')
        skipWhitespace()

        val list = ArrayList<Any?>()
        if (peek(']')) {
            pos++
            exitContainer()
            return list
        }

        while (true) {
            list += parseValue()
            skipWhitespace()

            when {
                peek(',') -> pos++
                peek(']') -> {
                    pos++
                    exitContainer()
                    return list
                }
                else -> fail("Expected ',' or ']'")
            }
        }
    }

    private fun parseString(): String {
        expect('"')
        val sb = StringBuilder()

        while (pos < src.length) {
            val ch = src[pos++]
            when {
                ch == '"' -> return sb.toString()
                ch == '\\' -> sb.append(parseEscape())
                ch.code < 0x20 -> fail(
                    "Unescaped control character 0x${ch.code.toString(16).padStart(2, '0')} in string",
                    position = pos - 1
                )
                else -> sb.append(ch)
            }
        }
        fail("Unterminated JSON string")
    }

    private fun parseEscape(): Char {
        if (pos >= src.length) fail("Unterminated escape sequence")
        return when (val esc = src[pos++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> parseUnicodeEscape()
            else -> fail("Invalid escape '\\$esc'", position = pos - 1)
        }
    }

    private fun parseUnicodeEscape(): Char {
        if (pos + 4 > src.length) fail("Incomplete unicode escape")
        val hex = src.substring(pos, pos + 4)
        if (!hex.all(::isHexDigit)) {
            fail("Invalid unicode escape '\\u$hex'")
        }
        pos += 4
        return hex.toInt(16).toChar()
    }

    private fun parseNumber(): Number {
        val start = pos
        if (peek('-')) pos++

        // Integer part: single '0' or [1-9][0-9]*
        if (pos >= src.length) fail("Incomplete number")
        when (src[pos]) {
            '0' -> {
                pos++
                if (pos < src.length && src[pos] in '0'..'9') {
                    fail("Leading zeros are not allowed in JSON numbers")
                }
            }
            in '1'..'9' -> {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            else -> fail("Invalid number")
        }

        // Optional fractional part: '.' [0-9]+
        var isDecimal = false
        if (peek('.')) {
            isDecimal = true
            pos++
            val fracStart = pos
            while (pos < src.length && src[pos] in '0'..'9') pos++
            if (pos == fracStart) fail("Expected digit after decimal point")
        }

        // Optional exponent part: [eE] [+-]? [0-9]+
        if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
            isDecimal = true
            pos++
            if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
            val expStart = pos
            while (pos < src.length && src[pos] in '0'..'9') pos++
            if (pos == expStart) fail("Expected digit in exponent")
        }

        val token = src.substring(start, pos)
        return if (isDecimal) {
            token.toDoubleOrNull() ?: fail("Invalid decimal number '$token'", position = start)
        } else {
            token.toIntOrNull()
                ?: token.toLongOrNull()
                ?: token.toDoubleOrNull()
                ?: fail("Invalid integer '$token'", position = start)
        }
    }

    private fun expectLiteral(literal: String, value: Any?): Any? {
        if (!src.startsWith(literal, pos)) fail("Expected '$literal'")
        pos += literal.length
        return value
    }

    private fun expect(ch: Char) {
        if (pos >= src.length || src[pos] != ch) fail("Expected '$ch'")
        pos++
    }

    private fun peek(ch: Char): Boolean = pos < src.length && src[pos] == ch

    private fun skipWhitespace() {
        while (pos < src.length && isJsonWhitespace(src[pos])) pos++
    }

    private fun enterContainer() {
        depth++
        if (depth > maxDepth) fail("Maximum JSON nesting depth ($maxDepth) exceeded")
    }

    private fun exitContainer() {
        depth--
    }

    private fun fail(message: String, position: Int = pos): Nothing =
        throw JsonParseException(message, position)

    private fun isJsonWhitespace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r'

    private fun isHexDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
}

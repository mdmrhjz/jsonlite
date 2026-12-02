package jsonlite

/**
 * Parses a JSON string whose top-level value must be a JSON object (`{ ... }`).
 *
 * Accepts an optional leading UTF-8 BOM (`\uFEFF`). Uses an iterative heap-stack parser
 * so deep or hostile inputs never cause a `StackOverflowError`.
 *
 * @param json Raw JSON text.
 * @param options Parser configuration (max nesting depth, number precision mode, surrogate handling).
 * @throws JsonParseException if the input is malformed, exceeds `maxDepth`, or is not an object.
 */
@Suppress("UNCHECKED_CAST")
fun parseJsonObject(json: String, options: JsonParseOptions = JsonParseOptions()): JMMap {
    val value = JsonParser(json, options).parseRoot()
    return value as? JMMap
        ?: throw JsonParseException(
            "Expected top-level JSON object, got ${value?.let { it::class.simpleName } ?: "null"}",
            position = 0
        )
}

/** Convenience overload specifying only [maxDepth]. */
fun parseJsonObject(json: String, maxDepth: Int): JMMap =
    parseJsonObject(json, JsonParseOptions(maxDepth = maxDepth))

/**
 * Parses any valid JSON value (object, array, string, number, boolean, or `null`).
 *
 * Accepts an optional leading UTF-8 BOM (`\uFEFF`). Uses an iterative heap-stack parser
 * so deep or hostile inputs never cause a `StackOverflowError`.
 *
 * @param json Raw JSON text.
 * @param options Parser configuration (max nesting depth, number precision mode, surrogate handling).
 * @throws JsonParseException if the input is malformed or exceeds `maxDepth`.
 */
fun parseJsonAny(json: String, options: JsonParseOptions = JsonParseOptions()): Any? =
    JsonParser(json, options).parseRoot()

/** Convenience overload specifying only [maxDepth]. */
fun parseJsonAny(json: String, maxDepth: Int): Any? =
    parseJsonAny(json, JsonParseOptions(maxDepth = maxDepth))

private sealed interface ParseFrame {
    class ObjectFrame(val map: JMMap, var pendingKey: String) : ParseFrame
    class ArrayFrame(val list: MutableList<Any?>) : ParseFrame
}

/**
 * Iterative RFC 8259 JSON parser using an explicit heap stack (zero call-stack recursion).
 */
private class JsonParser(
    private val src: String,
    private val options: JsonParseOptions
) {
    private val effectiveMaxDepth = options.maxDepth.coerceAtMost(MAX_TRAVERSAL_DEPTH)
    private var pos = 0

    fun parseRoot(): Any? {
        if (options.maxDepth < 0) fail("maxDepth must be non-negative: ${options.maxDepth}")

        // RFC 8259 §8.1: implementations may ignore a leading UTF-8 BOM
        if (pos < src.length && src[pos] == '\uFEFF') pos++

        val stack = ArrayList<ParseFrame>()

        while (true) {
            skipWhitespace()
            if (pos >= src.length) fail("Unexpected end of JSON input")

            var hasValue = false
            var value: Any? = null

            when (val ch = src[pos]) {
                '{' -> {
                    if (stack.size >= effectiveMaxDepth) {
                        fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
                    }
                    pos++
                    skipWhitespace()
                    val map: JMMap = LinkedHashMap()
                    if (peek('}')) {
                        pos++
                        value = map
                        hasValue = true
                    } else {
                        if (!peek('"')) fail("Expected string key")
                        val key = parseString()
                        skipWhitespace()
                        expect(':')
                        stack += ParseFrame.ObjectFrame(map, key)
                    }
                }
                '[' -> {
                    if (stack.size >= effectiveMaxDepth) {
                        fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
                    }
                    pos++
                    skipWhitespace()
                    val list = ArrayList<Any?>()
                    if (peek(']')) {
                        pos++
                        value = list
                        hasValue = true
                    } else {
                        stack += ParseFrame.ArrayFrame(list)
                    }
                }
                '"' -> {
                    value = parseString()
                    hasValue = true
                }
                't' -> {
                    value = expectLiteral("true", true)
                    hasValue = true
                }
                'f' -> {
                    value = expectLiteral("false", false)
                    hasValue = true
                }
                'n' -> {
                    value = expectLiteral("null", null)
                    hasValue = true
                }
                '-', in '0'..'9' -> {
                    value = parseNumber()
                    hasValue = true
                }
                else -> fail("Unexpected character '$ch'")
            }

            if (!hasValue) continue

            // Deliver the completed value up the active container stack
            while (stack.isNotEmpty()) {
                when (val top = stack.last()) {
                    is ParseFrame.ObjectFrame -> {
                        top.map[top.pendingKey] = value
                        skipWhitespace()
                        when {
                            peek(',') -> {
                                pos++
                                skipWhitespace()
                                if (!peek('"')) fail("Expected string key")
                                top.pendingKey = parseString()
                                skipWhitespace()
                                expect(':')
                                break
                            }
                            peek('}') -> {
                                pos++
                                stack.removeAt(stack.lastIndex)
                                value = top.map
                            }
                            else -> fail("Expected ',' or '}'")
                        }
                    }
                    is ParseFrame.ArrayFrame -> {
                        top.list += value
                        skipWhitespace()
                        when {
                            peek(',') -> {
                                pos++
                                break
                            }
                            peek(']') -> {
                                pos++
                                stack.removeAt(stack.lastIndex)
                                value = top.list
                            }
                            else -> fail("Expected ',' or ']'")
                        }
                    }
                }
            }

            if (stack.isEmpty()) {
                skipWhitespace()
                if (pos != src.length) {
                    fail("Unexpected trailing character '${src[pos]}'")
                }
                return value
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
                ch == '\\' -> appendEscape(sb)
                ch.code < 0x20 -> fail(
                    "Unescaped control character 0x${ch.code.toString(16).padStart(2, '0')} in string",
                    position = pos - 1
                )
                else -> sb.append(ch)
            }
        }
        fail("Unterminated JSON string")
    }

    private fun appendEscape(sb: StringBuilder) {
        if (pos >= src.length) fail("Unterminated escape sequence")
        val escStart = pos - 1
        when (val esc = src[pos++]) {
            '"' -> sb.append('"')
            '\\' -> sb.append('\\')
            '/' -> sb.append('/')
            'b' -> sb.append('\b')
            'f' -> sb.append('\u000C')
            'n' -> sb.append('\n')
            'r' -> sb.append('\r')
            't' -> sb.append('\t')
            'u' -> appendUnicodeEscape(sb, escStart)
            else -> fail("Invalid escape '\\$esc'", position = pos - 1)
        }
    }

    /**
     * Parses a `\uXXXX` escape and validates UTF-16 surrogate pairs.
     *
     * Valid surrogate pairs (high `\uD800..DBFF` immediately followed by low `\uDC00..DFFF`)
     * are emitted together. Unpaired surrogates either throw [JsonParseException] when
     * `options.strictSurrogates` is `true`, or emit U+FFFD when `false`.
     */
    private fun appendUnicodeEscape(sb: StringBuilder, escStart: Int) {
        val unit = readHexCodeUnit()

        when {
            unit in '\uD800'..'\uDBFF' -> {
                if (pos + 2 <= src.length && src[pos] == '\\' && src[pos + 1] == 'u') {
                    val savedPos = pos
                    pos += 2
                    val low = readHexCodeUnit()
                    if (low in '\uDC00'..'\uDFFF') {
                        sb.append(unit)
                        sb.append(low)
                        return
                    }
                    // Second escape was not a low surrogate: rewind so it can be parsed normally if lenient
                    if (options.strictSurrogates) {
                        fail(
                            "Unpaired high surrogate '\\u${formatHex4(unit.code)}'",
                            position = escStart
                        )
                    }
                    pos = savedPos
                    sb.append('\uFFFD')
                } else {
                    if (options.strictSurrogates) {
                        fail(
                            "Unpaired high surrogate '\\u${formatHex4(unit.code)}'",
                            position = escStart
                        )
                    }
                    sb.append('\uFFFD')
                }
            }
            unit in '\uDC00'..'\uDFFF' -> {
                if (options.strictSurrogates) {
                    fail(
                        "Unpaired low surrogate '\\u${formatHex4(unit.code)}'",
                        position = escStart
                    )
                }
                sb.append('\uFFFD')
            }
            else -> sb.append(unit)
        }
    }

    private fun readHexCodeUnit(): Char {
        if (pos + 4 > src.length) fail("Incomplete unicode escape")
        val hex = src.substring(pos, pos + 4)
        if (!hex.all(::isHexDigit)) {
            fail("Invalid unicode escape '\\u$hex'")
        }
        pos += 4
        return Char(hex.toInt(16))
    }

    private fun parseNumber(): Any {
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
        if (!isDecimal) {
            // Preserve negative zero (-0) instead of silently collapsing to Int(0)
            if (token == "-0") return JsonNumber(token)
            return token.toIntOrNull()
                ?: token.toLongOrNull()
                ?: JsonNumber(token)
        }

        return when (options.numberMode) {
            NumberMode.EXACT -> JsonNumber(token)
            NumberMode.STANDARD -> {
                val d = token.toDoubleOrNull()
                    ?: fail("Invalid decimal number '$token'", position = start)
                when {
                    !d.isFinite() -> JsonNumber(token) // Double overflow
                    d == 0.0 && hasNonZeroMantissaDigit(token) -> JsonNumber(token) // Double underflow
                    else -> d
                }
            }
        }
    }

    private fun hasNonZeroMantissaDigit(token: String): Boolean {
        for (ch in token) {
            if (ch == 'e' || ch == 'E') break
            if (ch in '1'..'9') return true
        }
        return false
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

    private fun fail(message: String, position: Int = pos): Nothing =
        throw JsonParseException(message, position)

    private fun isJsonWhitespace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r'

    private fun isHexDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

    private fun formatHex4(code: Int): String =
        code.toString(16).uppercase().padStart(4, '0')
}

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

private const val LONG_MULT_MIN = Long.MIN_VALUE / 10L // -922337203685477580L
private const val KEY_CACHE_MASK = 127
private const val MAX_CACHED_KEY_LEN = 64

/**
 * Iterative RFC 8259 JSON parser using an explicit heap stack (zero call-stack recursion).
 */
private class JsonParser(
    private val src: String,
    private val options: JsonParseOptions
) {
    private val effectiveMaxDepth = options.maxDepth.coerceAtMost(MAX_TRAVERSAL_DEPTH)
    private val len = src.length
    private var pos = 0

    // Per-parse direct-mapped key table (lazy-allocated on first object): O(1) lookup, zero global retention.
    private var keyCache: Array<String?>? = null

    fun parseRoot(): Any? {
        if (options.maxDepth < 0) fail("maxDepth must be non-negative: ${options.maxDepth}")

        // RFC 8259 §8.1: implementations may ignore a leading UTF-8 BOM
        if (pos < len && src[pos] == '\uFEFF') pos++

        val stack = ArrayList<ParseFrame>()

        while (true) {
            skipWhitespace()
            if (pos >= len) fail("Unexpected end of JSON input")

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
                        val key = parseKey()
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
                                top.pendingKey = parseKey()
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
                if (pos != len) {
                    fail("Unexpected trailing character '${src[pos]}'")
                }
                return value
            }
        }
    }

    /**
     * Parses an object key using a direct-mapped per-parser cache so repeated keys across
     * arrays of objects reuse the exact same [String] instance with zero allocation.
     */
    private fun parseKey(): String {
        expect('"')
        val start = pos
        var hash = 0

        while (pos < len) {
            val ch = src[pos]
            if (ch == '"') {
                val keyLen = pos - start
                pos++
                if (keyLen == 0) return ""
                if (keyLen <= MAX_CACHED_KEY_LEN) {
                    val cache = keyCache ?: arrayOfNulls<String>(KEY_CACHE_MASK + 1).also { keyCache = it }
                    val slot = hash and KEY_CACHE_MASK
                    val cached = cache[slot]
                    if (cached != null && cached.length == keyLen && regionMatches(cached, start, keyLen)) {
                        return cached
                    }
                    val fresh = src.substring(start, start + keyLen)
                    cache[slot] = fresh
                    return fresh
                }
                return src.substring(start, start + keyLen)
            }
            if (ch == '\\') {
                val sb = StringBuilder((pos - start) + 16)
                if (pos > start) sb.append(src, start, pos)
                pos++ // consume '\'
                appendEscape(sb)
                return parseEscapedTail(sb)
            }
            if (ch.code < 0x20) {
                fail(
                    "Unescaped control character 0x${ch.code.toString(16).padStart(2, '0')} in string",
                    position = pos
                )
            }
            hash = 31 * hash + ch.code
            pos++
        }
        fail("Unterminated JSON string")
    }

    private fun regionMatches(candidate: String, srcStart: Int, count: Int): Boolean {
        for (i in 0 until count) {
            if (candidate[i] != src[srcStart + i]) return false
        }
        return true
    }

    /**
     * Fast-path string scanner: bulk-slices plain unescaped strings in a single `substring`
     * without allocating a `StringBuilder`, falling back only when an escape (`\`) is hit.
     */
    private fun parseString(): String {
        expect('"')
        val start = pos

        while (pos < len) {
            val ch = src[pos]
            if (ch == '"') {
                val res = if (pos == start) "" else src.substring(start, pos)
                pos++
                return res
            }
            if (ch == '\\') {
                val sb = StringBuilder((pos - start) + 16)
                if (pos > start) sb.append(src, start, pos)
                pos++ // consume '\'
                appendEscape(sb)
                return parseEscapedTail(sb)
            }
            if (ch.code < 0x20) {
                fail(
                    "Unescaped control character 0x${ch.code.toString(16).padStart(2, '0')} in string",
                    position = pos
                )
            }
            pos++
        }
        fail("Unterminated JSON string")
    }

    private fun parseEscapedTail(sb: StringBuilder): String {
        while (pos < len) {
            val runStart = pos
            while (pos < len) {
                val ch = src[pos]
                if (ch == '"' || ch == '\\' || ch.code < 0x20) break
                pos++
            }
            if (pos > runStart) sb.append(src, runStart, pos)
            if (pos >= len) break
            val ch = src[pos++]
            when {
                ch == '"' -> return sb.toString()
                ch == '\\' -> appendEscape(sb)
                else -> fail(
                    "Unescaped control character 0x${ch.code.toString(16).padStart(2, '0')} in string",
                    position = pos - 1
                )
            }
        }
        fail("Unterminated JSON string")
    }

    private fun appendEscape(sb: StringBuilder) {
        if (pos >= len) fail("Unterminated escape sequence")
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
                if (pos + 2 <= len && src[pos] == '\\' && src[pos + 1] == 'u') {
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

    /** Zero-allocation 4-hex-digit decoder for `\uXXXX` escapes. */
    private fun readHexCodeUnit(): Char {
        if (pos + 4 > len) fail("Incomplete unicode escape")
        val d0 = hexVal(src[pos])
        val d1 = hexVal(src[pos + 1])
        val d2 = hexVal(src[pos + 2])
        val d3 = hexVal(src[pos + 3])
        if (d0 < 0 || d1 < 0 || d2 < 0 || d3 < 0) {
            fail("Invalid unicode escape '\\u${src.substring(pos, pos + 4)}'")
        }
        pos += 4
        return Char((d0 shl 12) or (d1 shl 8) or (d2 shl 4) or d3)
    }

    private fun hexVal(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch.code - '0'.code
        in 'a'..'f' -> ch.code - 'a'.code + 10
        in 'A'..'F' -> ch.code - 'A'.code + 10
        else -> -1
    }

    /**
     * Zero-allocation integer fast path using negative accumulation (handles `Long.MIN_VALUE`
     * cleanly without overflow), falling back to substring slicing only for decimals, exponents,
     * `-0`, or >64-bit integers.
     */
    private fun parseNumber(): Any {
        val start = pos
        val isNeg = peek('-')
        if (isNeg) pos++

        if (pos >= len) fail("Incomplete number")
        var acc = 0L
        var overflow = false

        when (val first = src[pos]) {
            '0' -> {
                pos++
                if (pos < len && src[pos] in '0'..'9') {
                    fail("Leading zeros are not allowed in JSON numbers")
                }
            }
            in '1'..'9' -> {
                acc = -(first.code - '0'.code).toLong()
                pos++
                while (pos < len) {
                    val c = src[pos]
                    if (c !in '0'..'9') break
                    if (!overflow) {
                        val digit = (c.code - '0'.code).toLong()
                        if (acc < LONG_MULT_MIN || acc * 10L < Long.MIN_VALUE + digit) {
                            overflow = true
                        } else {
                            acc = acc * 10L - digit
                        }
                    }
                    pos++
                }
            }
            else -> fail("Invalid number")
        }

        // Optional fractional part: '.' [0-9]+
        var isDecimal = false
        if (pos < len && src[pos] == '.') {
            isDecimal = true
            pos++
            val fracStart = pos
            while (pos < len && src[pos] in '0'..'9') pos++
            if (pos == fracStart) fail("Expected digit after decimal point")
        }

        // Optional exponent part: [eE] [+-]? [0-9]+
        if (pos < len && (src[pos] == 'e' || src[pos] == 'E')) {
            isDecimal = true
            pos++
            if (pos < len && (src[pos] == '+' || src[pos] == '-')) pos++
            val expStart = pos
            while (pos < len && src[pos] in '0'..'9') pos++
            if (pos == expStart) fail("Expected digit in exponent")
        }

        if (!isDecimal) {
            if (isNeg && acc == 0L) return JsonNumber("-0")
            if (!overflow) {
                if (isNeg) {
                    return if (acc >= Int.MIN_VALUE.toLong()) acc.toInt() else acc
                } else if (acc != Long.MIN_VALUE) {
                    val positive = -acc
                    return if (positive <= Int.MAX_VALUE.toLong()) positive.toInt() else positive
                }
            }
            return JsonNumber(src.substring(start, pos))
        }

        val token = src.substring(start, pos)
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
        if (pos >= len || src[pos] != ch) fail("Expected '$ch'")
        pos++
    }

    private fun peek(ch: Char): Boolean = pos < len && src[pos] == ch

    private fun skipWhitespace() {
        while (pos < len) {
            val ch = src[pos]
            if (ch > ' ') return
            if (ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t') {
                pos++
            } else {
                return
            }
        }
    }

    private fun fail(message: String, position: Int = pos): Nothing =
        throw JsonParseException(message, position)

    private fun formatHex4(code: Int): String =
        code.toString(16).uppercase().padStart(4, '0')
}

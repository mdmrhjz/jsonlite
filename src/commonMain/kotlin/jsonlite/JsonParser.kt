package jsonlite

@Suppress("UNCHECKED_CAST")
internal fun parseJsonObjectImpl(json: String, options: JsonParseOptions): JMMap {
    val value = JsonParser(json, options).parseRoot()
    return value as? JMMap
        ?: throw JsonParseException(
            "Expected top-level JSON object, got ${value?.let { it::class.simpleName } ?: "null"}",
            position = 0
        )
}

@Suppress("UNCHECKED_CAST")
internal fun parseJsonArrayImpl(json: String, options: JsonParseOptions): MutableList<Any?> {
    val value = JsonParser(json, options).parseRoot()
    return value as? MutableList<Any?>
        ?: throw JsonParseException(
            "Expected top-level JSON array, got ${value?.let { it::class.simpleName } ?: "null"}",
            position = 0
        )
}

internal fun parseJsonAnyImpl(json: String, options: JsonParseOptions): Any? =
    JsonParser(json, options).parseRoot()

private sealed interface ParseFrame {
    class ObjectFrame(val map: JMMap, var pendingKey: String) : ParseFrame
    class ArrayFrame(val list: MutableList<Any?>) : ParseFrame
}

private const val SHALLOW_PARSE_DEPTH = 64
private const val LONG_MULT_MIN = Long.MIN_VALUE / 10L // -922337203685477580L
private const val KEY_BUCKET_MASK = 63 // 64 buckets x 2 ways = 128 slots
private const val MAX_CACHED_KEY_LEN = 64
private const val MAX_FAST_DOUBLE_SIG_DIGITS = 15

// All exact powers of 10 in IEEE 754 binary64 (5^22 < 2^53, so 10^0..10^22 have 0 rounding error)
private val POW10_DOUBLE = doubleArrayOf(
    1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7,
    1e8, 1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15,
    1e16, 1e17, 1e18, 1e19, 1e20, 1e21, 1e22
)

/**
 * Hybrid RFC 8259 JSON parser:
 * - Parses normal nesting depths (`< 64`) directly via tight recursive helpers (eliminating
 *   `ParseFrame` allocations and container state-machine dispatch).
 * - Seamlessly hands off to an explicit heap stack at depth `>= 64` so deeply nested or hostile
 *   documents never cause a `StackOverflowError`.
 */
private class JsonParser(
    private val src: String,
    private val options: JsonParseOptions
) {
    private val effectiveMaxDepth = options.maxDepth.coerceAtMost(MAX_TRAVERSAL_DEPTH)
    private val rejectDuplicateKeys = !options.allowDuplicateKeys
    private val len = src.length
    private var pos = 0

    // Per-parse 2-way set-associative key table (64 buckets x 2 ways, deferred until objectsSeen > 1
    // so single flat objects pay zero cache allocation or key hashing).
    private var objectsSeen = 0
    private var keyCache: Array<String?>? = null

    // Reusable per-parser buffer for escaped strings (lazy; null when no escapes are encountered).
    private var strBuf: StringBuilder? = null

    fun parseRoot(): Any? {
        if (options.maxDepth < 0) fail("maxDepth must be non-negative: ${options.maxDepth}")

        // RFC 8259 §8.1: implementations may ignore a leading UTF-8 BOM
        if (pos < len && src[pos] == '\uFEFF') pos++

        skipWhitespace()
        if (pos >= len) fail("Unexpected end of JSON input")

        val value = parseValueShallow(depth = 0)

        skipWhitespace()
        if (pos != len) {
            fail("Unexpected trailing character '${src[pos]}'")
        }
        return value
    }

    private fun parseValueShallow(depth: Int): Any? = when (val ch = src[pos]) {
        '{' -> {
            if (depth >= effectiveMaxDepth) {
                fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
            }
            if (depth >= SHALLOW_PARSE_DEPTH) parseContainerIterative(depth) else parseObjectShallow(depth)
        }
        '[' -> {
            if (depth >= effectiveMaxDepth) {
                fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
            }
            if (depth >= SHALLOW_PARSE_DEPTH) parseContainerIterative(depth) else parseArrayShallow(depth)
        }
        '"' -> parseString()
        't' -> expectTrue()
        'f' -> expectFalse()
        'n' -> expectNull()
        '-', in '0'..'9' -> parseNumber()
        else -> fail("Unexpected character '$ch'")
    }

    private fun parseObjectShallow(depth: Int): JMMap {
        pos++ // consume '{'
        skipWhitespace()
        if (pos < len && src[pos] == '}') {
            pos++
            return LinkedHashMap(0)
        }
        objectsSeen++
        val map: JMMap = LinkedHashMap()
        val childDepth = depth + 1

        while (true) {
            if (pos >= len || src[pos] != '"') fail("Expected string key")
            val keyStart = pos
            val key = parseKey()
            if (rejectDuplicateKeys && map.containsKey(key)) {
                fail("Duplicate JSON object key '$key'", position = keyStart)
            }
            skipWhitespace()
            expect(':')
            skipWhitespace()
            if (pos >= len) fail("Unexpected end of JSON input")
            map[key] = parseValueShallow(childDepth)
            skipWhitespace()
            if (pos >= len) fail("Expected ',' or '}'")
            when (src[pos]) {
                ',' -> {
                    pos++
                    skipWhitespace()
                }
                '}' -> {
                    pos++
                    return map
                }
                else -> fail("Expected ',' or '}'")
            }
        }
    }

    private fun parseArrayShallow(depth: Int): MutableList<Any?> {
        pos++ // consume '['
        skipWhitespace()
        if (pos < len && src[pos] == ']') {
            pos++
            return ArrayList(0)
        }
        val list = ArrayList<Any?>()
        val childDepth = depth + 1

        while (true) {
            if (pos >= len) fail("Unexpected end of JSON input")
            list.add(parseValueShallow(childDepth))
            skipWhitespace()
            if (pos >= len) fail("Expected ',' or ']'")
            when (src[pos]) {
                ',' -> {
                    pos++
                    skipWhitespace()
                }
                ']' -> {
                    pos++
                    return list
                }
                else -> fail("Expected ',' or ']'")
            }
        }
    }

    /**
     * Explicit heap-stack parser invoked only when container nesting reaches [SHALLOW_PARSE_DEPTH],
     * guaranteeing stack safety up to [effectiveMaxDepth].
     */
    private fun parseContainerIterative(baseDepth: Int): Any? {
        val stack = ArrayList<ParseFrame>()

        while (true) {
            skipWhitespace()
            if (pos >= len) fail("Unexpected end of JSON input")

            var hasValue = false
            var value: Any? = null

            when (val ch = src[pos]) {
                '{' -> {
                    if (baseDepth + stack.size >= effectiveMaxDepth) {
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
                        objectsSeen++
                        if (!peek('"')) fail("Expected string key")
                        val key = parseKey()
                        skipWhitespace()
                        expect(':')
                        stack += ParseFrame.ObjectFrame(map, key)
                    }
                }
                '[' -> {
                    if (baseDepth + stack.size >= effectiveMaxDepth) {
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
                    value = expectTrue()
                    hasValue = true
                }
                'f' -> {
                    value = expectFalse()
                    hasValue = true
                }
                'n' -> {
                    value = expectNull()
                    hasValue = true
                }
                '-', in '0'..'9' -> {
                    value = parseNumber()
                    hasValue = true
                }
                else -> fail("Unexpected character '$ch'")
            }

            if (!hasValue) continue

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
                                val keyStart = pos
                                val nextKey = parseKey()
                                if (rejectDuplicateKeys && top.map.containsKey(nextKey)) {
                                    fail("Duplicate JSON object key '$nextKey'", position = keyStart)
                                }
                                top.pendingKey = nextKey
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

            if (stack.isEmpty()) return value
        }
    }

    /**
     * Parses an object key using a 2-way set-associative per-parser cache so repeated keys across
     * arrays of objects reuse the exact same [String] instance with zero allocation.
     */
    private fun parseKey(): String {
        expect('"')
        val start = pos
        val useCache = objectsSeen > 1
        var hash = 0

        while (pos < len) {
            val ch = src[pos]
            if (ch == '"') {
                val keyLen = pos - start
                pos++
                if (keyLen == 0) return ""
                if (useCache && keyLen <= MAX_CACHED_KEY_LEN) {
                    val cache = keyCache ?: arrayOfNulls<String>((KEY_BUCKET_MASK + 1) shl 1).also { keyCache = it }
                    val base = (hash and KEY_BUCKET_MASK) shl 1
                    val w0 = cache[base]
                    if (w0 != null && w0.length == keyLen && regionMatches(w0, start, keyLen)) {
                        return w0
                    }
                    val w1 = cache[base + 1]
                    if (w1 != null && w1.length == keyLen && regionMatches(w1, start, keyLen)) {
                        return w1
                    }
                    val fresh = src.substring(start, start + keyLen)
                    cache[base + 1] = w0
                    cache[base] = fresh
                    return fresh
                }
                return src.substring(start, start + keyLen)
            }
            if (ch == '\\') {
                val sb = acquireStrBuf((pos - start) + 16)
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
            if (useCache) hash = 31 * hash + ch.code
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
                val sb = acquireStrBuf((pos - start) + 16)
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

    private fun acquireStrBuf(minCap: Int): StringBuilder =
        strBuf?.also { it.setLength(0) } ?: StringBuilder(maxOf(64, minCap)).also { strBuf = it }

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
     * Zero-allocation integer and bit-exact IEEE 754 `Double` fast path:
     * - Plain integers accumulate negatively (handling `Long.MIN_VALUE` cleanly) with zero substring slicing.
     * - Under [NumberMode.STANDARD], decimals/exponents with <=15 significant digits and net base-10
     *   exponent in `-22..22` compute via a single exact IEEE 754 multiply/divide (Clinger's theorem).
     * - Complex decimals, >15 significant digits, extreme exponents, `-0`, >64-bit integers, and
     *   [NumberMode.EXACT] decimals fall back to exact substring slicing.
     */
    private fun parseNumber(): Any {
        val start = pos
        val isNeg = peek('-')
        if (isNeg) pos++

        if (pos >= len) fail("Incomplete number")
        val intStart = pos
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

        // Fast exit for plain integers (keeps parseNumber small enough for JIT inlining)
        if (pos < len) {
            val next = src[pos]
            if (next == '.' || next == 'e' || next == 'E') {
                return parseDecimalNumber(start, intStart, isNeg, acc, overflow, hasDot = next == '.')
            }
        }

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

    /**
     * Out-of-line decimal & exponent parser using a bit-exact zero-allocation IEEE 754 `Double`
     * fast path (Clinger's theorem: <=15 significant digits and net exponent in `-22..22`).
     */
    private fun parseDecimalNumber(
        start: Int,
        intStart: Int,
        isNeg: Boolean,
        acc: Long,
        overflow: Boolean,
        hasDot: Boolean
    ): Any {
        var fastDoubleOk = options.numberMode == NumberMode.STANDARD
        var mantissa = 0L
        var sigDigits = 0
        if (fastDoubleOk && acc != 0L) {
            val intLen = pos - intStart
            if (!overflow && intLen <= MAX_FAST_DOUBLE_SIG_DIGITS) {
                mantissa = -acc
                sigDigits = intLen
            } else {
                fastDoubleOk = false
            }
        }

        // Optional fractional part: '.' [0-9]+
        var fracCount = 0
        if (hasDot) {
            pos++
            val fracStart = pos
            while (pos < len) {
                val c = src[pos]
                if (c !in '0'..'9') break
                if (fastDoubleOk) {
                    fracCount++
                    if (fracCount > 1000) {
                        fastDoubleOk = false
                    } else {
                        val d = c.code - '0'.code
                        if (mantissa == 0L) {
                            if (d != 0) {
                                mantissa = d.toLong()
                                sigDigits = 1
                            }
                        } else if (sigDigits < MAX_FAST_DOUBLE_SIG_DIGITS) {
                            mantissa = mantissa * 10L + d
                            sigDigits++
                        } else {
                            fastDoubleOk = false
                        }
                    }
                }
                pos++
            }
            if (pos == fracStart) fail("Expected digit after decimal point")
        }

        // Optional exponent part: [eE] [+-]? [0-9]+
        var expNeg = false
        var expVal = 0
        if (pos < len && (src[pos] == 'e' || src[pos] == 'E')) {
            pos++
            if (pos < len) {
                val signCh = src[pos]
                if (signCh == '-') {
                    expNeg = true
                    pos++
                } else if (signCh == '+') {
                    pos++
                }
            }
            val expStart = pos
            while (pos < len) {
                val c = src[pos]
                if (c !in '0'..'9') break
                if (fastDoubleOk) {
                    expVal = expVal * 10 + (c.code - '0'.code)
                    if (expVal > 1000) fastDoubleOk = false
                }
                pos++
            }
            if (pos == expStart) fail("Expected digit in exponent")
        }

        if (fastDoubleOk) {
            if (mantissa == 0L) {
                return if (isNeg) -0.0 else 0.0
            }
            val signedExp = if (expNeg) -expVal else expVal
            val netExp = signedExp - fracCount
            if (netExp in -22..22) {
                val absVal = when {
                    netExp > 0 -> mantissa.toDouble() * POW10_DOUBLE[netExp]
                    netExp < 0 -> mantissa.toDouble() / POW10_DOUBLE[-netExp]
                    else -> mantissa.toDouble()
                }
                return if (isNeg) -absVal else absVal
            }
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

    private fun expectTrue(): Boolean {
        if (pos + 4 > len || src[pos + 1] != 'r' || src[pos + 2] != 'u' || src[pos + 3] != 'e') {
            fail("Expected 'true'")
        }
        pos += 4
        return true
    }

    private fun expectFalse(): Boolean {
        if (pos + 5 > len || src[pos + 1] != 'a' || src[pos + 2] != 'l' || src[pos + 3] != 's' || src[pos + 4] != 'e') {
            fail("Expected 'false'")
        }
        pos += 5
        return false
    }

    private fun expectNull(): Any? {
        if (pos + 4 > len || src[pos + 1] != 'u' || src[pos + 2] != 'l' || src[pos + 3] != 'l') {
            fail("Expected 'null'")
        }
        pos += 4
        return null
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

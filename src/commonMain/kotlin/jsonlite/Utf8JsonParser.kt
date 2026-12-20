package jsonlite

@Suppress("UNCHECKED_CAST")
internal fun parseJsonObjectUtf8Impl(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    options: JsonParseOptions
): JMMap {
    checkUtf8SliceBounds(bytes, offset, length)
    val value = Utf8JsonParser(bytes, offset, length, options).parseRoot()
    return value as? JMMap
        ?: throw JsonParseException(
            "Expected top-level JSON object, got ${value?.let { it::class.simpleName } ?: "null"}",
            position = 0
        )
}

@Suppress("UNCHECKED_CAST")
internal fun parseJsonArrayUtf8Impl(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    options: JsonParseOptions
): MutableList<Any?> {
    checkUtf8SliceBounds(bytes, offset, length)
    val value = Utf8JsonParser(bytes, offset, length, options).parseRoot()
    return value as? MutableList<Any?>
        ?: throw JsonParseException(
            "Expected top-level JSON array, got ${value?.let { it::class.simpleName } ?: "null"}",
            position = 0
        )
}

internal fun parseJsonAnyUtf8Impl(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    options: JsonParseOptions
): Any? {
    checkUtf8SliceBounds(bytes, offset, length)
    return Utf8JsonParser(bytes, offset, length, options).parseRoot()
}

private fun checkUtf8SliceBounds(bytes: ByteArray, offset: Int, length: Int) {
    if (offset < 0 || length < 0 || offset > bytes.size - length) {
        throw IndexOutOfBoundsException(
            "Invalid ByteArray slice: offset=$offset, length=$length, size=${bytes.size}"
        )
    }
}

private sealed interface Utf8ParseFrame {
    class ObjectFrame(val map: JMMap, var pendingKey: String) : Utf8ParseFrame
    class ArrayFrame(val list: MutableList<Any?>) : Utf8ParseFrame
}

private const val UTF8_SHALLOW_PARSE_DEPTH = 64
private const val UTF8_LONG_MULT_MIN = Long.MIN_VALUE / 10L
private const val UTF8_KEY_BUCKET_MASK = 63 // 64 buckets x 2 ways = 128 slots
private const val UTF8_MAX_CACHED_KEY_LEN = 64
private const val UTF8_MAX_FAST_DOUBLE_SIG_DIGITS = 15

// All exact powers of 10 in IEEE 754 binary64 (5^22 < 2^53, so 10^0..10^22 have 0 rounding error)
private val UTF8_POW10_DOUBLE = doubleArrayOf(
    1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7,
    1e8, 1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15,
    1e16, 1e17, 1e18, 1e19, 1e20, 1e21, 1e22
)

/**
 * Hybrid RFC 8259 / RFC 3629 direct UTF-8 [ByteArray] JSON parser:
 * - Scans UTF-8 bytes directly in place (including pooled-buffer `(bytes, offset, length)` slices)
 *   with zero upfront full-payload decoding or UTF-16 contagion.
 * - Decodes pure-ASCII strings via `bytes.decodeToString(start, end, false)` in a single pass,
 *   and decodes non-ASCII or escaped strings inline using strict Unicode Table 3-7 / RFC 3629
 *   validation into a per-parser reusable `CharArray`.
 * - Defers the 128-slot key cache until `objectsSeen > 1` so single flat objects pay zero cache setup.
 * - Parses normal nesting depths (`< 64`) recursively and hands off seamlessly to an explicit heap
 *   stack at depth `>= 64` up to [effectiveMaxDepth].
 */
private class Utf8JsonParser(
    private val bytes: ByteArray,
    private val baseOffset: Int,
    length: Int,
    private val options: JsonParseOptions
) {
    private val effectiveMaxDepth = options.maxDepth.coerceAtMost(MAX_TRAVERSAL_DEPTH)
    private val rejectDuplicateKeys = !options.allowDuplicateKeys
    private val end = baseOffset + length
    private var pos = baseOffset

    // Deferred 2-way set-associative key cache: only allocated once objectsSeen > 1.
    private var objectsSeen = 0
    private var keyCache: Array<String?>? = null

    // Reusable per-parser char buffer for non-ASCII and escaped strings (lazy; null for pure ASCII).
    private var charBuf: CharArray? = null
    private var charLen: Int = 0

    fun parseRoot(): Any? {
        if (options.maxDepth < 0) fail("maxDepth must be non-negative: ${options.maxDepth}")

        // RFC 8259 §8.1: implementations may ignore a leading 3-byte UTF-8 BOM (EF BB BF)
        if (pos + 3 <= end &&
            bytes[pos] == 0xEF.toByte() &&
            bytes[pos + 1] == 0xBB.toByte() &&
            bytes[pos + 2] == 0xBF.toByte()
        ) {
            pos += 3
        }

        skipWhitespace()
        if (pos >= end) fail("Unexpected end of JSON input")

        val value = parseValueShallow(depth = 0)

        skipWhitespace()
        if (pos != end) {
            fail("Unexpected trailing byte ${formatByte(bytes[pos])}")
        }
        return value
    }

    private fun parseValueShallow(depth: Int): Any? = when (val b = bytes[pos].toInt()) {
        '{'.code -> {
            if (depth >= effectiveMaxDepth) {
                fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
            }
            if (depth >= UTF8_SHALLOW_PARSE_DEPTH) parseContainerIterative(depth) else parseObjectShallow(depth)
        }
        '['.code -> {
            if (depth >= effectiveMaxDepth) {
                fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
            }
            if (depth >= UTF8_SHALLOW_PARSE_DEPTH) parseContainerIterative(depth) else parseArrayShallow(depth)
        }
        '"'.code -> parseString()
        't'.code -> expectTrue()
        'f'.code -> expectFalse()
        'n'.code -> expectNull()
        '-'.code, in '0'.code..'9'.code -> parseNumber()
        else -> fail("Unexpected byte ${formatByte(bytes[pos])}")
    }

    private fun parseObjectShallow(depth: Int): JMMap {
        pos++ // consume '{'
        skipWhitespace()
        if (pos < end && bytes[pos] == '}'.code.toByte()) {
            pos++
            return LinkedHashMap(0)
        }
        objectsSeen++
        val map: JMMap = LinkedHashMap()
        val childDepth = depth + 1

        while (true) {
            if (pos >= end || bytes[pos] != '"'.code.toByte()) fail("Expected string key")
            val keyStart = pos
            val key = parseKey()
            if (rejectDuplicateKeys && map.containsKey(key)) {
                fail("Duplicate JSON object key '$key'", absPos = keyStart)
            }
            skipWhitespace()
            expect(':'.code.toByte(), ':')
            skipWhitespace()
            if (pos >= end) fail("Unexpected end of JSON input")
            map[key] = parseValueShallow(childDepth)
            skipWhitespace()
            if (pos >= end) fail("Expected ',' or '}'")
            when (bytes[pos].toInt()) {
                ','.code -> {
                    pos++
                    skipWhitespace()
                }
                '}'.code -> {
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
        if (pos < end && bytes[pos] == ']'.code.toByte()) {
            pos++
            return ArrayList(0)
        }
        val list = ArrayList<Any?>()
        val childDepth = depth + 1

        while (true) {
            if (pos >= end) fail("Unexpected end of JSON input")
            list.add(parseValueShallow(childDepth))
            skipWhitespace()
            if (pos >= end) fail("Expected ',' or ']'")
            when (bytes[pos].toInt()) {
                ','.code -> {
                    pos++
                    skipWhitespace()
                }
                ']'.code -> {
                    pos++
                    return list
                }
                else -> fail("Expected ',' or ']'")
            }
        }
    }

    /**
     * Explicit heap-stack parser invoked only when container nesting reaches [UTF8_SHALLOW_PARSE_DEPTH],
     * guaranteeing stack safety up to [effectiveMaxDepth].
     */
    private fun parseContainerIterative(baseDepth: Int): Any? {
        val stack = ArrayList<Utf8ParseFrame>()

        while (true) {
            skipWhitespace()
            if (pos >= end) fail("Unexpected end of JSON input")

            var hasValue = false
            var value: Any? = null

            when (bytes[pos].toInt()) {
                '{'.code -> {
                    if (baseDepth + stack.size >= effectiveMaxDepth) {
                        fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
                    }
                    pos++
                    skipWhitespace()
                    if (peek('}'.code.toByte())) {
                        pos++
                        value = LinkedHashMap<String, Any?>(0)
                        hasValue = true
                    } else {
                        objectsSeen++
                        if (!peek('"'.code.toByte())) fail("Expected string key")
                        val key = parseKey()
                        skipWhitespace()
                        expect(':'.code.toByte(), ':')
                        stack += Utf8ParseFrame.ObjectFrame(LinkedHashMap(), key)
                    }
                }
                '['.code -> {
                    if (baseDepth + stack.size >= effectiveMaxDepth) {
                        fail("Maximum JSON nesting depth ($effectiveMaxDepth) exceeded")
                    }
                    pos++
                    skipWhitespace()
                    if (peek(']'.code.toByte())) {
                        pos++
                        value = ArrayList<Any?>(0)
                        hasValue = true
                    } else {
                        stack += Utf8ParseFrame.ArrayFrame(ArrayList())
                    }
                }
                '"'.code -> {
                    value = parseString()
                    hasValue = true
                }
                't'.code -> {
                    value = expectTrue()
                    hasValue = true
                }
                'f'.code -> {
                    value = expectFalse()
                    hasValue = true
                }
                'n'.code -> {
                    value = expectNull()
                    hasValue = true
                }
                '-'.code, in '0'.code..'9'.code -> {
                    value = parseNumber()
                    hasValue = true
                }
                else -> fail("Unexpected byte ${formatByte(bytes[pos])}")
            }

            if (!hasValue) continue

            while (stack.isNotEmpty()) {
                when (val top = stack.last()) {
                    is Utf8ParseFrame.ObjectFrame -> {
                        top.map[top.pendingKey] = value
                        skipWhitespace()
                        when {
                            peek(','.code.toByte()) -> {
                                pos++
                                skipWhitespace()
                                if (!peek('"'.code.toByte())) fail("Expected string key")
                                val keyStart = pos
                                val nextKey = parseKey()
                                if (rejectDuplicateKeys && top.map.containsKey(nextKey)) {
                                    fail("Duplicate JSON object key '$nextKey'", absPos = keyStart)
                                }
                                top.pendingKey = nextKey
                                skipWhitespace()
                                expect(':'.code.toByte(), ':')
                                break
                            }
                            peek('}'.code.toByte()) -> {
                                pos++
                                stack.removeAt(stack.lastIndex)
                                value = top.map
                            }
                            else -> fail("Expected ',' or '}'")
                        }
                    }
                    is Utf8ParseFrame.ArrayFrame -> {
                        top.list += value
                        skipWhitespace()
                        when {
                            peek(','.code.toByte()) -> {
                                pos++
                                break
                            }
                            peek(']'.code.toByte()) -> {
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
     * Parses an object key. Defers the 2-way set-associative key cache until `objectsSeen > 1`,
     * and matches ASCII cache hits directly against [bytes] with zero `String` allocation.
     */
    private fun parseKey(): String {
        expect('"'.code.toByte(), '"')
        val start = pos
        val useCache = objectsSeen > 1
        var hash = 0

        while (pos < end) {
            val b = bytes[pos].toInt()
            if (b == '"'.code) {
                val keyLen = pos - start
                pos++
                if (keyLen == 0) return ""
                if (useCache && keyLen <= UTF8_MAX_CACHED_KEY_LEN) {
                    val cache = keyCache ?: arrayOfNulls<String>((UTF8_KEY_BUCKET_MASK + 1) shl 1).also {
                        keyCache = it
                    }
                    val base = (hash and UTF8_KEY_BUCKET_MASK) shl 1
                    val w0 = cache[base]
                    if (w0 != null && w0.length == keyLen && asciiRegionMatches(w0, start, keyLen)) {
                        return w0
                    }
                    val w1 = cache[base + 1]
                    if (w1 != null && w1.length == keyLen && asciiRegionMatches(w1, start, keyLen)) {
                        return w1
                    }
                    val fresh = bytes.decodeToString(start, start + keyLen, throwOnInvalidSequence = false)
                    cache[base + 1] = w0
                    cache[base] = fresh
                    return fresh
                }
                return bytes.decodeToString(start, start + keyLen, throwOnInvalidSequence = false)
            }
            if (b == '\\'.code || b < 0) {
                return parseStringSlow(start)
            }
            if (b < 0x20) {
                fail(
                    "Unescaped control character 0x${b.toString(16).padStart(2, '0')} in string",
                    absPos = pos
                )
            }
            if (useCache) hash = 31 * hash + b
            pos++
        }
        fail("Unterminated JSON string")
    }

    private fun asciiRegionMatches(candidate: String, srcStart: Int, count: Int): Boolean {
        var i = 0
        while (i < count) {
            if (candidate[i].code != bytes[srcStart + i].toInt()) return false
            i++
        }
        return true
    }

    /**
     * Fast-path UTF-8 string scanner: plain ASCII strings decode in one bulk slice via
     * `bytes.decodeToString(start, pos, false)`, while non-ASCII or escaped strings spill
     * to [parseStringSlow] for single-pass RFC 3629 inline decoding into [charBuf].
     */
    private fun parseString(): String {
        expect('"'.code.toByte(), '"')
        val start = pos

        while (pos < end) {
            val b = bytes[pos].toInt()
            if (b == '"'.code) {
                val res = if (pos == start) "" else bytes.decodeToString(start, pos, throwOnInvalidSequence = false)
                pos++
                return res
            }
            if (b == '\\'.code || b < 0) {
                return parseStringSlow(start)
            }
            if (b < 0x20) {
                fail(
                    "Unescaped control character 0x${b.toString(16).padStart(2, '0')} in string",
                    absPos = pos
                )
            }
            pos++
        }
        fail("Unterminated JSON string")
    }

    private fun ensureCharBuf(minCap: Int): CharArray {
        val existing = charBuf
        if (existing != null && existing.size >= minCap) return existing
        val newCap = if (existing == null) {
            maxOf(64, minCap)
        } else {
            val grown = existing.size + (existing.size ushr 1) + 16
            if (grown < 0 || grown < minCap) minCap else grown
        }
        val resized = if (existing == null) CharArray(newCap) else existing.copyOf(newCap)
        charBuf = resized
        return resized
    }

    private fun appendChar(c: Char) {
        val len = charLen
        var buf = charBuf
        if (buf == null || len >= buf.size) {
            buf = ensureCharBuf(len + 1)
        }
        buf[len] = c
        charLen = len + 1
    }

    /**
     * Single-pass decoder for escaped or non-ASCII UTF-8 strings using a per-parser reusable
     * `CharArray` ([charBuf]).
     */
    private fun parseStringSlow(asciiPrefixStart: Int): String {
        val prefixLen = pos - asciiPrefixStart
        var buf = ensureCharBuf(prefixLen + 32)
        var out = 0
        var i = asciiPrefixStart
        val prefixEnd = pos
        while (i < prefixEnd) {
            buf[out++] = Char(bytes[i++].toInt())
        }

        while (pos < end) {
            val b = bytes[pos].toInt()
            when {
                b == '"'.code -> {
                    pos++
                    return buf.concatToString(0, out)
                }
                b == '\\'.code -> {
                    pos++
                    charLen = out
                    appendEscape()
                    out = charLen
                    buf = charBuf!!
                }
                b < 0 -> {
                    if (out + 2 > buf.size) {
                        buf = ensureCharBuf(out + 32)
                    }
                    charLen = out
                    pos = decodeUtf8Into(buf, pos)
                    out = charLen
                }
                b < 0x20 -> {
                    fail(
                        "Unescaped control character 0x${b.toString(16).padStart(2, '0')} in string",
                        absPos = pos
                    )
                }
                else -> {
                    if (out >= buf.size) {
                        buf = ensureCharBuf(out + 32)
                    }
                    buf[out++] = Char(b)
                    pos++
                }
            }
        }
        fail("Unterminated JSON string")
    }

    /**
     * Strict RFC 3629 / Unicode Table 3-7 UTF-8 multi-byte validator and inline UTF-16 decoder
     * starting at [start] (where `bytes[start] < 0`), writing the decoded `Char` (or surrogate
     * pair) directly into [buf] at [charLen] (caller ensures at least 2 free slots) and returning
     * the byte index immediately after the sequence.
     *
     * Rejects overlong encodings (`0xC0`, `0xC1`, `0xE0 0x80..0x9F`, `0xF0 0x80..0x8F`),
     * UTF-16 surrogates (`0xED 0xA0..0xBF`), code points > `U+10FFFF` (`0xF4 0x90..0xBF`, `0xF5..0xFF`),
     * stray continuation bytes (`0x80..0xBF`), and truncated sequences.
     */
    private fun decodeUtf8Into(buf: CharArray, start: Int): Int {
        val b0 = bytes[start].toInt() and 0xFF
        return when {
            b0 in 0xC2..0xDF -> {
                if (start + 1 >= end) fail("Truncated UTF-8 sequence", absPos = start)
                val b1 = bytes[start + 1].toInt() and 0xFF
                if ((b1 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 1)
                buf[charLen++] = Char(((b0 and 0x1F) shl 6) or (b1 and 0x3F))
                start + 2
            }
            b0 == 0xE0 -> {
                if (start + 2 >= end) fail("Truncated UTF-8 sequence", absPos = start)
                val b1 = bytes[start + 1].toInt() and 0xFF
                val b2 = bytes[start + 2].toInt() and 0xFF
                if (b1 !in 0xA0..0xBF) fail("Overlong or invalid UTF-8 byte", absPos = start + 1)
                if ((b2 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 2)
                buf[charLen++] = Char(((b0 and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F))
                start + 3
            }
            b0 in 0xE1..0xEC || b0 in 0xEE..0xEF -> {
                if (start + 2 >= end) fail("Truncated UTF-8 sequence", absPos = start)
                val b1 = bytes[start + 1].toInt() and 0xFF
                val b2 = bytes[start + 2].toInt() and 0xFF
                if ((b1 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 1)
                if ((b2 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 2)
                buf[charLen++] = Char(((b0 and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F))
                start + 3
            }
            b0 == 0xED -> {
                if (start + 2 >= end) fail("Truncated UTF-8 sequence", absPos = start)
                val b1 = bytes[start + 1].toInt() and 0xFF
                val b2 = bytes[start + 2].toInt() and 0xFF
                if (b1 !in 0x80..0x9F) fail("Invalid UTF-8 surrogate byte", absPos = start + 1)
                if ((b2 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 2)
                buf[charLen++] = Char(((b0 and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F))
                start + 3
            }
            b0 == 0xF0 -> {
                if (start + 3 >= end) fail("Truncated UTF-8 sequence", absPos = start)
                val b1 = bytes[start + 1].toInt() and 0xFF
                val b2 = bytes[start + 2].toInt() and 0xFF
                val b3 = bytes[start + 3].toInt() and 0xFF
                if (b1 !in 0x90..0xBF) fail("Overlong or invalid UTF-8 byte", absPos = start + 1)
                if ((b2 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 2)
                if ((b3 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 3)
                val u = (((b0 and 0x07) shl 18) or ((b1 and 0x3F) shl 12) or ((b2 and 0x3F) shl 6) or (b3 and 0x3F)) - 0x10000
                val o = charLen
                buf[o] = Char(0xD800 + (u ushr 10))
                buf[o + 1] = Char(0xDC00 + (u and 0x3FF))
                charLen = o + 2
                start + 4
            }
            b0 in 0xF1..0xF3 -> {
                if (start + 3 >= end) fail("Truncated UTF-8 sequence", absPos = start)
                val b1 = bytes[start + 1].toInt() and 0xFF
                val b2 = bytes[start + 2].toInt() and 0xFF
                val b3 = bytes[start + 3].toInt() and 0xFF
                if ((b1 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 1)
                if ((b2 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 2)
                if ((b3 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 3)
                val u = (((b0 and 0x07) shl 18) or ((b1 and 0x3F) shl 12) or ((b2 and 0x3F) shl 6) or (b3 and 0x3F)) - 0x10000
                val o = charLen
                buf[o] = Char(0xD800 + (u ushr 10))
                buf[o + 1] = Char(0xDC00 + (u and 0x3FF))
                charLen = o + 2
                start + 4
            }
            b0 == 0xF4 -> {
                if (start + 3 >= end) fail("Truncated UTF-8 sequence", absPos = start)
                val b1 = bytes[start + 1].toInt() and 0xFF
                val b2 = bytes[start + 2].toInt() and 0xFF
                val b3 = bytes[start + 3].toInt() and 0xFF
                if (b1 !in 0x80..0x8F) fail("UTF-8 code point exceeds U+10FFFF", absPos = start + 1)
                if ((b2 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 2)
                if ((b3 and 0xC0) != 0x80) fail("Invalid UTF-8 continuation byte", absPos = start + 3)
                val u = (((b0 and 0x07) shl 18) or ((b1 and 0x3F) shl 12) or ((b2 and 0x3F) shl 6) or (b3 and 0x3F)) - 0x10000
                val o = charLen
                buf[o] = Char(0xD800 + (u ushr 10))
                buf[o + 1] = Char(0xDC00 + (u and 0x3FF))
                charLen = o + 2
                start + 4
            }
            else -> fail("Invalid UTF-8 lead byte ${formatByte(bytes[start])}", absPos = start)
        }
    }

    private fun appendEscape() {
        if (pos >= end) fail("Unterminated escape sequence")
        val escStart = pos - 1
        when (val esc = bytes[pos++].toInt()) {
            '"'.code -> appendChar('"')
            '\\'.code -> appendChar('\\')
            '/'.code -> appendChar('/')
            'b'.code -> appendChar('\b')
            'f'.code -> appendChar('\u000C')
            'n'.code -> appendChar('\n')
            'r'.code -> appendChar('\r')
            't'.code -> appendChar('\t')
            'u'.code -> appendUnicodeEscape(escStart)
            else -> {
                val u = esc and 0xFF
                val label = if (u in 0x20..0x7E) "'\\${Char(u)}'" else "byte 0x${u.toString(16).uppercase().padStart(2, '0')}"
                fail("Invalid escape $label", absPos = pos - 1)
            }
        }
    }

    private fun appendUnicodeEscape(escStart: Int) {
        val unit = readHexCodeUnit()

        when {
            unit in '\uD800'..'\uDBFF' -> {
                if (pos + 2 <= end && bytes[pos] == '\\'.code.toByte() && bytes[pos + 1] == 'u'.code.toByte()) {
                    val savedPos = pos
                    pos += 2
                    val low = readHexCodeUnit()
                    if (low in '\uDC00'..'\uDFFF') {
                        appendChar(unit)
                        appendChar(low)
                        return
                    }
                    if (options.strictSurrogates) {
                        fail(
                            "Unpaired high surrogate '\\u${formatHex4(unit.code)}'",
                            absPos = escStart
                        )
                    }
                    pos = savedPos
                    appendChar('\uFFFD')
                } else {
                    if (options.strictSurrogates) {
                        fail(
                            "Unpaired high surrogate '\\u${formatHex4(unit.code)}'",
                            absPos = escStart
                        )
                    }
                    appendChar('\uFFFD')
                }
            }
            unit in '\uDC00'..'\uDFFF' -> {
                if (options.strictSurrogates) {
                    fail(
                        "Unpaired low surrogate '\\u${formatHex4(unit.code)}'",
                        absPos = escStart
                    )
                }
                appendChar('\uFFFD')
            }
            else -> appendChar(unit)
        }
    }

    private fun readHexCodeUnit(): Char {
        if (pos + 4 > end) fail("Incomplete unicode escape")
        val d0 = hexVal(bytes[pos].toInt())
        val d1 = hexVal(bytes[pos + 1].toInt())
        val d2 = hexVal(bytes[pos + 2].toInt())
        val d3 = hexVal(bytes[pos + 3].toInt())
        if (d0 < 0 || d1 < 0 || d2 < 0 || d3 < 0) {
            fail("Invalid unicode escape")
        }
        pos += 4
        return Char((d0 shl 12) or (d1 shl 8) or (d2 shl 4) or d3)
    }

    private fun hexVal(b: Int): Int = when (b) {
        in '0'.code..'9'.code -> b - '0'.code
        in 'a'.code..'f'.code -> b - 'a'.code + 10
        in 'A'.code..'F'.code -> b - 'A'.code + 10
        else -> -1
    }

    /**
     * Zero-allocation integer and bit-exact IEEE 754 `Double` fast path mirroring [JsonParser].
     */
    private fun parseNumber(): Any {
        val start = pos
        val isNeg = peek('-'.code.toByte())
        if (isNeg) pos++

        if (pos >= end) fail("Incomplete number")
        val intStart = pos
        var acc = 0L
        var overflow = false

        when (val first = bytes[pos].toInt()) {
            '0'.code -> {
                pos++
                if (pos < end && bytes[pos].toInt() in '0'.code..'9'.code) {
                    fail("Leading zeros are not allowed in JSON numbers")
                }
            }
            in '1'.code..'9'.code -> {
                acc = -(first - '0'.code).toLong()
                pos++
                while (pos < end) {
                    val b = bytes[pos].toInt()
                    if (b !in '0'.code..'9'.code) break
                    if (!overflow) {
                        val digit = (b - '0'.code).toLong()
                        if (acc < UTF8_LONG_MULT_MIN || acc * 10L < Long.MIN_VALUE + digit) {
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

        if (pos < end) {
            val next = bytes[pos].toInt()
            if (next == '.'.code || next == 'e'.code || next == 'E'.code) {
                return parseDecimalNumber(start, intStart, isNeg, acc, overflow, hasDot = next == '.'.code)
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
        return JsonNumber(bytes.decodeToString(start, pos, throwOnInvalidSequence = false))
    }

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
            if (!overflow && intLen <= UTF8_MAX_FAST_DOUBLE_SIG_DIGITS) {
                mantissa = -acc
                sigDigits = intLen
            } else {
                fastDoubleOk = false
            }
        }

        var fracCount = 0
        if (hasDot) {
            pos++
            val fracStart = pos
            while (pos < end) {
                val b = bytes[pos].toInt()
                if (b !in '0'.code..'9'.code) break
                if (fastDoubleOk) {
                    fracCount++
                    if (fracCount > 1000) {
                        fastDoubleOk = false
                    } else {
                        val d = b - '0'.code
                        if (mantissa == 0L) {
                            if (d != 0) {
                                mantissa = d.toLong()
                                sigDigits = 1
                            }
                        } else if (sigDigits < UTF8_MAX_FAST_DOUBLE_SIG_DIGITS) {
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

        var expNeg = false
        var expVal = 0
        if (pos < end && (bytes[pos] == 'e'.code.toByte() || bytes[pos] == 'E'.code.toByte())) {
            pos++
            if (pos < end) {
                val signB = bytes[pos].toInt()
                if (signB == '-'.code) {
                    expNeg = true
                    pos++
                } else if (signB == '+'.code) {
                    pos++
                }
            }
            val expStart = pos
            while (pos < end) {
                val b = bytes[pos].toInt()
                if (b !in '0'.code..'9'.code) break
                if (fastDoubleOk) {
                    expVal = expVal * 10 + (b - '0'.code)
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
                    netExp > 0 -> mantissa.toDouble() * UTF8_POW10_DOUBLE[netExp]
                    netExp < 0 -> mantissa.toDouble() / UTF8_POW10_DOUBLE[-netExp]
                    else -> mantissa.toDouble()
                }
                return if (isNeg) -absVal else absVal
            }
        }

        val token = bytes.decodeToString(start, pos, throwOnInvalidSequence = false)
        return when (options.numberMode) {
            NumberMode.EXACT -> JsonNumber(token)
            NumberMode.STANDARD -> {
                val d = token.toDoubleOrNull()
                    ?: fail("Invalid decimal number '$token'", absPos = start)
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
        if (pos + 4 > end ||
            bytes[pos + 1] != 'r'.code.toByte() ||
            bytes[pos + 2] != 'u'.code.toByte() ||
            bytes[pos + 3] != 'e'.code.toByte()
        ) {
            fail("Expected 'true'")
        }
        pos += 4
        return true
    }

    private fun expectFalse(): Boolean {
        if (pos + 5 > end ||
            bytes[pos + 1] != 'a'.code.toByte() ||
            bytes[pos + 2] != 'l'.code.toByte() ||
            bytes[pos + 3] != 's'.code.toByte() ||
            bytes[pos + 4] != 'e'.code.toByte()
        ) {
            fail("Expected 'false'")
        }
        pos += 5
        return false
    }

    private fun expectNull(): Any? {
        if (pos + 4 > end ||
            bytes[pos + 1] != 'u'.code.toByte() ||
            bytes[pos + 2] != 'l'.code.toByte() ||
            bytes[pos + 3] != 'l'.code.toByte()
        ) {
            fail("Expected 'null'")
        }
        pos += 4
        return null
    }

    private fun expect(expected: Byte, label: Char) {
        if (pos >= end || bytes[pos] != expected) fail("Expected '$label'")
        pos++
    }

    private fun peek(expected: Byte): Boolean = pos < end && bytes[pos] == expected

    private fun skipWhitespace() {
        while (pos < end) {
            val b = bytes[pos].toInt()
            if (b > ' '.code || b < 0) return
            if (b == ' '.code || b == '\n'.code || b == '\r'.code || b == '\t'.code) {
                pos++
            } else {
                return
            }
        }
    }

    private fun fail(message: String, absPos: Int = pos): Nothing =
        throw JsonParseException(message, absPos - baseOffset)

    private fun formatByte(b: Byte): String {
        val u = b.toInt() and 0xFF
        return if (u in 0x20..0x7E) "'${Char(u)}'" else "0x${u.toString(16).uppercase().padStart(2, '0')}"
    }

    private fun formatHex4(code: Int): String =
        code.toString(16).uppercase().padStart(4, '0')
}

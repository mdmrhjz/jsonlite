package jsonlite

// -----------------------------------------------------------------------------
// Top-level direct UTF-8 ByteArray serialization extensions strictly on JMap,
// List<JMap>, Iterable<JMap>, and Sequence<JMap>
// (Use Json.stringifyToBytes / Json.stringifyLinesToBytes for Any? values)
// -----------------------------------------------------------------------------

/**
 * Serializes this JSON object directly into UTF-8 JSON bytes.
 *
 * Produces output byte-for-byte identical to `toJsonString(options).encodeToByteArray()`.
 *
 * @param options Formatting, key-ordering, and type-strictness options.
 * @throws JsonSerializeException if a non-finite [Double]/[Float], circular reference,
 * [MAX_TRAVERSAL_DEPTH] overflow, or unsupported value/key in strict mode is encountered.
 */
fun JMap.toJsonBytes(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): ByteArray = serializeJsonToUtf8Bytes(this, options)

/**
 * Serializes this list of JSON objects directly into a UTF-8 JSON array [ByteArray] without
 * allocating an intermediate [String].
 */
fun List<JMap>.toJsonBytes(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): ByteArray = serializeJsonToUtf8Bytes(this, options)

/**
 * Streams this sequence of JSON objects directly into a UTF-8 JSON array [ByteArray] without
 * allocating an intermediate list or [String].
 */
fun Sequence<JMap>.toJsonBytes(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): ByteArray = serializeJsonToUtf8Bytes(this, options)

/**
 * Serializes this iterable of JSON objects directly into UTF-8 NDJSON / JSON Lines bytes
 * separated by `'\n'` (without a trailing newline) without building an intermediate [String].
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent`
 * are ignored while `options.sortKeys` and `options.strictTypes` are honored.
 */
fun Iterable<JMap>.toJsonLinesBytes(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): ByteArray = serializeJsonLinesToUtf8Bytes(iterator(), options)

/**
 * Streams this sequence of JSON objects directly into UTF-8 NDJSON / JSON Lines bytes
 * separated by `'\n'` (without a trailing newline) without allocating an intermediate list or [String].
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
 */
fun Sequence<JMap>.toJsonLinesBytes(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): ByteArray = serializeJsonLinesToUtf8Bytes(iterator(), options)

/**
 * Streams this JSON object directly into [out] as UTF-8 chunks (up to 4 KB per callback) using a
 * single reused scratch buffer, without buffering the full payload in memory.
 *
 * **Buffer ownership:** The [ByteArray] passed to [out] is reused across flushes; consume or copy
 * `bytes[offset until offset + length]` synchronously and do not retain a reference to `bytes`.
 * Chunks are emitted incrementally; a mid-stream [JsonSerializeException] may leave partial output
 * emitted (use [toJsonBytes] for atomic output).
 *
 * @param options Formatting, key-ordering, and type-strictness options.
 * @param out Sink callback receiving `(bytes, offset, length)` UTF-8 chunks.
 * @throws JsonSerializeException if a non-finite [Double]/[Float], circular reference,
 * [MAX_TRAVERSAL_DEPTH] overflow, or unsupported value/key in strict mode is encountered.
 */
fun JMap.writeJsonBytesTo(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
    out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
) {
    writeJsonToUtf8Sink(this, options, out)
}

/**
 * Streams this list of JSON objects directly into [out] as UTF-8 JSON array chunks using a
 * single reused 4 KB scratch buffer.
 */
fun List<JMap>.writeJsonBytesTo(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
    out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
) {
    writeJsonToUtf8Sink(this, options, out)
}

/**
 * Streams this sequence of JSON objects directly into [out] as UTF-8 JSON array chunks without
 * materializing an intermediate list or buffering the full output in memory.
 */
fun Sequence<JMap>.writeJsonBytesTo(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
    out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
) {
    writeJsonToUtf8Sink(this, options, out)
}

/**
 * Streams this iterable of JSON objects directly into [out] as compact UTF-8 NDJSON / JSON Lines
 * separated by `'\n'` (without a trailing newline) using a single reused 4 KB scratch buffer.
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
 */
fun Iterable<JMap>.writeJsonLinesBytesTo(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
    out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
) {
    writeJsonLinesToUtf8Sink(iterator(), options, out)
}

/**
 * Streams this sequence of JSON objects directly into [out] as compact UTF-8 NDJSON / JSON Lines
 * separated by `'\n'` (without a trailing newline) using a single reused 4 KB scratch buffer,
 * enabling multi-GB NDJSON wire streaming with constant memory.
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
 */
fun Sequence<JMap>.writeJsonLinesBytesTo(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
    out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
) {
    writeJsonLinesToUtf8Sink(iterator(), options, out)
}

// -----------------------------------------------------------------------------
// Direct UTF-8 ByteArray Engine (Zero Intermediate String, Zero UTF-16 Inflation)
// -----------------------------------------------------------------------------

private const val UTF8_SHALLOW_SERIALIZE_DEPTH = 64
private const val UTF8_MAX_CACHED_INDENT_BYTES = 32
private const val UTF8_STREAM_BUFFER_SIZE = 4096

private val UTF8_HEX_BYTES = byteArrayOf(
    '0'.code.toByte(), '1'.code.toByte(), '2'.code.toByte(), '3'.code.toByte(),
    '4'.code.toByte(), '5'.code.toByte(), '6'.code.toByte(), '7'.code.toByte(),
    '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(), 'b'.code.toByte(),
    'c'.code.toByte(), 'd'.code.toByte(), 'e'.code.toByte(), 'f'.code.toByte()
)

private val DIGIT_TENS = ByteArray(100) { ('0'.code + it / 10).toByte() }
private val DIGIT_ONES = ByteArray(100) { ('0'.code + it % 10).toByte() }

private val BYTES_NULL = byteArrayOf('n'.code.toByte(), 'u'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte())
private val BYTES_TRUE = byteArrayOf('t'.code.toByte(), 'r'.code.toByte(), 'u'.code.toByte(), 'e'.code.toByte())
private val BYTES_FALSE = byteArrayOf('f'.code.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 's'.code.toByte(), 'e'.code.toByte())
private val BYTES_NEG_ZERO = byteArrayOf('-'.code.toByte(), '0'.code.toByte(), '.'.code.toByte(), '0'.code.toByte())
private val BYTES_INT_MIN = "-2147483648".encodeToByteArray()
private val BYTES_LONG_MIN = "-9223372036854775808".encodeToByteArray()
private val BYTES_EMPTY_OBJ = byteArrayOf('{'.code.toByte(), '}'.code.toByte())
private val BYTES_EMPTY_ARR = byteArrayOf('['.code.toByte(), ']'.code.toByte())
private val BYTES_COLON_SPACE = byteArrayOf(':'.code.toByte(), ' '.code.toByte())
private val BYTES_EMPTY = ByteArray(0)

internal fun serializeJsonToUtf8Bytes(
    root: Any?,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): ByteArray {
    val pretty = options.pretty
    val strictTypes = options.strictTypes
    val out = Utf8ByteBuffer(estimateInitialCapacity(root, pretty))
    if (!tryAppendScalarUtf8(root, out, strictTypes)) {
        ShallowUtf8Serializer(out, pretty, options.indent, options.sortKeys, strictTypes).writeContainer(root!!, depth = 0)
    }
    return out.toByteArray()
}

internal fun serializeJsonLinesToUtf8Bytes(
    iter: Iterator<*>,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): ByteArray {
    if (!iter.hasNext()) return BYTES_EMPTY
    val sortKeys = options.sortKeys
    val strictTypes = options.strictTypes
    val out = Utf8ByteBuffer(256)
    val serializer = ShallowUtf8Serializer(out, pretty = false, indent = "", sortKeys = sortKeys, strictTypes = strictTypes)
    var first = true
    while (iter.hasNext()) {
        if (first) first = false else out.appendByte('\n'.code.toByte())
        val item = iter.next()
        if (!tryAppendScalarUtf8(item, out, strictTypes)) {
            serializer.writeContainer(item!!, depth = 0)
        }
    }
    return out.toByteArray()
}

internal fun writeJsonToUtf8Sink(
    root: Any?,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
    sink: (ByteArray, Int, Int) -> Unit
) {
    val pretty = options.pretty
    val strictTypes = options.strictTypes
    val out = Utf8ByteBuffer(UTF8_STREAM_BUFFER_SIZE, flushTarget = sink)
    if (!tryAppendScalarUtf8(root, out, strictTypes)) {
        ShallowUtf8Serializer(out, pretty, options.indent, options.sortKeys, strictTypes).writeContainer(root!!, depth = 0)
    }
    out.finish()
}

internal fun writeJsonLinesToUtf8Sink(
    iter: Iterator<*>,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
    sink: (ByteArray, Int, Int) -> Unit
) {
    if (!iter.hasNext()) return
    val sortKeys = options.sortKeys
    val strictTypes = options.strictTypes
    val out = Utf8ByteBuffer(UTF8_STREAM_BUFFER_SIZE, flushTarget = sink)
    val serializer = ShallowUtf8Serializer(out, pretty = false, indent = "", sortKeys = sortKeys, strictTypes = strictTypes)
    var first = true
    while (iter.hasNext()) {
        if (first) first = false else out.appendByte('\n'.code.toByte())
        val item = iter.next()
        if (!tryAppendScalarUtf8(item, out, strictTypes)) {
            serializer.writeContainer(item!!, depth = 0)
        }
    }
    out.finish()
}

/**
 * Growable UTF-8 output buffer with direct zero-allocation writers for ASCII tokens,
 * 32/64-bit integers, finite floats, and RFC 8259 escaped UTF-8 strings.
 */
private class Utf8ByteBuffer(
    initialCapacity: Int,
    private val flushTarget: ((ByteArray, Int, Int) -> Unit)? = null
) {
    var buf: ByteArray = ByteArray(initialCapacity.coerceAtLeast(32))
    var pos: Int = 0
    private var floatBuf: StringBuilder? = null

    private fun flushBuffer() {
        val n = pos
        if (n > 0) {
            pos = 0
            flushTarget!!.invoke(buf, 0, n)
        }
    }

    fun finish() {
        if (flushTarget != null) flushBuffer()
    }

    fun ensureCapacity(needed: Int) {
        if (needed > buf.size - pos) growOrFlush(needed)
    }

    private fun growOrFlush(needed: Int) {
        if (flushTarget != null) {
            flushBuffer()
            if (needed <= buf.size) return
        }
        grow(needed)
    }

    private fun grow(needed: Int) {
        val cur = buf.size
        val minRequired = pos + needed
        if (minRequired < 0) {
            throw IllegalStateException("JSON UTF-8 output exceeds maximum ByteArray capacity")
        }
        val grown = cur + (cur ushr 1) + 16
        val newSize = if (grown < 0 || grown < minRequired) minRequired else grown
        buf = buf.copyOf(newSize)
    }

    fun toByteArray(): ByteArray = if (pos == buf.size) buf else buf.copyOf(pos)

    fun appendByte(b: Byte) {
        if (pos >= buf.size) growOrFlush(1)
        val p = pos
        buf[p] = b
        pos = p + 1
    }

    fun appendBytes(src: ByteArray) {
        val n = src.size
        if (n == 0) return
        if (n > buf.size - pos) {
            if (flushTarget != null && n > buf.size) {
                appendBytesChunked(src)
                return
            }
            growOrFlush(n)
        }
        val p = pos
        src.copyInto(buf, destinationOffset = p)
        pos = p + n
    }

    private fun appendBytesChunked(src: ByteArray) {
        var off = 0
        val total = src.size
        while (off < total) {
            val avail = buf.size - pos
            if (avail == 0) {
                flushBuffer()
                continue
            }
            val take = minOf(avail, total - off)
            src.copyInto(buf, destinationOffset = pos, startIndex = off, endIndex = off + take)
            pos += take
            off += take
            if (pos >= buf.size) flushBuffer()
        }
    }

    fun appendAsciiString(s: String) {
        val len = s.length
        if (len == 0) return
        if (len > buf.size - pos) {
            if (flushTarget != null && len > buf.size) {
                appendAsciiStringChunked(s)
                return
            }
            growOrFlush(len)
        }
        var p = pos
        val b = buf
        var i = 0
        while (i < len) {
            b[p++] = s[i++].code.toByte()
        }
        pos = p
    }

    private fun appendAsciiStringChunked(s: String) {
        var i = 0
        val len = s.length
        val b = buf
        val cap = b.size
        while (i < len) {
            if (pos >= cap) flushBuffer()
            var p = pos
            val end = minOf(len, i + (cap - p))
            while (i < end) {
                b[p++] = s[i++].code.toByte()
            }
            pos = p
        }
    }

    fun appendInt(value: Int) {
        if (value == Int.MIN_VALUE) {
            appendBytes(BYTES_INT_MIN)
            return
        }
        ensureCapacity(11)
        val b = buf
        var p = pos
        var v = value
        if (v < 0) {
            b[p++] = '-'.code.toByte()
            v = -v
        }
        if (v < 10) {
            b[p++] = ('0'.code + v).toByte()
            pos = p
            return
        }
        if (v < 100) {
            b[p++] = DIGIT_TENS[v]
            b[p++] = DIGIT_ONES[v]
            pos = p
            return
        }
        val digits = when {
            v < 10_000 -> if (v < 1_000) 3 else 4
            v < 1_000_000 -> if (v < 100_000) 5 else 6
            v < 100_000_000 -> if (v < 10_000_000) 7 else 8
            else -> if (v < 1_000_000_000) 9 else 10
        }
        var end = p + digits
        pos = end
        while (v >= 100) {
            val q = v / 100
            val r = v - q * 100
            v = q
            b[--end] = DIGIT_ONES[r]
            b[--end] = DIGIT_TENS[r]
        }
        if (v >= 10) {
            b[--end] = DIGIT_ONES[v]
            b[--end] = DIGIT_TENS[v]
        } else {
            b[--end] = ('0'.code + v).toByte()
        }
    }

    fun appendLong(value: Long) {
        if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
            appendInt(value.toInt())
            return
        }
        if (value == Long.MIN_VALUE) {
            appendBytes(BYTES_LONG_MIN)
            return
        }
        ensureCapacity(20)
        val b = buf
        var p = pos
        var v = value
        if (v < 0L) {
            b[p++] = '-'.code.toByte()
            v = -v
        }
        var digits = 10
        var threshold = 10_000_000_000L
        while (digits < 19 && v >= threshold) {
            digits++
            if (digits < 19) threshold *= 10L
        }
        var end = p + digits
        pos = end
        while (v >= 100L) {
            val q = v / 100L
            val r = (v - q * 100L).toInt()
            v = q
            b[--end] = DIGIT_ONES[r]
            b[--end] = DIGIT_TENS[r]
        }
        val rem = v.toInt()
        if (rem >= 10) {
            b[--end] = DIGIT_ONES[rem]
            b[--end] = DIGIT_TENS[rem]
        } else {
            b[--end] = ('0'.code + rem).toByte()
        }
    }

    /**
     * Appends a finite [Double] as ASCII bytes via a lazy reusable [StringBuilder] scratch buffer,
     * preserving `-0.0` and applying the Kotlin/Wasm 2.1.0 `±1e±k` lead-character workaround in place.
     */
    fun appendFiniteDouble(value: Double) {
        if (value == 0.0 && 1.0 / value < 0.0) {
            appendBytes(BYTES_NEG_ZERO)
            return
        }
        val sb = floatBuf?.also { it.setLength(0) } ?: StringBuilder(32).also { floatBuf = it }
        sb.append(value)
        fixMalformedWasmFloatInPlace(sb, 0)
        appendAsciiFromBuilder(sb)
    }

    /**
     * Appends a finite [Float] as ASCII bytes via a lazy reusable [StringBuilder] scratch buffer,
     * preserving `-0.0` and applying the Kotlin/Wasm 2.1.0 lead-character workaround in place.
     */
    fun appendFiniteFloat(value: Float) {
        if (value == 0.0f && 1.0f / value < 0.0f) {
            appendBytes(BYTES_NEG_ZERO)
            return
        }
        val sb = floatBuf?.also { it.setLength(0) } ?: StringBuilder(32).also { floatBuf = it }
        sb.append(value)
        fixMalformedWasmFloatInPlace(sb, 0)
        appendAsciiFromBuilder(sb)
    }

    private fun appendAsciiFromBuilder(sb: StringBuilder) {
        val len = sb.length
        if (len == 0) return
        ensureCapacity(len)
        var p = pos
        val b = buf
        var i = 0
        while (i < len) {
            b[p++] = sb[i++].code.toByte()
        }
        pos = p
    }

    /**
     * Directly writes [s] as a quoted, RFC 8259-escaped UTF-8 JSON string into [buf].
     *
     * Fast path reserves `s.length + 2` bytes once and streams pure unescaped ASCII bytes
     * without inner capacity checks; transitions cleanly to [appendEscapedStringSlow] on the
     * first escape sequence or non-ASCII code unit.
     */
    fun appendEscapedString(s: String) {
        val len = s.length
        if (len > buf.size - pos - 2) {
            if (flushTarget != null && len > buf.size - 2) {
                appendByte('"'.code.toByte())
                appendEscapedStringSlow(s, 0, len)
                return
            }
            growOrFlush(len + 2)
        }
        val b = buf
        var p = pos
        b[p++] = '"'.code.toByte()
        var i = 0
        while (i < len) {
            val c = s[i].code
            if (c < 0x80 && c >= 0x20 && c != 34 && c != 92) {
                b[p++] = c.toByte()
                i++
                continue
            }
            pos = p
            appendEscapedStringSlow(s, i, len)
            return
        }
        b[p++] = '"'.code.toByte()
        pos = p
    }

    private fun appendEscapedStringSlow(s: String, startIdx: Int, len: Int) {
        val hex = UTF8_HEX_BYTES
        var i = startIdx
        var b = buf
        var p = pos
        var limit = b.size - 7 // guarantees room for up to 6 bytes + closing quote

        while (i < len) {
            if (p > limit) {
                pos = p
                if (flushTarget != null) {
                    flushBuffer()
                    p = 0
                } else {
                    val rem = minOf(len - i, 4_194_304)
                    grow(rem + (rem ushr 1) + 7)
                    b = buf
                    limit = b.size - 7
                }
            }
            val c = s[i].code
            when {
                c < 0x80 -> {
                    if (c >= 0x20 && c != 34 && c != 92) {
                        b[p++] = c.toByte()
                    } else {
                        when (c) {
                            34 -> { b[p++] = '\\'.code.toByte(); b[p++] = '"'.code.toByte() }
                            92 -> { b[p++] = '\\'.code.toByte(); b[p++] = '\\'.code.toByte() }
                            8 -> { b[p++] = '\\'.code.toByte(); b[p++] = 'b'.code.toByte() }
                            12 -> { b[p++] = '\\'.code.toByte(); b[p++] = 'f'.code.toByte() }
                            10 -> { b[p++] = '\\'.code.toByte(); b[p++] = 'n'.code.toByte() }
                            13 -> { b[p++] = '\\'.code.toByte(); b[p++] = 'r'.code.toByte() }
                            9 -> { b[p++] = '\\'.code.toByte(); b[p++] = 't'.code.toByte() }
                            else -> {
                                b[p++] = '\\'.code.toByte()
                                b[p++] = 'u'.code.toByte()
                                b[p++] = '0'.code.toByte()
                                b[p++] = '0'.code.toByte()
                                b[p++] = hex[(c ushr 4) and 0xF]
                                b[p++] = hex[c and 0xF]
                            }
                        }
                    }
                    i++
                }
                c < 0x800 -> {
                    b[p++] = (0xC0 or (c ushr 6)).toByte()
                    b[p++] = (0x80 or (c and 0x3F)).toByte()
                    i++
                }
                (c and 0xF800) != 0xD800 -> {
                    b[p++] = (0xE0 or (c ushr 12)).toByte()
                    b[p++] = (0x80 or ((c ushr 6) and 0x3F)).toByte()
                    b[p++] = (0x80 or (c and 0x3F)).toByte()
                    i++
                }
                c <= 0xDBFF && i + 1 < len -> {
                    val low = s[i + 1].code
                    if (low in 0xDC00..0xDFFF) {
                        val cp = 0x10000 + ((c - 0xD800) shl 10) + (low - 0xDC00)
                        b[p++] = (0xF0 or (cp ushr 18)).toByte()
                        b[p++] = (0x80 or ((cp ushr 12) and 0x3F)).toByte()
                        b[p++] = (0x80 or ((cp ushr 6) and 0x3F)).toByte()
                        b[p++] = (0x80 or (cp and 0x3F)).toByte()
                        i += 2
                    } else {
                        b[p++] = '\\'.code.toByte()
                        b[p++] = 'u'.code.toByte()
                        b[p++] = hex[(c ushr 12) and 0xF]
                        b[p++] = hex[(c ushr 8) and 0xF]
                        b[p++] = hex[(c ushr 4) and 0xF]
                        b[p++] = hex[c and 0xF]
                        i++
                    }
                }
                else -> {
                    // Unpaired low surrogate or trailing unpaired high surrogate
                    b[p++] = '\\'.code.toByte()
                    b[p++] = 'u'.code.toByte()
                    b[p++] = hex[(c ushr 12) and 0xF]
                    b[p++] = hex[(c ushr 8) and 0xF]
                    b[p++] = hex[(c ushr 4) and 0xF]
                    b[p++] = hex[c and 0xF]
                    i++
                }
            }
        }

        if (p >= b.size) {
            pos = p
            growOrFlush(1)
            b = buf
            p = pos
        }
        b[p++] = '"'.code.toByte()
        pos = p
    }
}

/**
 * Non-capturing shallow UTF-8 serializer for depths `< 64`, handing off seamlessly to
 * [writeJsonUtf8Iterative] at depth `>= 64` with full cycle detection and [MAX_TRAVERSAL_DEPTH] guards.
 */
private class ShallowUtf8Serializer(
    private val out: Utf8ByteBuffer,
    private val pretty: Boolean,
    indent: String,
    private val sortKeys: Boolean,
    private val strictTypes: Boolean
) {
    private val indentBytes: ByteArray = if (pretty) indent.encodeToByteArray() else BYTES_EMPTY
    private var anc0: Any? = null
    private var anc1: Any? = null
    private var ancestors: Array<Any?>? = null
    private var indentCache: Array<ByteArray?>? = null
    private var maxCachedDepth: Int = 0

    private fun appendNewlineIndent(depth: Int) {
        if (indentBytes.size > UTF8_MAX_CACHED_INDENT_BYTES || depth > UTF8_SHALLOW_SERIALIZE_DEPTH) {
            out.appendByte('\n'.code.toByte())
            repeat(depth) { out.appendBytes(indentBytes) }
            return
        }
        val cache = indentCache ?: arrayOfNulls<ByteArray>(UTF8_SHALLOW_SERIALIZE_DEPTH + 1).also {
            it[0] = byteArrayOf('\n'.code.toByte())
            indentCache = it
        }
        var line = cache[depth]
        if (line == null) {
            var cur = cache[maxCachedDepth]!!
            val unitLen = indentBytes.size
            for (d in (maxCachedDepth + 1)..depth) {
                val next = ByteArray(cur.size + unitLen)
                cur.copyInto(next)
                indentBytes.copyInto(next, destinationOffset = cur.size)
                cache[d] = next
                cur = next
            }
            maxCachedDepth = depth
            line = cur
        }
        out.appendBytes(line)
    }

    private fun checkCycle(container: Any, depth: Int) {
        val arr = ancestors
        if (arr != null) {
            var i = 0
            while (i < depth) {
                if (arr[i] === container) {
                    throw JsonSerializeException("Circular reference detected during JSON serialization")
                }
                i++
            }
        } else {
            if (depth >= 1 && anc0 === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
            if (depth >= 2 && anc1 === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
        }
    }

    private fun pushAncestor(container: Any, depth: Int) {
        val arr = ancestors
        if (arr != null) {
            arr[depth] = container
        } else if (depth == 0) {
            anc0 = container
        } else if (depth == 1) {
            anc1 = container
        } else {
            val fresh = arrayOfNulls<Any>(UTF8_SHALLOW_SERIALIZE_DEPTH)
            fresh[0] = anc0
            fresh[1] = anc1
            fresh[2] = container
            ancestors = fresh
        }
    }

    private fun popAncestor(depth: Int) {
        val arr = ancestors
        if (arr != null) {
            arr[depth] = null
        } else if (depth == 0) {
            anc0 = null
        } else if (depth == 1) {
            anc1 = null
        }
    }

    private fun writeValue(value: Any?, depth: Int) {
        if (!tryAppendScalarUtf8(value, out, strictTypes)) {
            writeContainer(value!!, depth)
        }
    }

    fun writeContainer(value: Any, depth: Int) {
        if (depth >= UTF8_SHALLOW_SERIALIZE_DEPTH) {
            writeJsonUtf8Iterative(value, out, pretty, indentBytes, sortKeys, strictTypes, ancestors!!, baseDepth = depth)
            return
        }
        when (value) {
            is Map<*, *> -> if (sortKeys && value.size > 1) writeMapSorted(value, depth) else writeMap(value, depth)
            is List<*> -> writeList(value, depth)
            is Sequence<*> -> writeIterableLike(value, value.iterator(), depth)
            is Iterable<*> -> writeIterableLike(value, value.iterator(), depth)
            is Array<*> -> writeObjectArray(value, depth)
            is IntArray -> writePrimitiveArray(value.size, depth) { out.appendInt(value[it]) }
            is LongArray -> writePrimitiveArray(value.size, depth) { out.appendLong(value[it]) }
            is DoubleArray -> writePrimitiveArray(value.size, depth) {
                val d = value[it]
                if (!d.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Double: $d")
                out.appendFiniteDouble(d)
            }
            is FloatArray -> writePrimitiveArray(value.size, depth) {
                val f = value[it]
                if (!f.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Float: $f")
                out.appendFiniteFloat(f)
            }
            is BooleanArray -> writePrimitiveArray(value.size, depth) {
                out.appendBytes(if (value[it]) BYTES_TRUE else BYTES_FALSE)
            }
            is ByteArray -> writePrimitiveArray(value.size, depth) { out.appendInt(value[it].toInt()) }
            is ShortArray -> writePrimitiveArray(value.size, depth) { out.appendInt(value[it].toInt()) }
            is CharArray -> writePrimitiveArray(value.size, depth) { out.appendEscapedString(value[it].toString()) }
            else -> {
                if (strictTypes) throwUnsupportedStrictValue(value)
                out.appendEscapedString(value.toString())
            }
        }
    }

    private fun writeMap(map: Map<*, *>, depth: Int) {
        checkCycle(map, depth)
        pushAncestor(map, depth)
        var count = 0
        val childDepth = depth + 1
        val buf = out
        val isPretty = pretty
        val strict = strictTypes

        for (entry in map.entries) {
            val rawKey = entry.key
            val keyStr = if (rawKey is String) rawKey else resolveNonStringMapKey(rawKey, strict) ?: continue
            buf.appendByte(if (count == 0) '{'.code.toByte() else ','.code.toByte())
            count++
            if (isPretty) appendNewlineIndent(childDepth)
            buf.appendEscapedString(keyStr)
            if (isPretty) buf.appendBytes(BYTES_COLON_SPACE) else buf.appendByte(':'.code.toByte())
            val v = entry.value
            if (!tryAppendScalarUtf8(v, buf, strict)) writeContainer(v!!, childDepth)
        }
        popAncestor(depth)
        if (count == 0) {
            buf.appendBytes(BYTES_EMPTY_OBJ)
        } else {
            if (isPretty) appendNewlineIndent(depth)
            buf.appendByte('}'.code.toByte())
        }
    }

    private fun writeMapSorted(map: Map<*, *>, depth: Int) {
        checkCycle(map, depth)
        pushAncestor(map, depth)
        val strict = strictTypes
        val sorted = sortedMapEntries(map, strict)
        var count = 0
        val childDepth = depth + 1
        val buf = out
        val isPretty = pretty

        var i = 0
        val n = sorted.size
        while (i < n) {
            val entry = sorted[i++]
            val rawKey = entry.key ?: continue
            buf.appendByte(if (count == 0) '{'.code.toByte() else ','.code.toByte())
            count++
            if (isPretty) appendNewlineIndent(childDepth)
            val keyStr = if (rawKey is String) rawKey else rawKey.toString()
            buf.appendEscapedString(keyStr)
            if (isPretty) buf.appendBytes(BYTES_COLON_SPACE) else buf.appendByte(':'.code.toByte())
            val v = entry.value
            if (!tryAppendScalarUtf8(v, buf, strict)) writeContainer(v!!, childDepth)
        }
        popAncestor(depth)
        if (count == 0) {
            buf.appendBytes(BYTES_EMPTY_OBJ)
        } else {
            if (isPretty) appendNewlineIndent(depth)
            buf.appendByte('}'.code.toByte())
        }
    }

    private fun writeList(list: List<*>, depth: Int) {
        checkCycle(list, depth)
        if (list is ArrayList<*>) {
            val size = list.size
            if (size == 0) {
                out.appendBytes(BYTES_EMPTY_ARR)
                return
            }
            pushAncestor(list, depth)
            out.appendByte('['.code.toByte())
            val childDepth = depth + 1
            var i = 0
            while (i < size) {
                if (i > 0) out.appendByte(','.code.toByte())
                if (pretty) appendNewlineIndent(childDepth)
                writeValue(list[i], childDepth)
                i++
            }
            popAncestor(depth)
            if (pretty) appendNewlineIndent(depth)
            out.appendByte(']'.code.toByte())
        } else if (list is RandomAccess) {
            val size = list.size
            if (size == 0) {
                out.appendBytes(BYTES_EMPTY_ARR)
                return
            }
            pushAncestor(list, depth)
            out.appendByte('['.code.toByte())
            val childDepth = depth + 1
            var i = 0
            while (i < size) {
                if (i > 0) out.appendByte(','.code.toByte())
                if (pretty) appendNewlineIndent(childDepth)
                writeValue(list[i], childDepth)
                i++
            }
            popAncestor(depth)
            if (pretty) appendNewlineIndent(depth)
            out.appendByte(']'.code.toByte())
        } else {
            writeIterableLike(list, list.iterator(), depth)
        }
    }

    private fun writeIterableLike(container: Any, iter: Iterator<*>, depth: Int) {
        checkCycle(container, depth)
        if (!iter.hasNext()) {
            out.appendBytes(BYTES_EMPTY_ARR)
            return
        }
        pushAncestor(container, depth)
        out.appendByte('['.code.toByte())
        val childDepth = depth + 1
        var count = 0
        while (iter.hasNext()) {
            if (count > 0) out.appendByte(','.code.toByte())
            count++
            if (pretty) appendNewlineIndent(childDepth)
            writeValue(iter.next(), childDepth)
        }
        popAncestor(depth)
        if (pretty) appendNewlineIndent(depth)
        out.appendByte(']'.code.toByte())
    }

    private fun writeObjectArray(arr: Array<*>, depth: Int) {
        checkCycle(arr, depth)
        val size = arr.size
        if (size == 0) {
            out.appendBytes(BYTES_EMPTY_ARR)
            return
        }
        pushAncestor(arr, depth)
        out.appendByte('['.code.toByte())
        val childDepth = depth + 1
        var i = 0
        while (i < size) {
            if (i > 0) out.appendByte(','.code.toByte())
            if (pretty) appendNewlineIndent(childDepth)
            writeValue(arr[i], childDepth)
            i++
        }
        popAncestor(depth)
        if (pretty) appendNewlineIndent(depth)
        out.appendByte(']'.code.toByte())
    }

    private inline fun writePrimitiveArray(size: Int, depth: Int, writeElem: (Int) -> Unit) {
        if (size == 0) {
            out.appendBytes(BYTES_EMPTY_ARR)
            return
        }
        out.appendByte('['.code.toByte())
        val childDepth = depth + 1
        var i = 0
        while (i < size) {
            if (i > 0) out.appendByte(','.code.toByte())
            if (pretty) appendNewlineIndent(childDepth)
            writeElem(i)
            i++
        }
        if (pretty) appendNewlineIndent(depth)
        out.appendByte(']'.code.toByte())
    }
}

/**
 * Scalar UTF-8 writer targeting [Utf8ByteBuffer] directly.
 */
private fun tryAppendScalarUtf8(value: Any?, out: Utf8ByteBuffer, strictTypes: Boolean): Boolean {
    when (value) {
        null -> out.appendBytes(BYTES_NULL)
        is String -> out.appendEscapedString(value)
        is Boolean -> out.appendBytes(if (value) BYTES_TRUE else BYTES_FALSE)
        is Long -> out.appendLong(value)
        is JsonNumber -> out.appendAsciiString(value.raw)
        // NOTE: On Kotlin/JS, Int/Float/Double all erase to JS `number`, so Double/Float
        // MUST precede Int (otherwise NaN/Infinity/-0.0 hit `is Int` on JS).
        is Double -> {
            if (!value.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Double: $value")
            out.appendFiniteDouble(value)
        }
        is Float -> {
            if (!value.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Float: $value")
            out.appendFiniteFloat(value)
        }
        is Int -> out.appendInt(value)
        is Short -> out.appendInt(value.toInt())
        is Byte -> out.appendInt(value.toInt())
        is Char -> out.appendEscapedString(value.toString())
        is Number -> {
            val raw = value.toString()
            if (isValidJsonNumber(raw)) {
                out.appendAsciiString(raw)
            } else {
                val d = value.toDouble()
                if (!d.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Number: $value")
                out.appendFiniteDouble(d)
            }
        }
        is Map<*, *>, is Iterable<*>, is Sequence<*>, is Array<*>,
        is ByteArray, is ShortArray, is IntArray, is LongArray,
        is FloatArray, is DoubleArray, is BooleanArray, is CharArray -> return false
        else -> {
            if (strictTypes) throwUnsupportedStrictValue(value)
            out.appendEscapedString(value.toString())
        }
    }
    return true
}

/**
 * Explicit heap-stack UTF-8 serializer invoked when container nesting reaches
 * [UTF8_SHALLOW_SERIALIZE_DEPTH], preserving exact cycle detection and [MAX_TRAVERSAL_DEPTH]
 * enforcement across the handoff boundary.
 */
private fun writeJsonUtf8Iterative(
    root: Any,
    out: Utf8ByteBuffer,
    pretty: Boolean,
    indentBytes: ByteArray,
    sortKeys: Boolean,
    strictTypes: Boolean,
    ancestors: Array<Any?>,
    baseDepth: Int
) {
    val stack = ArrayList<SerializeFrame>()
    var cachedIndentDepth = -1
    var cachedIndentLine = BYTES_EMPTY

    fun appendDeepIndent(depth: Int) {
        if (indentBytes.size > UTF8_MAX_CACHED_INDENT_BYTES) {
            out.appendByte('\n'.code.toByte())
            repeat(depth) { out.appendBytes(indentBytes) }
            return
        }
        if (depth == cachedIndentDepth) {
            out.appendBytes(cachedIndentLine)
            return
        }
        val unitLen = indentBytes.size
        val line = if (depth == cachedIndentDepth + 1 && cachedIndentDepth >= 0) {
            ByteArray(cachedIndentLine.size + unitLen).also {
                cachedIndentLine.copyInto(it)
                indentBytes.copyInto(it, destinationOffset = cachedIndentLine.size)
            }
        } else if (depth == cachedIndentDepth - 1 && cachedIndentDepth > 0) {
            cachedIndentLine.copyOf(cachedIndentLine.size - unitLen)
        } else {
            ByteArray(1 + depth * unitLen).also { arr ->
                arr[0] = '\n'.code.toByte()
                var off = 1
                repeat(depth) {
                    indentBytes.copyInto(arr, destinationOffset = off)
                    off += unitLen
                }
            }
        }
        cachedIndentDepth = depth
        cachedIndentLine = line
        out.appendBytes(line)
    }

    fun checkEnterContainer(container: Any) {
        if (baseDepth + stack.size >= MAX_TRAVERSAL_DEPTH) {
            throw JsonSerializeException(
                "Maximum JSON serialization nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        var i = 0
        while (i < baseDepth) {
            if (ancestors[i] === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
            i++
        }
        i = 0
        val depth = stack.size
        while (i < depth) {
            if (stack[i].container === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
            i++
        }
    }

    fun writeScalarOrPush(value: Any?): Boolean {
        if (tryAppendScalarUtf8(value, out, strictTypes)) return false
        when (value) {
            is Map<*, *> -> {
                checkEnterContainer(value)
                val iter = if (sortKeys && value.size > 1) {
                    sortedMapEntries(value, strictTypes).iterator()
                } else {
                    value.entries.iterator()
                }
                var firstEntry: Map.Entry<*, *>? = null
                while (iter.hasNext()) {
                    val candidate = iter.next()
                    val k = candidate.key
                    if (k is String || resolveNonStringMapKey(k, strictTypes) != null) {
                        firstEntry = candidate
                        break
                    }
                }
                if (firstEntry == null) {
                    out.appendBytes(BYTES_EMPTY_OBJ)
                    return false
                }
                out.appendByte('{'.code.toByte())
                stack += SerializeFrame.ObjectFrame(value, iter, pendingEntry = firstEntry)
                return true
            }
            is Sequence<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    out.appendBytes(BYTES_EMPTY_ARR)
                    return false
                }
                out.appendByte('['.code.toByte())
                stack += SerializeFrame.SequenceFrame(value, iter)
                return true
            }
            is List<*> -> {
                checkEnterContainer(value)
                if (value is RandomAccess) {
                    if (value.isEmpty()) {
                        out.appendBytes(BYTES_EMPTY_ARR)
                        return false
                    }
                    out.appendByte('['.code.toByte())
                    stack += SerializeFrame.ArrayFrame(value, value)
                } else {
                    val iter = value.iterator()
                    if (!iter.hasNext()) {
                        out.appendBytes(BYTES_EMPTY_ARR)
                        return false
                    }
                    out.appendByte('['.code.toByte())
                    stack += SerializeFrame.SequenceFrame(value, iter)
                }
                return true
            }
            is Iterable<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    out.appendBytes(BYTES_EMPTY_ARR)
                    return false
                }
                out.appendByte('['.code.toByte())
                stack += SerializeFrame.SequenceFrame(value, iter)
                return true
            }
            is Array<*> -> {
                checkEnterContainer(value)
                if (value.isEmpty()) {
                    out.appendBytes(BYTES_EMPTY_ARR)
                    return false
                }
                out.appendByte('['.code.toByte())
                stack += SerializeFrame.ArrayFrame(value, value.asList())
                return true
            }
            is IntArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                out.appendInt(value[it])
            }
            is LongArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                out.appendLong(value[it])
            }
            is DoubleArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                val d = value[it]
                if (!d.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Double: $d")
                out.appendFiniteDouble(d)
            }
            is FloatArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                val f = value[it]
                if (!f.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Float: $f")
                out.appendFiniteFloat(f)
            }
            is BooleanArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                out.appendBytes(if (value[it]) BYTES_TRUE else BYTES_FALSE)
            }
            is ByteArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                out.appendInt(value[it].toInt())
            }
            is ShortArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                out.appendInt(value[it].toInt())
            }
            is CharArray -> writeIterativeUtf8PrimitiveArray(value.size, baseDepth + stack.size, out, pretty, indentBytes) {
                out.appendEscapedString(value[it].toString())
            }
            else -> {
                if (strictTypes) throwUnsupportedStrictValue(value!!)
                out.appendEscapedString(value.toString())
            }
        }
        return false
    }

    writeScalarOrPush(root)

    while (stack.isNotEmpty()) {
        val totalDepth = baseDepth + stack.size
        when (val frame = stack.last()) {
            is SerializeFrame.ObjectFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (true) {
                    var nextEntry = frame.pendingEntry
                    if (nextEntry != null) {
                        frame.pendingEntry = null
                    } else {
                        while (iter.hasNext()) {
                            val candidate = iter.next()
                            val k = candidate.key
                            if (k is String || resolveNonStringMapKey(k, strictTypes) != null) {
                                nextEntry = candidate
                                break
                            }
                        }
                    }
                    if (nextEntry == null) break

                    if (frame.count > 0) out.appendByte(','.code.toByte())
                    frame.count++
                    if (pretty) appendDeepIndent(totalDepth)
                    val rawKey = nextEntry.key
                    out.appendEscapedString(if (rawKey is String) rawKey else rawKey.toString())
                    if (pretty) out.appendBytes(BYTES_COLON_SPACE) else out.appendByte(':'.code.toByte())
                    if (writeScalarOrPush(nextEntry.value)) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) appendDeepIndent(totalDepth - 1)
                    out.appendByte('}'.code.toByte())
                }
            }
            is SerializeFrame.ArrayFrame -> {
                val items = frame.items
                val size = items.size
                var pushed = false
                while (frame.index < size) {
                    val idx = frame.index++
                    if (idx > 0) out.appendByte(','.code.toByte())
                    if (pretty) appendDeepIndent(totalDepth)
                    if (writeScalarOrPush(items[idx])) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) appendDeepIndent(totalDepth - 1)
                    out.appendByte(']'.code.toByte())
                }
            }
            is SerializeFrame.SequenceFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (iter.hasNext()) {
                    val item = iter.next()
                    if (frame.count > 0) out.appendByte(','.code.toByte())
                    frame.count++
                    if (pretty) appendDeepIndent(totalDepth)
                    if (writeScalarOrPush(item)) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) appendDeepIndent(totalDepth - 1)
                    out.appendByte(']'.code.toByte())
                }
            }
        }
    }
}

private inline fun writeIterativeUtf8PrimitiveArray(
    size: Int,
    depth: Int,
    out: Utf8ByteBuffer,
    pretty: Boolean,
    indentBytes: ByteArray,
    writeElem: (Int) -> Unit
) {
    if (depth >= MAX_TRAVERSAL_DEPTH) {
        throw JsonSerializeException(
            "Maximum JSON serialization nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
        )
    }
    if (size == 0) {
        out.appendBytes(BYTES_EMPTY_ARR)
        return
    }
    out.appendByte('['.code.toByte())
    val childDepth = depth + 1
    var i = 0
    while (i < size) {
        if (i > 0) out.appendByte(','.code.toByte())
        if (pretty) {
            out.appendByte('\n'.code.toByte())
            repeat(childDepth) { out.appendBytes(indentBytes) }
        }
        writeElem(i)
        i++
    }
    if (pretty) {
        out.appendByte('\n'.code.toByte())
        repeat(depth) { out.appendBytes(indentBytes) }
    }
    out.appendByte(']'.code.toByte())
}

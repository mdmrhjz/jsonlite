package jsonlite

// -----------------------------------------------------------------------------
// Top-level serialization extensions strictly on JMap, List<JMap>, Sequence<JMap>
// (Use Json.stringify(any) for primitives, root arrays, or untyped Any?)
// -----------------------------------------------------------------------------

/**
 * Serializes this JSON object into a JSON string using an iterative, cycle-safe traversal.
 *
 * Unknown object types fall back to their [toString] representation as JSON strings.
 * Prefer [Double] or [JsonNumber] over [Float] for identical text across JVM, Native, and JS.
 *
 * @param pretty When `true`, formats output with newlines and indentation.
 * @param indent Indentation unit used per nesting level when [pretty] is `true`.
 * @throws IllegalArgumentException if a non-finite [Double]/[Float], circular reference,
 * or excessive nesting depth is encountered.
 */
fun JMap.toJsonString(pretty: Boolean = false, indent: String = "  "): String =
    serializeJson(this, pretty, indent)

/** Serializes this list of JSON objects into a JSON array string. */
fun List<JMap>.toJsonString(pretty: Boolean = false, indent: String = "  "): String =
    serializeJson(this, pretty, indent)

/**
 * Streams this sequence of JSON objects directly into a JSON array string without allocating
 * an intermediate list or calling `deepCopy()`.
 */
fun Sequence<JMap>.toJsonString(pretty: Boolean = false, indent: String = "  "): String =
    serializeJson(this, pretty, indent)

// -----------------------------------------------------------------------------
// Iterative Serializer Engine
// -----------------------------------------------------------------------------

private const val HEX_DIGITS = "0123456789abcdef"

private sealed interface SerializeFrame {
    val container: Any

    class ObjectFrame(
        override val container: Any,
        val iterator: Iterator<Map.Entry<*, *>>,
        var pendingEntry: Map.Entry<*, *>?,
        var count: Int = 0
    ) : SerializeFrame

    class ArrayFrame(
        override val container: Any,
        val items: List<*>,
        var index: Int = 0
    ) : SerializeFrame

    class SequenceFrame(
        override val container: Any,
        val iterator: Iterator<*>,
        var count: Int = 0
    ) : SerializeFrame
}

/**
 * Estimates an initial [StringBuilder] capacity in O(1) (peeking up to 8 top-level map values)
 * so wrapper objects like `{"meta": ..., "items": [6000 rows]}` avoid repeated buffer doublings.
 */
private fun estimateInitialCapacity(root: Any?): Int = when (root) {
    is Map<*, *> -> {
        var est = root.size * 32
        var inspected = 0
        for (v in root.values) {
            if (++inspected > 8) break
            when (v) {
                is Collection<*> -> est += v.size * 96
                is Map<*, *> -> est += v.size * 48
                is String -> est += v.length + 4
            }
            if (est >= 524_288) break
        }
        est.coerceIn(64, 524_288)
    }
    is Collection<*> -> (root.size * 48).coerceIn(64, 524_288)
    is Array<*> -> (root.size * 48).coerceIn(64, 524_288)
    is String -> (root.length + 16).coerceIn(64, 524_288)
    else -> 64
}

/**
 * Internal serialization engine backing [Json.stringify] and `toJsonString()` extensions.
 *
 * - 100% iterative heap-stack traversal (zero call-stack recursion).
 * - Streams [Sequence] elements directly into the output buffer without intermediate lists.
 * - Preserves `-0.0` across JVM, Native, and Kotlin/JS.
 * - Escapes unpaired UTF-16 surrogates as `\uXXXX` so raw invalid surrogates never leak.
 * - Unknown object types fall back to their [toString] representation as JSON strings.
 */
internal fun serializeJson(root: Any?, pretty: Boolean = false, indent: String = "  "): String {
    val sb = StringBuilder(estimateInitialCapacity(root))
    val stack = ArrayList<SerializeFrame>()

    fun checkEnterContainer(container: Any) {
        if (stack.size >= MAX_TRAVERSAL_DEPTH) {
            throw IllegalArgumentException(
                "Maximum JSON serialization nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        var i = 0
        val depth = stack.size
        while (i < depth) {
            if (stack[i].container === container) {
                throw IllegalArgumentException("Circular reference detected during JSON serialization")
            }
            i++
        }
    }

    fun writeScalarOrPush(value: Any?): Boolean {
        when (value) {
            null -> sb.append("null")
            is String -> appendEscapedString(value, sb)
            is Boolean -> sb.append(value)
            is Long -> sb.append(value)
            is JsonNumber -> sb.append(value.raw)
            // NOTE: On Kotlin/JS, Int/Float/Double all erase to JS `number`, so Double/Float
            // MUST precede Int (otherwise NaN/Infinity/-0.0 hit `is Int` on JS).
            // On JVM/Native/Wasm, Int still hits `is Int -> sb.append(Int)` with zero String allocation.
            is Double -> {
                require(value.isFinite()) { "Cannot serialize non-finite Double: $value" }
                sb.append(formatFiniteNumber(value))
            }
            is Float -> {
                require(value.isFinite()) { "Cannot serialize non-finite Float: $value" }
                sb.append(formatFiniteNumber(value))
            }
            is Int -> sb.append(value)
            is Short -> sb.append(value.toInt())
            is Byte -> sb.append(value.toInt())
            is Number -> {
                val raw = value.toString()
                if (isValidJsonNumber(raw)) {
                    sb.append(raw)
                } else {
                    val d = value.toDouble()
                    require(d.isFinite()) { "Cannot serialize non-finite Number: $value" }
                    sb.append(formatFiniteNumber(d))
                }
            }
            is Map<*, *> -> {
                checkEnterContainer(value)
                val iter = value.entries.iterator()
                var firstEntry: Map.Entry<*, *>? = null
                while (iter.hasNext()) {
                    val candidate = iter.next()
                    if (candidate.key != null) {
                        firstEntry = candidate
                        break
                    }
                }
                if (firstEntry == null) {
                    sb.append("{}")
                    return false
                }
                sb.append('{')
                stack += SerializeFrame.ObjectFrame(value, iter, pendingEntry = firstEntry)
                return true
            }
            is Sequence<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    sb.append("[]")
                    return false
                }
                sb.append('[')
                stack += SerializeFrame.SequenceFrame(value, iter)
                return true
            }
            is Iterable<*> -> {
                checkEnterContainer(value)
                val list = if (value is List<*>) value else value.toList()
                if (list.isEmpty()) {
                    sb.append("[]")
                    return false
                }
                sb.append('[')
                stack += SerializeFrame.ArrayFrame(value, list)
                return true
            }
            is Array<*> -> {
                checkEnterContainer(value)
                if (value.isEmpty()) {
                    sb.append("[]")
                    return false
                }
                sb.append('[')
                stack += SerializeFrame.ArrayFrame(value, value.asList())
                return true
            }
            // Kotlin primitive arrays do not extend Array<*>
            is ByteArray -> return pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is ShortArray -> return pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is IntArray -> return pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is LongArray -> return pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is FloatArray -> return pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is DoubleArray -> return pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is BooleanArray -> return pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is CharArray -> return pushPrimitiveArray(value, value.map { it.toString() }, sb, stack, ::checkEnterContainer)
            else -> appendEscapedString(value.toString(), sb)
        }
        return false
    }

    writeScalarOrPush(root)

    while (stack.isNotEmpty()) {
        val depth = stack.size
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
                            if (candidate.key != null) {
                                nextEntry = candidate
                                break
                            }
                        }
                    }
                    if (nextEntry == null) break

                    if (frame.count > 0) sb.append(',')
                    frame.count++
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth) { sb.append(indent) }
                    }
                    val rawKey = nextEntry.key
                    appendEscapedString(if (rawKey is String) rawKey else rawKey.toString(), sb)
                    sb.append(if (pretty) ": " else ":")
                    if (writeScalarOrPush(nextEntry.value)) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth - 1) { sb.append(indent) }
                    }
                    sb.append('}')
                }
            }
            is SerializeFrame.ArrayFrame -> {
                val items = frame.items
                val size = items.size
                var pushed = false
                while (frame.index < size) {
                    val idx = frame.index++
                    if (idx > 0) sb.append(',')
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth) { sb.append(indent) }
                    }
                    if (writeScalarOrPush(items[idx])) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth - 1) { sb.append(indent) }
                    }
                    sb.append(']')
                }
            }
            is SerializeFrame.SequenceFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (iter.hasNext()) {
                    val item = iter.next()
                    if (frame.count > 0) sb.append(',')
                    frame.count++
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth) { sb.append(indent) }
                    }
                    if (writeScalarOrPush(item)) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth - 1) { sb.append(indent) }
                    }
                    sb.append(']')
                }
            }
        }
    }

    return sb.toString()
}

private fun pushPrimitiveArray(
    rawArray: Any,
    asList: List<*>,
    sb: StringBuilder,
    stack: MutableList<SerializeFrame>,
    checkEnter: (Any) -> Unit
): Boolean {
    if (asList.isEmpty()) {
        sb.append("[]")
        return false
    }
    checkEnter(rawArray)
    sb.append('[')
    stack += SerializeFrame.ArrayFrame(rawArray, asList)
    return true
}

private fun appendEscapedString(s: String, sb: StringBuilder) {
    sb.append('"')
    var i = 0
    val len = s.length
    var runStart = 0
    while (i < len) {
        val ch = s[i]
        val code = ch.code
        if (code >= 0x20 && code != 34 && code != 92 && (code and 0xF800) != 0xD800) {
            i++
            continue
        }
        if (i > runStart) sb.append(s, runStart, i)
        when {
            ch == '"' -> { sb.append("\\\""); i++ }
            ch == '\\' -> { sb.append("\\\\"); i++ }
            ch == '\b' -> { sb.append("\\b"); i++ }
            ch == '\u000C' -> { sb.append("\\f"); i++ }
            ch == '\n' -> { sb.append("\\n"); i++ }
            ch == '\r' -> { sb.append("\\r"); i++ }
            ch == '\t' -> { sb.append("\\t"); i++ }
            code < 0x20 -> {
                appendUnicodeEscape4(sb, code)
                i++
            }
            code in 0xD800..0xDBFF -> {
                // Emit valid UTF-16 surrogate pairs together; escape lone high surrogates
                if (i + 1 < len && s[i + 1].code in 0xDC00..0xDFFF) {
                    sb.append(ch)
                    sb.append(s[i + 1])
                    i += 2
                } else {
                    appendUnicodeEscape4(sb, code)
                    i++
                }
            }
            else -> {
                // Escape lone low surrogates
                appendUnicodeEscape4(sb, code)
                i++
            }
        }
        runStart = i
    }
    if (len > runStart) sb.append(s, runStart, len)
    sb.append('"')
}

private fun appendUnicodeEscape4(sb: StringBuilder, code: Int) {
    sb.append("\\u")
    sb.append(HEX_DIGITS[(code ushr 12) and 0xF])
    sb.append(HEX_DIGITS[(code ushr 8) and 0xF])
    sb.append(HEX_DIGITS[(code ushr 4) and 0xF])
    sb.append(HEX_DIGITS[code and 0xF])
}

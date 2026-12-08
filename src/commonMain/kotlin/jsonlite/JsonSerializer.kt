package jsonlite

// -----------------------------------------------------------------------------
// Top-level serialization & streaming extensions strictly on JMap, List<JMap>, Sequence<JMap>
// (Use Json.stringify / Json.writeTo for primitives, root arrays, or untyped Any?)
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

/**
 * Streams this JSON object directly into [out] without allocating an intermediate JSON [String].
 */
fun JMap.writeJsonTo(out: Appendable, pretty: Boolean = false, indent: String = "  ") {
    writeJson(this, out, pretty, indent)
}

/**
 * Streams this list of JSON objects directly into [out] without allocating an intermediate JSON [String].
 */
fun List<JMap>.writeJsonTo(out: Appendable, pretty: Boolean = false, indent: String = "  ") {
    writeJson(this, out, pretty, indent)
}

/**
 * Streams this sequence of JSON objects directly into [out] without allocating an intermediate
 * list, deep-copying rows, or buffering a full JSON [String].
 */
fun Sequence<JMap>.writeJsonTo(out: Appendable, pretty: Boolean = false, indent: String = "  ") {
    writeJson(this, out, pretty, indent)
}

// -----------------------------------------------------------------------------
// Iterative Serializer Engine (Appendable-backed)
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
 * Estimates an initial [StringBuilder] capacity in O(1) without triggering lazy view sizing
 * on `FilteredObjList` or `FilteredValueMap`.
 */
private fun estimateInitialCapacity(root: Any?): Int = when (root) {
    is HashMap<*, *> -> {
        var est = root.size * 32
        var inspected = 0
        for (v in root.values) {
            if (++inspected > 8) break
            when (v) {
                is RandomAccess -> if (v is List<*>) est += v.size * 96
                is HashMap<*, *> -> est += v.size * 48
                is String -> est += v.length + 4
            }
            if (est >= 524_288) break
        }
        est.coerceIn(64, 524_288)
    }
    is List<*> -> if (root is RandomAccess) (root.size * 48).coerceIn(64, 524_288) else 256
    is Array<*> -> (root.size * 48).coerceIn(64, 524_288)
    is String -> (root.length + 16).coerceIn(64, 524_288)
    else -> 64
}

internal fun serializeJson(root: Any?, pretty: Boolean = false, indent: String = "  "): String {
    val sb = StringBuilder(estimateInitialCapacity(root))
    writeJson(root, sb, pretty, indent)
    return sb.toString()
}

/**
 * Core iterative streaming JSON serializer backing [Json.writeTo], [Json.stringify],
 * `writeJsonTo()`, and `toJsonString()`.
 *
 * - Runs iteratively on an explicit heap stack with cycle detection and [MAX_TRAVERSAL_DEPTH].
 * - Streams [Sequence], `Set`, non-`List` [Iterable], and non-[RandomAccess] lists directly
 *   via `iterator()` without copying elements into an intermediate list.
 * - Preserves `-0.0` across JVM, Native, and Kotlin/JS.
 * - Escapes unpaired UTF-16 surrogates as `\uXXXX` so raw invalid surrogates never leak.
 */
internal fun writeJson(
    root: Any?,
    out: Appendable,
    pretty: Boolean = false,
    indent: String = "  "
) {
    val sb = out as? StringBuilder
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
            null -> out.append("null")
            is String -> appendEscapedString(value, out)
            is Boolean -> out.append(if (value) "true" else "false")
            is Long -> if (sb != null) sb.append(value) else out.append(value.toString())
            is JsonNumber -> out.append(value.raw)
            // NOTE: On Kotlin/JS, Int/Float/Double all erase to JS `number`, so Double/Float
            // MUST precede Int (otherwise NaN/Infinity/-0.0 hit `is Int` on JS).
            // On JVM/Native/Wasm, Int still hits `is Int -> sb.append(Int)` with zero String allocation.
            is Double -> {
                require(value.isFinite()) { "Cannot serialize non-finite Double: $value" }
                out.append(formatFiniteNumber(value))
            }
            is Float -> {
                require(value.isFinite()) { "Cannot serialize non-finite Float: $value" }
                out.append(formatFiniteNumber(value))
            }
            is Int -> if (sb != null) sb.append(value) else out.append(value.toString())
            is Short -> if (sb != null) sb.append(value.toInt()) else out.append(value.toInt().toString())
            is Byte -> if (sb != null) sb.append(value.toInt()) else out.append(value.toInt().toString())
            is Number -> {
                val raw = value.toString()
                if (isValidJsonNumber(raw)) {
                    out.append(raw)
                } else {
                    val d = value.toDouble()
                    require(d.isFinite()) { "Cannot serialize non-finite Number: $value" }
                    out.append(formatFiniteNumber(d))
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
                    out.append("{}")
                    return false
                }
                out.append('{')
                stack += SerializeFrame.ObjectFrame(value, iter, pendingEntry = firstEntry)
                return true
            }
            is Sequence<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    out.append("[]")
                    return false
                }
                out.append('[')
                stack += SerializeFrame.SequenceFrame(value, iter)
                return true
            }
            is List<*> -> {
                checkEnterContainer(value)
                if (value is RandomAccess) {
                    if (value.isEmpty()) {
                        out.append("[]")
                        return false
                    }
                    out.append('[')
                    stack += SerializeFrame.ArrayFrame(value, value)
                } else {
                    val iter = value.iterator()
                    if (!iter.hasNext()) {
                        out.append("[]")
                        return false
                    }
                    out.append('[')
                    stack += SerializeFrame.SequenceFrame(value, iter)
                }
                return true
            }
            is Iterable<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    out.append("[]")
                    return false
                }
                out.append('[')
                stack += SerializeFrame.SequenceFrame(value, iter)
                return true
            }
            is Array<*> -> {
                checkEnterContainer(value)
                if (value.isEmpty()) {
                    out.append("[]")
                    return false
                }
                out.append('[')
                stack += SerializeFrame.ArrayFrame(value, value.asList())
                return true
            }
            // Kotlin primitive arrays do not extend Array<*>
            is ByteArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            is ShortArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            is IntArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            is LongArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            is FloatArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            is DoubleArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            is BooleanArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            is CharArray -> return pushPrimitiveArray(value, value.asList(), out, stack, ::checkEnterContainer)
            else -> appendEscapedString(value.toString(), out)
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

                    if (frame.count > 0) out.append(',')
                    frame.count++
                    if (pretty) {
                        out.append('\n')
                        repeat(depth) { out.append(indent) }
                    }
                    val rawKey = nextEntry.key
                    appendEscapedString(if (rawKey is String) rawKey else rawKey.toString(), out)
                    out.append(if (pretty) ": " else ":")
                    if (writeScalarOrPush(nextEntry.value)) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        out.append('\n')
                        repeat(depth - 1) { out.append(indent) }
                    }
                    out.append('}')
                }
            }
            is SerializeFrame.ArrayFrame -> {
                val items = frame.items
                val size = items.size
                var pushed = false
                while (frame.index < size) {
                    val idx = frame.index++
                    if (idx > 0) out.append(',')
                    if (pretty) {
                        out.append('\n')
                        repeat(depth) { out.append(indent) }
                    }
                    if (writeScalarOrPush(items[idx])) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        out.append('\n')
                        repeat(depth - 1) { out.append(indent) }
                    }
                    out.append(']')
                }
            }
            is SerializeFrame.SequenceFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (iter.hasNext()) {
                    val item = iter.next()
                    if (frame.count > 0) out.append(',')
                    frame.count++
                    if (pretty) {
                        out.append('\n')
                        repeat(depth) { out.append(indent) }
                    }
                    if (writeScalarOrPush(item)) {
                        pushed = true
                        break
                    }
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        out.append('\n')
                        repeat(depth - 1) { out.append(indent) }
                    }
                    out.append(']')
                }
            }
        }
    }
}

private fun pushPrimitiveArray(
    rawArray: Any,
    asList: List<*>,
    out: Appendable,
    stack: MutableList<SerializeFrame>,
    checkEnter: (Any) -> Unit
): Boolean {
    if (asList.isEmpty()) {
        out.append("[]")
        return false
    }
    checkEnter(rawArray)
    out.append('[')
    stack += SerializeFrame.ArrayFrame(rawArray, asList)
    return true
}

private fun appendEscapedString(s: String, out: Appendable) {
    out.append('"')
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
        if (i > runStart) out.append(s, runStart, i)
        when {
            ch == '"' -> { out.append("\\\""); i++ }
            ch == '\\' -> { out.append("\\\\"); i++ }
            ch == '\b' -> { out.append("\\b"); i++ }
            ch == '\u000C' -> { out.append("\\f"); i++ }
            ch == '\n' -> { out.append("\\n"); i++ }
            ch == '\r' -> { out.append("\\r"); i++ }
            ch == '\t' -> { out.append("\\t"); i++ }
            code < 0x20 -> {
                appendUnicodeEscape4(out, code)
                i++
            }
            code in 0xD800..0xDBFF -> {
                // Emit valid UTF-16 surrogate pairs together; escape lone high surrogates
                if (i + 1 < len && s[i + 1].code in 0xDC00..0xDFFF) {
                    out.append(ch)
                    out.append(s[i + 1])
                    i += 2
                } else {
                    appendUnicodeEscape4(out, code)
                    i++
                }
            }
            else -> {
                // Escape lone low surrogates
                appendUnicodeEscape4(out, code)
                i++
            }
        }
        runStart = i
    }
    if (len > runStart) out.append(s, runStart, len)
    out.append('"')
}

private fun appendUnicodeEscape4(out: Appendable, code: Int) {
    out.append("\\u")
    out.append(HEX_DIGITS[(code ushr 12) and 0xF])
    out.append(HEX_DIGITS[(code ushr 8) and 0xF])
    out.append(HEX_DIGITS[(code ushr 4) and 0xF])
    out.append(HEX_DIGITS[code and 0xF])
}

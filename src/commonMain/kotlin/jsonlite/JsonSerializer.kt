package jsonlite

// -----------------------------------------------------------------------------
// Top-level serialization extensions strictly on JMap, List<JMap>, Sequence<JMap>
// (Use Json.stringify(any) for primitives, root arrays, or untyped Any?)
// -----------------------------------------------------------------------------

/**
 * Serializes this JSON object into a JSON string using an iterative, cycle-safe traversal.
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
 * Internal serialization engine backing [Json.stringify] and `toJsonString()` extensions.
 *
 * - Streams [Sequence] elements directly into the output buffer without intermediate lists.
 * - Preserves `-0.0` across JVM, Native, and Kotlin/JS.
 * - Escapes unpaired UTF-16 surrogates as `\uXXXX` so raw invalid surrogates never leak.
 * - Unknown object types fall back to their [toString] representation as JSON strings.
 */
internal fun serializeJson(root: Any?, pretty: Boolean = false, indent: String = "  "): String {
    val initialCap = when (root) {
        is Map<*, *> -> (root.size * 32).coerceIn(64, 65_536)
        is Collection<*> -> (root.size * 16).coerceIn(64, 65_536)
        is Array<*> -> (root.size * 16).coerceIn(64, 65_536)
        is String -> (root.length + 16).coerceIn(64, 65_536)
        else -> 64
    }
    val sb = StringBuilder(initialCap)
    val stack = ArrayList<SerializeFrame>()

    fun checkEnterContainer(container: Any) {
        if (stack.size >= MAX_TRAVERSAL_DEPTH) {
            throw IllegalArgumentException(
                "Maximum JSON serialization nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        for (frame in stack) {
            if (frame.container === container) {
                throw IllegalArgumentException("Circular reference detected during JSON serialization")
            }
        }
    }

    fun writeOrPush(value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(value)
            is JsonNumber -> sb.append(value.raw)
            is Long -> sb.append(value)
            is Double -> {
                require(value.isFinite()) { "Cannot serialize non-finite Double: $value" }
                sb.append(formatFiniteNumber(value))
            }
            is Float -> {
                require(value.isFinite()) { "Cannot serialize non-finite Float: $value" }
                sb.append(formatFiniteNumber(value))
            }
            is Number -> sb.append(value)
            is String -> appendEscapedString(value, sb)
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
                } else {
                    sb.append('{')
                    stack += SerializeFrame.ObjectFrame(value, iter, pendingEntry = firstEntry)
                }
            }
            is Sequence<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    sb.append("[]")
                } else {
                    sb.append('[')
                    stack += SerializeFrame.SequenceFrame(value, iter)
                }
            }
            is Iterable<*> -> {
                checkEnterContainer(value)
                val list = if (value is List<*>) value else value.toList()
                if (list.isEmpty()) {
                    sb.append("[]")
                } else {
                    sb.append('[')
                    stack += SerializeFrame.ArrayFrame(value, list)
                }
            }
            is Array<*> -> {
                checkEnterContainer(value)
                if (value.isEmpty()) {
                    sb.append("[]")
                } else {
                    sb.append('[')
                    stack += SerializeFrame.ArrayFrame(value, value.asList())
                }
            }
            // Kotlin primitive arrays do not extend Array<*>
            is ByteArray -> pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is ShortArray -> pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is IntArray -> pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is LongArray -> pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is FloatArray -> pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is DoubleArray -> pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is BooleanArray -> pushPrimitiveArray(value, value.asList(), sb, stack, ::checkEnterContainer)
            is CharArray -> pushPrimitiveArray(value, value.map { it.toString() }, sb, stack, ::checkEnterContainer)
            else -> appendEscapedString(value.toString(), sb)
        }
    }

    writeOrPush(root)

    while (stack.isNotEmpty()) {
        val depth = stack.size
        when (val frame = stack.last()) {
            is SerializeFrame.ObjectFrame -> {
                var nextEntry = frame.pendingEntry
                if (nextEntry != null) {
                    frame.pendingEntry = null
                } else {
                    while (frame.iterator.hasNext()) {
                        val candidate = frame.iterator.next()
                        if (candidate.key != null) {
                            nextEntry = candidate
                            break
                        }
                    }
                }
                if (nextEntry == null) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth - 1) { sb.append(indent) }
                    }
                    sb.append('}')
                } else {
                    if (frame.count > 0) sb.append(',')
                    frame.count++
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth) { sb.append(indent) }
                    }
                    appendEscapedString(nextEntry.key.toString(), sb)
                    sb.append(if (pretty) ": " else ":")
                    writeOrPush(nextEntry.value)
                }
            }
            is SerializeFrame.ArrayFrame -> {
                if (frame.index == frame.items.size) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth - 1) { sb.append(indent) }
                    }
                    sb.append(']')
                } else {
                    val item = frame.items[frame.index]
                    if (frame.index > 0) sb.append(',')
                    frame.index++
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth) { sb.append(indent) }
                    }
                    writeOrPush(item)
                }
            }
            is SerializeFrame.SequenceFrame -> {
                if (!frame.iterator.hasNext()) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth - 1) { sb.append(indent) }
                    }
                    sb.append(']')
                } else {
                    val item = frame.iterator.next()
                    if (frame.count > 0) sb.append(',')
                    frame.count++
                    if (pretty) {
                        sb.append('\n')
                        repeat(depth) { sb.append(indent) }
                    }
                    writeOrPush(item)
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
) {
    if (asList.isEmpty()) {
        sb.append("[]")
    } else {
        checkEnter(rawArray)
        sb.append('[')
        stack += SerializeFrame.ArrayFrame(rawArray, asList)
    }
}

private fun appendEscapedString(s: String, sb: StringBuilder) {
    sb.append('"')
    var i = 0
    val len = s.length
    var runStart = 0
    while (i < len) {
        val ch = s[i]
        if (ch == '"' || ch == '\\' || ch.code < 0x20 || ch in '\uD800'..'\uDFFF') {
            if (i > runStart) sb.append(s, runStart, i)
            when {
                ch == '"' -> { sb.append("\\\""); i++ }
                ch == '\\' -> { sb.append("\\\\"); i++ }
                ch == '\b' -> { sb.append("\\b"); i++ }
                ch == '\u000C' -> { sb.append("\\f"); i++ }
                ch == '\n' -> { sb.append("\\n"); i++ }
                ch == '\r' -> { sb.append("\\r"); i++ }
                ch == '\t' -> { sb.append("\\t"); i++ }
                ch.code < 0x20 -> {
                    appendUnicodeEscape4(sb, ch.code)
                    i++
                }
                ch in '\uD800'..'\uDBFF' -> {
                    // Emit valid UTF-16 surrogate pairs together; escape lone high surrogates
                    if (i + 1 < len && s[i + 1] in '\uDC00'..'\uDFFF') {
                        sb.append(ch)
                        sb.append(s[i + 1])
                        i += 2
                    } else {
                        appendUnicodeEscape4(sb, ch.code)
                        i++
                    }
                }
                else -> {
                    // Escape lone low surrogates
                    appendUnicodeEscape4(sb, ch.code)
                    i++
                }
            }
            runStart = i
        } else {
            i++
        }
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

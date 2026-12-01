package jsonlite

/**
 * Serializes any JSON-compatible value (maps, lists, arrays, primitives, [JsonNumber], or `null`)
 * into a JSON string.
 *
 * Unknown object types fall back to their [toString] representation as JSON strings.
 *
 * @param pretty When `true`, formats output with newlines and indentation.
 * @param indent Indentation unit used per nesting level when [pretty] is `true`.
 * @throws IllegalArgumentException if a non-finite [Double] or [Float] (`NaN`/`Infinity`) is encountered.
 */
fun Any?.toJsonString(pretty: Boolean = false, indent: String = "  "): String {
    val sb = StringBuilder()
    writeJsonValue(this, sb, pretty, indent, depth = 0)
    return sb.toString()
}

private fun writeJsonValue(
    value: Any?,
    sb: StringBuilder,
    pretty: Boolean,
    indent: String,
    depth: Int
) {
    when (value) {
        null -> sb.append("null")
        is Boolean -> sb.append(value)
        is JsonNumber -> sb.append(value.raw)
        is Double -> {
            require(value.isFinite()) { "Cannot serialize non-finite Double: $value" }
            sb.append(value)
        }
        is Float -> {
            require(value.isFinite()) { "Cannot serialize non-finite Float: $value" }
            sb.append(value)
        }
        is Number -> sb.append(value)
        is String -> appendEscapedString(value, sb)
        is Map<*, *> -> writeJsonObject(value, sb, pretty, indent, depth)
        is Iterable<*> -> writeJsonArray(value.toList(), sb, pretty, indent, depth)
        is Array<*> -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        // Kotlin primitive arrays do not extend Array<*>
        is ByteArray -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        is ShortArray -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        is IntArray -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        is LongArray -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        is FloatArray -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        is DoubleArray -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        is BooleanArray -> writeJsonArray(value.asList(), sb, pretty, indent, depth)
        is CharArray -> writeJsonArray(value.map { it.toString() }, sb, pretty, indent, depth)
        else -> appendEscapedString(value.toString(), sb)
    }
}

private fun writeJsonObject(
    map: Map<*, *>,
    sb: StringBuilder,
    pretty: Boolean,
    indent: String,
    depth: Int
) {
    val entries = map.entries.filter { it.key != null }
    if (entries.isEmpty()) {
        sb.append("{}")
        return
    }

    sb.append('{')
    val nextDepth = depth + 1

    for ((index, entry) in entries.withIndex()) {
        if (index > 0) sb.append(',')
        if (pretty) {
            sb.append('\n')
            repeat(nextDepth) { sb.append(indent) }
        }
        appendEscapedString(entry.key.toString(), sb)
        sb.append(if (pretty) ": " else ":")
        writeJsonValue(entry.value, sb, pretty, indent, nextDepth)
    }

    if (pretty) {
        sb.append('\n')
        repeat(depth) { sb.append(indent) }
    }
    sb.append('}')
}

private fun writeJsonArray(
    list: List<*>,
    sb: StringBuilder,
    pretty: Boolean,
    indent: String,
    depth: Int
) {
    if (list.isEmpty()) {
        sb.append("[]")
        return
    }

    sb.append('[')
    val nextDepth = depth + 1

    for ((index, item) in list.withIndex()) {
        if (index > 0) sb.append(',')
        if (pretty) {
            sb.append('\n')
            repeat(nextDepth) { sb.append(indent) }
        }
        writeJsonValue(item, sb, pretty, indent, nextDepth)
    }

    if (pretty) {
        sb.append('\n')
        repeat(depth) { sb.append(indent) }
    }
    sb.append(']')
}

private fun appendEscapedString(s: String, sb: StringBuilder) {
    sb.append('"')
    for (ch in s) {
        when (ch) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\b' -> sb.append("\\b")
            '\u000C' -> sb.append("\\f")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> {
                if (ch.code < 0x20) {
                    sb.append("\\u")
                    sb.append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
    }
    sb.append('"')
}

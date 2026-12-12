package jsonlite

/**
 * Immutable pre-compiled JSON read path for reusing complex quoted, escaped, wildcard,
 * or slice paths across tight loops without re-lexing on every lookup.
 *
 * Construct via [JsonPath.compile]:
 * ```kotlin
 * val portPath = JsonPath.compile("""hosts."192.168.1.1".port""")
 * val ports = snapshots.mapNotNull { portPath.int(it) }
 * ```
 *
 * @property raw Original path string compiled into this instance.
 */
class JsonPath private constructor(
    val raw: String,
    internal val steps: List<ReadStep>
) {
    internal val singleKey: String? = (steps.singleOrNull() as? ReadStep.Key)?.name
    private val linearSteps: Array<ReadStep>? =
        if (singleKey == null && steps.all { it is ReadStep.Key || it is ReadStep.Index }) {
            steps.toTypedArray()
        } else {
            null
        }
    private val cachedWriteSteps: List<WriteStep>? by lazy {
        val key = singleKey
        if (key != null) {
            listOf(WriteStep.Key(key))
        } else {
            val linear = linearSteps ?: return@lazy null
            List(linear.size) { i ->
                when (val s = linear[i]) {
                    is ReadStep.Key -> WriteStep.Key(s.name)
                    is ReadStep.Index -> WriteStep.Index(s.index)
                    else -> error("Unexpected non-linear step")
                }
            }
        }
    }

    internal fun requireWriteSteps(requireLeadingKey: Boolean, opName: String = "Write"): List<WriteStep> {
        val ws = cachedWriteSteps ?: throw IllegalArgumentException(
            "Wildcards, slices, and multi-indices are not allowed in write path: '$raw'"
        )
        if (requireLeadingKey) {
            require(ws.first() is WriteStep.Key) {
                "$opName path on a JSON object must start with a key: '$raw'"
            }
        }
        return ws
    }

    companion object {
        /**
         * Parses and validates [path] once, returning a reusable, thread-safe [JsonPath].
         *
         * @throws IllegalArgumentException if [path] is empty or syntactically invalid.
         */
        fun compile(path: String): JsonPath {
            require(path.isNotEmpty()) { "JSON path must not be empty" }
            val parsed = parseReadPath(path)
                ?: throw IllegalArgumentException("Invalid JSON path: '$path'")
            return JsonPath(path, parsed)
        }

        /**
         * Safely quotes and escapes a single object key for interpolation into a JSON path.
         *
         * Returns [key] unchanged with zero allocation when it contains no path-special characters
         * (`.`, `[`, `]`, quotes, backslashes, or control characters) and is non-empty.
         */
        fun quote(key: String): String {
            if (isSimpleKey(key)) return key
            val sb = StringBuilder(key.length + 2)
            appendQuotedKey(sb, key)
            return sb.toString()
        }

        /**
         * Builds an unambiguous, injection-safe JSON path string from runtime [String] keys
         * and [Int] array indices (e.g., `JsonPath.of("hosts", "192.168.1.1", "ports", 0)`
         * produces `hosts."192.168.1.1".ports[0]`).
         *
         * @throws IllegalArgumentException if [segments] is empty or contains any segment other than [String] or [Int].
         */
        fun of(vararg segments: Any): String {
            require(segments.isNotEmpty()) { "JSON path must have at least one segment" }
            if (segments.size == 1) {
                return when (val seg = segments[0]) {
                    is String -> quote(seg)
                    is Int -> "[$seg]"
                    else -> throw IllegalArgumentException(
                        "Unsupported path segment type ${seg::class.simpleName}; expected String or Int"
                    )
                }
            }
            val sb = StringBuilder(segments.size * 12)
            for (seg in segments) {
                when (seg) {
                    is String -> appendKeySegment(sb, seg)
                    is Int -> sb.append('[').append(seg).append(']')
                    else -> throw IllegalArgumentException(
                        "Unsupported path segment type ${seg::class.simpleName}; expected String or Int"
                    )
                }
            }
            return sb.toString()
        }
    }

    /** Evaluates this compiled path against [root], returning `null` if unresolved. */
    fun pick(root: Any?): Any? {
        if (root == null) return null
        singleKey?.let { return (root as? Map<*, *>)?.get(it) }
        val linear = linearSteps
        if (linear != null) return evalLinearSteps(root, linear)
        return evalSteps(root, steps)
    }

    /**
     * Returns `true` if this compiled path resolves to an existing map entry or in-bounds list slot
     * in [root], even when the stored value is JSON `null`.
     *
     * For wildcard, slice, or multi-index paths, returns `true` if at least one matching element
     * satisfies the remaining path.
     */
    fun exists(root: Any?): Boolean {
        if (root == null) return false
        singleKey?.let { return (root as? Map<*, *>)?.containsKey(it) == true }
        val linear = linearSteps
        if (linear != null) return evalLinearContainsPath(root, linear)
        return evalStepsContainsPath(root, steps)
    }

    /** Returns the [String] at this path, or `null` if missing or not a string. */
    fun str(root: Any?): String? = pick(root) as? String

    /** Returns the exact [Int] at this path (never wraps or saturates), or `null`. */
    fun int(root: Any?): Int? = evalInt(pick(root))

    /** Returns the exact [Long] at this path (never wraps or saturates), or `null`. */
    fun long(root: Any?): Long? = evalLong(pick(root))

    /** Returns the finite [Double] at this path, or `null`. */
    fun dbl(root: Any?): Double? = evalDbl(pick(root))

    /** Returns a lossless [JsonNumber] at this path, or `null`. */
    fun num(root: Any?): JsonNumber? = evalNum(pick(root))

    /** Returns the [Boolean] at this path, or `null`. */
    fun bool(root: Any?): Boolean? = pick(root) as? Boolean

    /** Returns the unfiltered JSON array at this path, or `null`. */
    fun list(root: Any?): List<Any?>? = pick(root) as? List<*>

    /** Returns the JSON object at this path as a [JMap], or `null`. */
    @Suppress("UNCHECKED_CAST")
    fun obj(root: Any?): JMap? {
        val value = pick(root)
        return if (value is Map<*, *>) value as JMap else null
    }

    /** Returns a live read-only [List] view of all [JMap] elements at this path. */
    fun objs(root: Any?): List<JMap> =
        wrapObjList(evalListTargetForCompiledPath(root, steps))

    /** Returns a live read-only [List] view of all [String] elements at this path. */
    fun strList(root: Any?): List<String> =
        wrapTypedListFromRaw(evalListTargetForCompiledPath(root, steps), AS_STRING)

    /** Returns a live read-only [List] view of all exact [Int] elements at this path. */
    fun intList(root: Any?): List<Int> =
        wrapTypedListFromRaw(evalListTargetForCompiledPath(root, steps), AS_INT)

    /** Returns a live read-only [List] view of all exact [Long] elements at this path. */
    fun longList(root: Any?): List<Long> =
        wrapTypedListFromRaw(evalListTargetForCompiledPath(root, steps), AS_LONG)

    /** Returns a live read-only [List] view of all finite [Double] elements at this path. */
    fun dblList(root: Any?): List<Double> =
        wrapTypedListFromRaw(evalListTargetForCompiledPath(root, steps), AS_DBL)

    /** Returns a live read-only [List] view of all lossless [JsonNumber] elements at this path. */
    fun numList(root: Any?): List<JsonNumber> =
        wrapTypedListFromRaw(evalListTargetForCompiledPath(root, steps), AS_NUM, CAN_NUM)

    /** Returns a live read-only [List] view of all [Boolean] elements at this path. */
    fun boolList(root: Any?): List<Boolean> =
        wrapTypedListFromRaw(evalListTargetForCompiledPath(root, steps), AS_BOOL)

    /** Returns a live read-only [Map] view of all [String] entries at this path. */
    fun strMap(root: Any?): Map<String, String> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_STRING)

    /** Returns a live read-only [Map] view of all exact [Int] entries at this path. */
    fun intMap(root: Any?): Map<String, Int> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_INT)

    /** Returns a live read-only [Map] view of all exact [Long] entries at this path. */
    fun longMap(root: Any?): Map<String, Long> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_LONG)

    /** Returns a live read-only [Map] view of all finite [Double] entries at this path. */
    fun dblMap(root: Any?): Map<String, Double> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_DBL)

    /** Returns a live read-only [Map] view of all lossless [JsonNumber] entries at this path. */
    fun numMap(root: Any?): Map<String, JsonNumber> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_NUM, CAN_NUM)

    /** Returns a live read-only [Map] view of all [Boolean] entries at this path. */
    fun boolMap(root: Any?): Map<String, Boolean> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_BOOL)

    /** Returns a live read-only [Map] view of all JSON array entries at this path. */
    fun listMap(root: Any?): Map<String, List<Any?>> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_LIST)

    /** Returns a live read-only [Map] view of all nested [JMap] entries at this path. */
    fun objMap(root: Any?): Map<String, JMap> =
        wrapTypedMapFromRaw(pick(root) as? Map<*, *>, AS_OBJ)

    override fun equals(other: Any?): Boolean = other is JsonPath && raw == other.raw

    override fun hashCode(): Int = raw.hashCode()

    override fun toString(): String = raw
}

/**
 * Internal path lexer, formatter, and index utilities shared by querying, mutation, and diffing.
 *
 * Supported key & index syntaxes:
 * - Unquoted keys: `org.users[0].name`
 * - Backslash-escaped keys: `hosts.192\.168\.1\.1.port`, `meta.a\[0\]`
 * - Dot-quoted keys: `hosts."192.168.1.1".port`, `a.'user.name'.b`, `a."".b`
 * - Bracket-quoted keys: `hosts["192.168.1.1"].port`, `a['user.name'][0]`
 * - List expressions (read): `[0]`, `[-1]`, `[*]`, `[0..2]`, `[-2..-1]`, `[0, 2]`
 * - List indices (write/remove): `[0]`, `[-1]`, `matrix[1][2]`
 */

internal sealed interface ReadStep {
    /** Map key lookup (from unquoted, escaped, or quoted keys). */
    data class Key(val name: String) : ReadStep

    /** Single list element lookup, supporting negative indices (e.g., `[-1]`). */
    data class Index(val index: Int) : ReadStep

    /** Selects all elements in a list (`[*]`). */
    data object Wildcard : ReadStep

    /** Inclusive list range slice (e.g., `[0..2]`, `[..2]`, `[1..]`, `[-2..-1]`). */
    data class Slice(val start: Int?, val end: Int?) : ReadStep

    /** Selects multiple explicit list indices (e.g., `[0, 2, -1]`). */
    class MultiIndex(val indices: IntArray) : ReadStep
}

internal sealed interface WriteStep {
    /** Map key step. */
    data class Key(val name: String) : WriteStep

    /** List index step (negative indices resolve against current list size). */
    data class Index(val index: Int) : WriteStep
}

/**
 * Lexes a read path into ordered [ReadStep]s, returning `null` if the syntax is invalid.
 */
internal fun parseReadPath(path: String): List<ReadStep>? {
    if (path.isEmpty()) return null

    val steps = ArrayList<ReadStep>()
    var pos = 0
    val len = path.length
    var expectNext = true

    while (pos < len) {
        if (expectNext) {
            when (val ch = path[pos]) {
                '"', '\'' -> {
                    val (key, nextPos) = readQuotedKey(path, pos) ?: return null
                    steps += ReadStep.Key(key)
                    pos = nextPos
                    expectNext = false
                }
                '[' -> {
                    // Leading `[` is valid at the root (e.g. `[0].id` or `["a.b"]`), not after `.`
                    if (steps.isNotEmpty()) return null
                    val (step, nextPos) = readBracketStep(path, pos) ?: return null
                    steps += step
                    pos = nextPos
                    expectNext = false
                }
                '.', ']' -> return null
                else -> {
                    val (key, nextPos) = readUnquotedKey(path, pos) ?: return null
                    steps += ReadStep.Key(key)
                    pos = nextPos
                    expectNext = false
                }
            }
        } else {
            when (path[pos]) {
                '.' -> {
                    pos++
                    expectNext = true
                }
                '[' -> {
                    val (step, nextPos) = readBracketStep(path, pos) ?: return null
                    steps += step
                    pos = nextPos
                    expectNext = false
                }
                else -> return null
            }
        }
    }

    // Reject trailing dot (e.g., "a.")
    return if (expectNext) null else steps
}

/**
 * Lexes a strict write/remove path into [WriteStep]s, rejecting wildcards, slices,
 * and multi-indices. When [requireLeadingKey] is `true` (for JSON object roots), paths
 * must begin with a map key.
 *
 * @throws IllegalArgumentException if [path] is invalid for mutation.
 */
internal fun parseWritePath(path: String, requireLeadingKey: Boolean = true): List<WriteStep> {
    require(path.isNotEmpty()) { "Path must not be empty" }

    val readSteps = parseReadPath(path)
        ?: throw IllegalArgumentException("Invalid path: '$path'")

    val writeSteps = readSteps.map { step ->
        when (step) {
            is ReadStep.Key -> WriteStep.Key(step.name)
            is ReadStep.Index -> WriteStep.Index(step.index)
            is ReadStep.Wildcard,
            is ReadStep.Slice,
            is ReadStep.MultiIndex -> throw IllegalArgumentException(
                "Wildcards, slices, and multi-indices are not allowed in write path: '$path'"
            )
        }
    }

    if (requireLeadingKey) {
        require(writeSteps.first() is WriteStep.Key) {
            "Write path on a JSON object must start with a key: '$path'"
        }
    }

    return writeSteps
}

/**
 * Appends [key] directly into [sb], inserting a separating `.` when [sb] is non-empty
 * and quoting/escaping [key] in place if it contains path-special characters or is empty.
 */
internal fun appendKeySegment(sb: StringBuilder, key: String) {
    if (sb.isNotEmpty()) sb.append('.')
    if (isSimpleKey(key)) {
        sb.append(key)
    } else {
        appendQuotedKey(sb, key)
    }
}

/**
 * Appends [key] onto [prefix], quoting and escaping it automatically if it contains
 * path-special characters (`.`, `[`, `]`, quotes, backslashes, control chars) or is empty.
 */
internal fun appendKeyPath(prefix: String, key: String): String {
    if (isSimpleKey(key)) {
        return if (prefix.isEmpty()) key else "$prefix.$key"
    }
    val sb = StringBuilder(prefix.length + key.length + 3)
    if (prefix.isNotEmpty()) {
        sb.append(prefix)
        sb.append('.')
    }
    appendQuotedKey(sb, key)
    return sb.toString()
}

/**
 * Resolves a possibly negative index against [size] for read/removal, returning `null` if out of bounds.
 */
internal fun resolveExistingIndex(size: Int, index: Int): Int? {
    val resolved = if (index < 0) size + index else index
    return if (resolved in 0 until size) resolved else null
}

/**
 * Resolves a possibly negative index for assignment (`putAt` / `ADDED` / `CHANGED`).
 * Positive indices are returned as-is (allowing auto-padding); negative indices that
 * underflow below `0` throw [IndexOutOfBoundsException] instead of silently clamping to `0`.
 */
internal fun resolveWriteIndex(size: Int, index: Int): Int {
    if (index >= 0) return index
    val resolved = size + index
    if (resolved < 0) {
        throw IndexOutOfBoundsException(
            "Negative index $index is out of bounds for list of size $size"
        )
    }
    return resolved
}

/**
 * Resolves a possibly negative post-insertion slot index for [DiffKind.INSERTED].
 *
 * Negative indices resolve against the post-insertion length (`size + 1 + index`), so `-1`
 * appends to the end (even on an empty list) and `-2` inserts immediately before the last element.
 * Valid slots are `0..size`; out-of-range indices throw [IndexOutOfBoundsException].
 */
internal fun resolveInsertIndex(size: Int, index: Int): Int {
    val resolved = if (index < 0) size + 1 + index else index
    if (resolved !in 0..size) {
        throw IndexOutOfBoundsException(
            "Insertion index $index is out of bounds for list of size $size (valid slots: 0..$size)"
        )
    }
    return resolved
}

// -----------------------------------------------------------------------------
// Private lexer & key-formatting helpers
// -----------------------------------------------------------------------------

private const val PATH_HEX_DIGITS = "0123456789abcdef"

private fun pathHexVal(ch: Char): Int = when (ch) {
    in '0'..'9' -> ch.code - '0'.code
    in 'a'..'f' -> ch.code - 'a'.code + 10
    in 'A'..'F' -> ch.code - 'A'.code + 10
    else -> -1
}

private fun readUnquotedKey(path: String, startPos: Int): Pair<String, Int>? {
    var pos = startPos
    val len = path.length

    // Scan-first fast path: avoids StringBuilder when no backslash escape is present
    while (pos < len) {
        val ch = path[pos]
        if (ch.code < 0x20) return null
        when (ch) {
            '.', '[' -> return path.substring(startPos, pos) to pos
            ']', '"', '\'' -> return null
            '\\' -> {
                val sb = StringBuilder((pos - startPos) + 16)
                if (pos > startPos) sb.append(path, startPos, pos)
                pos++
                if (pos >= len) return null
                val esc = path[pos++]
                if (esc.code < 0x20) return null
                sb.append(esc)
                while (pos < len) {
                    val c = path[pos]
                    if (c.code < 0x20) return null
                    when (c) {
                        '.', '[' -> return sb.toString() to pos
                        ']', '"', '\'' -> return null
                        '\\' -> {
                            pos++
                            if (pos >= len) return null
                            val nextEsc = path[pos++]
                            if (nextEsc.code < 0x20) return null
                            sb.append(nextEsc)
                        }
                        else -> {
                            sb.append(c)
                            pos++
                        }
                    }
                }
                return sb.toString() to pos
            }
            else -> pos++
        }
    }

    return path.substring(startPos, pos) to pos
}

private fun readQuotedKey(path: String, startPos: Int): Pair<String, Int>? {
    val quote = path[startPos]
    val contentStart = startPos + 1
    var pos = contentStart
    val len = path.length

    // Scan-first fast path: avoids StringBuilder when no escape sequence is present
    while (pos < len) {
        val ch = path[pos]
        if (ch == quote) {
            val key = if (pos == contentStart) "" else path.substring(contentStart, pos)
            return key to (pos + 1)
        }
        if (ch == '\\') {
            val sb = StringBuilder((pos - contentStart) + 16)
            if (pos > contentStart) sb.append(path, contentStart, pos)
            pos++ // consume '\'
            while (true) {
                if (pos >= len) return null
                val escaped = when (path[pos++]) {
                    '\\' -> '\\'
                    '"' -> '"'
                    '\'' -> '\''
                    'b' -> '\b'
                    'f' -> '\u000C'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    '.' -> '.'
                    '[' -> '['
                    ']' -> ']'
                    'u' -> {
                        if (pos + 4 > len) return null
                        val d0 = pathHexVal(path[pos])
                        val d1 = pathHexVal(path[pos + 1])
                        val d2 = pathHexVal(path[pos + 2])
                        val d3 = pathHexVal(path[pos + 3])
                        if (d0 < 0 || d1 < 0 || d2 < 0 || d3 < 0) return null
                        pos += 4
                        Char((d0 shl 12) or (d1 shl 8) or (d2 shl 4) or d3)
                    }
                    else -> return null
                }
                sb.append(escaped)

                val runStart = pos
                while (pos < len) {
                    val c = path[pos]
                    if (c == quote || c == '\\') break
                    pos++
                }
                if (pos > runStart) sb.append(path, runStart, pos)
                if (pos >= len) return null
                if (path[pos++] == quote) return sb.toString() to pos
            }
        }
        pos++
    }

    return null // Unterminated quoted key
}

private fun readBracketStep(path: String, startPos: Int): Pair<ReadStep, Int>? {
    var pos = startPos + 1
    val len = path.length
    while (pos < len && path[pos] == ' ') pos++
    if (pos >= len) return null

    // Bracket-quoted key: a["user.name"] or a['user.name']
    if (path[pos] == '"' || path[pos] == '\'') {
        val (key, afterQuote) = readQuotedKey(path, pos) ?: return null
        pos = afterQuote
        while (pos < len && path[pos] == ' ') pos++
        if (pos >= len || path[pos] != ']') return null
        return ReadStep.Key(key) to (pos + 1)
    }

    // List index / wildcard / slice / multi-index expression
    val closeIdx = path.indexOf(']', startIndex = pos)
    if (closeIdx == -1) return null

    val step = parseListExpr(path, pos, closeIdx) ?: return null
    return step to (closeIdx + 1)
}

private fun parseListExpr(path: String, rawStart: Int, rawEnd: Int): ReadStep? {
    var start = rawStart
    var end = rawEnd
    while (start < end && path[start] == ' ') start++
    while (end > start && path[end - 1] == ' ') end--
    if (start >= end) return null

    if (end - start == 1 && path[start] == '*') return ReadStep.Wildcard

    var dotDotIdx = -1
    var commaCount = 0
    var i = start
    while (i < end) {
        val c = path[i]
        if (c == '.' && i + 1 < end && path[i + 1] == '.') {
            dotDotIdx = i
            break
        }
        if (c == ',') commaCount++
        i++
    }

    if (dotDotIdx != -1) {
        val s = parseOptionalIntSlice(path, start, dotDotIdx) ?: return null
        val e = parseOptionalIntSlice(path, dotDotIdx + 2, end) ?: return null
        return ReadStep.Slice(s.value, e.value)
    }

    if (commaCount > 0) {
        val indices = IntArray(commaCount + 1)
        var outIdx = 0
        var segStart = start
        var p = start
        while (p <= end) {
            if (p == end || path[p] == ',') {
                val parsed = parseSimpleIntSlice(path, segStart, p) ?: return null
                indices[outIdx++] = parsed
                segStart = p + 1
            }
            p++
        }
        return ReadStep.MultiIndex(indices)
    }

    val single = parseSimpleIntSlice(path, start, end) ?: return null
    return ReadStep.Index(single)
}

private class OptionalInt(val value: Int?)
private val EMPTY_OPT_INT = OptionalInt(null)

private fun parseOptionalIntSlice(s: String, start: Int, end: Int): OptionalInt? {
    var i = start
    var j = end
    while (i < j && s[i] == ' ') i++
    while (j > i && s[j - 1] == ' ') j--
    if (i >= j) return EMPTY_OPT_INT
    val v = parseSimpleIntSlice(s, i, j) ?: return null
    return OptionalInt(v)
}

/** Zero-allocation trimmed decimal [Int] parser for `[start, end)` in [s]. */
internal fun parseSimpleIntSlice(s: String, start: Int, end: Int): Int? {
    var i = start
    var j = end
    while (i < j && s[i] == ' ') i++
    while (j > i && s[j - 1] == ' ') j--
    if (i >= j) return null

    var neg = false
    if (s[i] == '-') {
        neg = true
        i++
        if (i >= j) return null
    } else if (s[i] == '+') {
        i++
        if (i >= j) return null
    }

    var acc = 0
    val multMin = Int.MIN_VALUE / 10
    while (i < j) {
        val c = s[i++]
        if (c !in '0'..'9') return null
        val d = c.code - '0'.code
        if (acc < multMin || acc * 10 < Int.MIN_VALUE + d) return null
        acc = acc * 10 - d
    }

    return if (neg) acc else if (acc == Int.MIN_VALUE) null else -acc
}

/**
 * ASCII path-delimiter lookup table shared by [isSimpleKey] and [evalPick]:
 * - `0`: ordinary simple-key character
 * - `1`: nesting delimiter (`.` or `[`)
 * - `2`: special/invalid simple-key character (`]`, `"`, `'`, `\`, or ASCII control `< 0x20`)
 */
internal val PATH_CHAR_CLASS: ByteArray = ByteArray(128).apply {
    for (c in 0 until 0x20) this[c] = 2
    this['.'.code] = 1
    this['['.code] = 1
    this[']'.code] = 2
    this['"'.code] = 2
    this['\''.code] = 2
    this['\\'.code] = 2
}

/** Returns `true` if [key] is a non-empty single unquoted path segment needing no lexing or quoting. */
internal fun isSimpleKey(key: String): Boolean {
    val len = key.length
    if (len == 0) return false
    val table = PATH_CHAR_CLASS
    var i = 0
    while (i < len) {
        val code = key[i].code
        if (code < 128 && table[code].toInt() != 0) return false
        i++
    }
    return true
}

private fun appendQuotedKey(sb: StringBuilder, key: String) {
    sb.append('"')
    for (ch in key) {
        when {
            ch == '\\' -> sb.append("\\\\")
            ch == '"' -> sb.append("\\\"")
            ch == '\b' -> sb.append("\\b")
            ch == '\u000C' -> sb.append("\\f")
            ch == '\n' -> sb.append("\\n")
            ch == '\r' -> sb.append("\\r")
            ch == '\t' -> sb.append("\\t")
            ch.code < 0x20 -> {
                val code = ch.code
                sb.append("\\u00")
                sb.append(PATH_HEX_DIGITS[(code ushr 4) and 0xF])
                sb.append(PATH_HEX_DIGITS[code and 0xF])
            }
            else -> sb.append(ch)
        }
    }
    sb.append('"')
}

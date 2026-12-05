package jsonlite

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
 * multi-indices, and paths that do not begin with a map key.
 *
 * @throws IllegalArgumentException if [path] is invalid for a JSON object mutation.
 */
internal fun parseWritePath(path: String): List<WriteStep> {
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

    require(writeSteps.first() is WriteStep.Key) {
        "Write path on a JSON object must start with a key: '$path'"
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
 * Resolves a possibly negative index for write operations.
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

// -----------------------------------------------------------------------------
// Private lexer & key-formatting helpers
// -----------------------------------------------------------------------------

private fun readUnquotedKey(path: String, startPos: Int): Pair<String, Int>? {
    val sb = StringBuilder()
    var pos = startPos
    val len = path.length

    while (pos < len) {
        val ch = path[pos]
        when (ch) {
            '.', '[' -> break
            ']', '"', '\'' -> return null
            '\\' -> {
                pos++
                if (pos >= len) return null
                sb.append(path[pos++])
            }
            else -> {
                sb.append(ch)
                pos++
            }
        }
    }

    return sb.toString() to pos
}

private fun readQuotedKey(path: String, startPos: Int): Pair<String, Int>? {
    val quote = path[startPos]
    var pos = startPos + 1
    val len = path.length
    val sb = StringBuilder()

    while (pos < len) {
        val ch = path[pos++]
        if (ch == quote) return sb.toString() to pos
        if (ch == '\\') {
            if (pos >= len) return null
            val escaped = when (val esc = path[pos++]) {
                '\\' -> '\\'
                '"' -> '"'
                '\'' -> '\''
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                '.' -> '.'
                '[' -> '['
                ']' -> ']'
                else -> return null
            }
            sb.append(escaped)
        } else {
            sb.append(ch)
        }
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

/** Returns `true` if [key] is a non-empty single unquoted path segment needing no lexing or quoting. */
internal fun isSimpleKey(key: String): Boolean {
    if (key.isEmpty()) return false
    for (ch in key) {
        if (
            ch == '.' || ch == '[' || ch == ']' ||
            ch == '"' || ch == '\'' || ch == '\\' ||
            ch.code < 0x20
        ) {
            return false
        }
    }
    return true
}

private fun appendQuotedKey(sb: StringBuilder, key: String) {
    sb.append('"')
    for (ch in key) {
        when (ch) {
            '\\' -> sb.append("\\\\")
            '"' -> sb.append("\\\"")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> sb.append(ch)
        }
    }
    sb.append('"')
}

package jsonlite

/**
 * Internal path-parsing utilities shared by querying, mutation, and diffing.
 *
 * Supports dot-separated map keys and bracketed list expressions:
 * - Read paths: `org.users[0].name`, `users[*].name`, `users[0..2]`, `users[0,2]`, `[0].id`
 * - Write paths: `org.users[0].name`, `matrix[0][1]`, `items[-1]`
 */

internal sealed interface BracketOp {
    /** Single element lookup, supporting negative indices (e.g., `[-1]`). */
    data class Index(val index: Int) : BracketOp

    /** Selects all elements in the list (`[*]`). */
    data object Wildcard : BracketOp

    /** Inclusive range slice (e.g., `[0..2]`, `[..2]`, `[1..]`, `[-2..-1]`). */
    data class Slice(val start: Int?, val end: Int?) : BracketOp

    /** Selects multiple explicit indices (e.g., `[0, 2, -1]`). */
    data class MultiIndex(val indices: List<Int>) : BracketOp
}

internal data class ReadSegment(
    val key: String?,
    val brackets: List<BracketOp>
)

internal data class WriteSegment(
    val key: String,
    val indices: List<Int>
)

private val READ_SEG_REGEX = Regex("""^([^\[\]]*)(.*)$""")
private val FULL_BRACKETS_REGEX = Regex("""^(?:\[[^\]]+])+$""")
private val BRACKET_CONTENT_REGEX = Regex("""\[([^\]]+)]""")

private val WRITE_SEG_REGEX = Regex("""^([^\[\]]+)((?:\[-?\d+])*)$""")
private val INT_BRACKET_REGEX = Regex("""\[(-?\d+)]""")

/**
 * Splits [path] on `.` characters outside `[...]` brackets so range slices
 * such as `users[0..2].name` stay intact. Returns `null` on unbalanced brackets.
 */
private fun splitOutsideBrackets(path: String): List<String>? {
    val parts = ArrayList<String>()
    val current = StringBuilder()
    var inBracket = false

    for (ch in path) {
        when (ch) {
            '[' -> {
                if (inBracket) return null
                inBracket = true
                current.append(ch)
            }
            ']' -> {
                if (!inBracket) return null
                inBracket = false
                current.append(ch)
            }
            '.' -> {
                if (inBracket) {
                    current.append(ch)
                } else {
                    parts += current.toString()
                    current.setLength(0)
                }
            }
            else -> current.append(ch)
        }
    }

    if (inBracket) return null
    parts += current.toString()
    return parts
}

/**
 * Parses a read path into segments, returning `null` if the path syntax is invalid.
 */
internal fun parseReadPath(path: String): List<ReadSegment>? {
    if (path.isEmpty()) return null

    val parts = splitOutsideBrackets(path) ?: return null
    val segments = ArrayList<ReadSegment>(parts.size)

    for (part in parts) {
        val match = READ_SEG_REGEX.matchEntire(part) ?: return null
        val rawKey = match.groupValues[1]
        val rawBrackets = match.groupValues[2]

        // Reject empty segments (e.g., "a..b" or ".a")
        if (rawKey.isEmpty() && rawBrackets.isEmpty()) return null

        val ops = if (rawBrackets.isEmpty()) {
            emptyList()
        } else {
            if (!FULL_BRACKETS_REGEX.matches(rawBrackets)) return null
            val parsed = ArrayList<BracketOp>()
            for (b in BRACKET_CONTENT_REGEX.findAll(rawBrackets)) {
                val op = parseBracketOp(b.groupValues[1].trim()) ?: return null
                parsed += op
            }
            parsed
        }

        segments += ReadSegment(
            key = rawKey.ifEmpty { null },
            brackets = ops
        )
    }

    return segments
}

private fun parseBracketOp(expr: String): BracketOp? = when {
    expr == "*" -> BracketOp.Wildcard
    expr.contains("..") -> {
        val bounds = expr.split("..", limit = 2)
        val startStr = bounds[0].trim()
        val endStr = bounds[1].trim()
        val start = if (startStr.isEmpty()) null else startStr.toIntOrNull() ?: return null
        val end = if (endStr.isEmpty()) null else endStr.toIntOrNull() ?: return null
        BracketOp.Slice(start, end)
    }
    expr.contains(",") -> {
        val indices = expr.split(',').map { it.trim().toIntOrNull() ?: return null }
        BracketOp.MultiIndex(indices)
    }
    else -> expr.toIntOrNull()?.let { BracketOp.Index(it) }
}

/**
 * Parses a strict write/remove path into segments, throwing [IllegalArgumentException] on invalid syntax.
 */
internal fun parseWritePath(path: String): List<WriteSegment> {
    require(path.isNotBlank()) { "Path must not be blank" }

    return path.split('.').map { part ->
        val match = WRITE_SEG_REGEX.matchEntire(part)
            ?: throw IllegalArgumentException("Invalid path segment: '$part'")
        val key = match.groupValues[1]
        val brackets = match.groupValues[2]
        val indices = if (brackets.isEmpty()) {
            emptyList()
        } else {
            INT_BRACKET_REGEX.findAll(brackets).map { it.groupValues[1].toInt() }.toList()
        }
        WriteSegment(key, indices)
    }
}

/**
 * Resolves a possibly negative index against [size], returning `null` if out of bounds.
 */
internal fun resolveExistingIndex(size: Int, index: Int): Int? {
    val resolved = if (index < 0) size + index else index
    return if (resolved in 0 until size) resolved else null
}

/**
 * Resolves a possibly negative index for write/pad operations, clamping below zero to `0`.
 */
internal fun resolveWriteIndex(size: Int, index: Int): Int =
    if (index < 0) (size + index).coerceAtLeast(0) else index

package jsonlite

/**
 * Safely navigates nested maps and lists using dot and bracket notation.
 *
 * Examples:
 * - `doc.pick("org.users[0].name")`
 * - `doc.pick("org.users[-1].email")`
 * - `doc.pick("org.users[*].name")` (fans out across all users)
 * - `doc.pick("org.users[0..2].id")`
 * - `doc.pick("matrix[0][1]")`
 * - `list.pick("[0].title")`
 *
 * @return The resolved value, or `null` if any path segment is missing or invalid.
 */
fun Any?.pick(path: String): Any? {
    val segments = parseReadPath(path) ?: return null
    return evalSegments(this, segments, segIndex = 0)
}

private fun evalSegments(node: Any?, segments: List<ReadSegment>, segIndex: Int): Any? {
    if (segIndex == segments.size) return node
    if (node == null) return null

    val seg = segments[segIndex]
    val next = if (seg.key != null) {
        (node as? Map<*, *>)?.get(seg.key) ?: return null
    } else {
        node
    }

    return evalBrackets(next, seg.brackets, bracketIndex = 0, segments = segments, segIndex = segIndex)
}

private fun evalBrackets(
    node: Any?,
    brackets: List<BracketOp>,
    bracketIndex: Int,
    segments: List<ReadSegment>,
    segIndex: Int
): Any? {
    if (bracketIndex == brackets.size) {
        return evalSegments(node, segments, segIndex + 1)
    }

    val list = node as? List<*> ?: return null
    return when (val op = brackets[bracketIndex]) {
        is BracketOp.Index -> {
            val resolved = resolveExistingIndex(list.size, op.index) ?: return null
            evalBrackets(list[resolved], brackets, bracketIndex + 1, segments, segIndex)
        }
        is BracketOp.Wildcard -> {
            val selected = list.toList()
            continueAfterProjection(selected, brackets, bracketIndex, segments, segIndex)
        }
        is BracketOp.Slice -> {
            val selected = sliceList(list, op.start, op.end)
            continueAfterProjection(selected, brackets, bracketIndex, segments, segIndex)
        }
        is BracketOp.MultiIndex -> {
            val selected = op.indices.mapNotNull { idx ->
                resolveExistingIndex(list.size, idx)?.let { list[it] }
            }
            continueAfterProjection(selected, brackets, bracketIndex, segments, segIndex)
        }
    }
}

/**
 * Continues evaluation after a multi-element bracket projection (`*`, `a..b`, `0,2`).
 *
 * - Additional brackets on the same segment apply directly to the projected list (e.g., `users[0..2][0]`).
 * - Subsequent dot-segments fan out across each projected element (e.g., `users[*].name`).
 */
private fun continueAfterProjection(
    selected: List<Any?>,
    brackets: List<BracketOp>,
    bracketIndex: Int,
    segments: List<ReadSegment>,
    segIndex: Int
): Any? = when {
    bracketIndex + 1 < brackets.size -> {
        evalBrackets(selected, brackets, bracketIndex + 1, segments, segIndex)
    }
    segIndex + 1 < segments.size -> {
        selected.map { item -> evalSegments(item, segments, segIndex + 1) }
    }
    else -> selected
}

private fun sliceList(list: List<*>, rawStart: Int?, rawEnd: Int?): List<Any?> {
    if (list.isEmpty()) return emptyList()
    val resolvedStart = rawStart?.let { if (it < 0) list.size + it else it } ?: 0
    val resolvedEnd = rawEnd?.let { if (it < 0) list.size + it else it } ?: list.lastIndex
    val start = resolvedStart.coerceAtLeast(0)
    val end = resolvedEnd.coerceAtMost(list.lastIndex)
    return if (start > end) emptyList() else list.subList(start, end + 1).toList()
}

// -----------------------------------------------------------------------------
// Typed path accessors
// -----------------------------------------------------------------------------

/** Returns the [String] at [path], or `null` if missing or not a string. */
fun Any?.str(path: String): String? = pick(path) as? String

/** Returns the [Int] at [path], or `null` if missing or not numeric. */
fun Any?.int(path: String): Int? = (pick(path) as? Number)?.toInt()

/** Returns the [Long] at [path], or `null` if missing or not numeric. */
fun Any?.long(path: String): Long? = (pick(path) as? Number)?.toLong()

/** Returns the [Double] at [path], or `null` if missing or not numeric. */
fun Any?.dbl(path: String): Double? = (pick(path) as? Number)?.toDouble()

/** Returns the [Boolean] at [path], or `null` if missing or not a boolean. */
fun Any?.bool(path: String): Boolean? = pick(path) as? Boolean

/** Returns all JSON objects in the list at [path], ignoring non-map elements. */
@Suppress("UNCHECKED_CAST")
fun Any?.objs(path: String): List<JMap> =
    (pick(path) as? List<*>).orEmpty().mapNotNull { it as? JMap }

// -----------------------------------------------------------------------------
// Recursive search
// -----------------------------------------------------------------------------

/**
 * Recursively collects all values associated with [key] anywhere in this structure.
 */
fun Any?.findAll(key: String): List<Any?> {
    val results = ArrayList<Any?>()

    fun walk(node: Any?) {
        when (node) {
            is Map<*, *> -> {
                for ((k, v) in node) {
                    if (k == key) results += v
                    walk(v)
                }
            }
            is List<*> -> {
                for (item in node) walk(item)
            }
        }
    }

    walk(this)
    return results
}

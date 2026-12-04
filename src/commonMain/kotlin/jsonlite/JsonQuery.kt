package jsonlite

// -----------------------------------------------------------------------------
// Top-level path & typed accessors strictly on JMap (use withJson { } for Any?)
// -----------------------------------------------------------------------------

/**
 * Safely navigates this JSON object using dot, quoted, escaped, and bracket notation.
 *
 * Examples:
 * - `doc.pick("org.users[0].name")`
 * - `doc.pick("org.users[-1].email")`
 * - `doc.pick("org.users[*].name")`
 * - `doc.pick("org.users[0..2].id")`
 * - `doc.pick("hosts.\"192.168.1.1\".port")`
 * - `doc.pick("hosts['192.168.1.1'].port")`
 * - `doc.pick("hosts.192\\.168\\.1\\.1.port")`
 *
 * @param path Path expression to evaluate against this JSON object.
 * @return The resolved value, or `null` if any path segment is missing or invalid.
 */
fun JMap.pick(path: String): Any? = evalPick(this, path)

/** Returns the [String] at [path], or `null` if missing or not a string. */
fun JMap.str(path: String): String? = evalPick(this, path) as? String

/**
 * Returns the exact [Int] at [path], or `null` if missing, non-integral, or outside
 * `Int.MIN_VALUE..Int.MAX_VALUE` (never wraps or saturates).
 */
fun JMap.int(path: String): Int? = evalInt(evalPick(this, path))

/**
 * Returns the exact [Long] at [path], or `null` if missing, non-integral, or outside
 * `Long.MIN_VALUE..Long.MAX_VALUE` (never wraps or saturates).
 */
fun JMap.long(path: String): Long? = evalLong(evalPick(this, path))

/** Returns the finite [Double] at [path], or `null` if missing, non-numeric, or non-finite. */
fun JMap.dbl(path: String): Double? = evalDbl(evalPick(this, path))

/** Returns a lossless [JsonNumber] at [path], or `null` if missing or not a finite number. */
fun JMap.num(path: String): JsonNumber? = evalNum(evalPick(this, path))

/** Returns the [Boolean] at [path], or `null` if missing or not a boolean. */
fun JMap.bool(path: String): Boolean? = evalPick(this, path) as? Boolean

/** Returns the JSON array at [path] as a [List], or `null` if missing, `null`, or not a list. */
fun JMap.list(path: String): List<Any?>? = evalPick(this, path) as? List<*>

/**
 * Returns a lightweight read-only [List] view of all JSON object maps in the list at [path],
 * ignoring non-map elements.
 *
 * - Matches [pick] semantics directly (does not flatten nested lists; chain
 *   `doc.objs("depts").asSequence().flatMap { it.objs("employees").asSequence() }` to flatten lazily).
 * - Backed directly by the underlying JSON list without copying; do not mutate the source list
 *   while iterating or indexing the returned view.
 */
fun JMap.objs(path: String): List<JMap> = evalObjs(this, path)

// -----------------------------------------------------------------------------
// Internal evaluation engines (shared with JsonScope & JsonJoin)
// -----------------------------------------------------------------------------

private const val LONG_MIN_DOUBLE = -4294967296.0 * 2147483648.0 // -2^63 (exact in IEEE 754)
private const val LONG_MAX_PLUS_ONE_DOUBLE = 4294967296.0 * 2147483648.0 // +2^63 (exact in IEEE 754)

private val PATH_FALLBACK = Any()

/** Evaluates a read [path] against [root], returning `null` if invalid or unresolved. */
internal fun evalPick(root: Any?, path: String): Any? {
    if (root == null || path.isEmpty()) return null
    val len = path.length
    var pos = 0
    while (pos < len) {
        val c = path[pos]
        if (c == '.' || c == '[') {
            return evalPickNestedOrComplex(root, path, pos)
        }
        if (c == ']' || c == '"' || c == '\'' || c == '\\' || c.code < 0x20) {
            return evalPickComplex(root, path)
        }
        pos++
    }
    return (root as? Map<*, *>)?.get(path)
}

private fun evalPickNestedOrComplex(root: Any, path: String, firstDelimPos: Int): Any? {
    val fast = walkSimpleNestedPath(root, path, firstDelimPos)
    if (fast !== PATH_FALLBACK) return fast
    return evalPickComplex(root, path)
}

private fun evalPickComplex(root: Any, path: String): Any? {
    val steps = parseReadPath(path) ?: return null
    return evalSteps(root, steps, stepIndex = 0)
}

/**
 * Single-pass zero-allocation walker for common unquoted nested paths (e.g. `org.users[0].name`,
 * `[0].id`, `matrix[-1][2]`). Resumes from [firstDelimPos] (avoiding re-scanning the first segment)
 * and returns [PATH_FALLBACK] if quotes, escapes, wildcards, slices, multi-indices, or malformed
 * syntax are encountered so [parseReadPath] handles them identically.
 */
private fun walkSimpleNestedPath(root: Any, path: String, firstDelimPos: Int): Any? {
    val len = path.length
    var pos: Int
    var current: Any?
    var expectNext: Boolean

    if (firstDelimPos > 0) {
        val map = root as? Map<*, *> ?: return null
        current = map[path.substring(0, firstDelimPos)] ?: return null
        pos = firstDelimPos
        expectNext = false
    } else {
        // Leading '.' is invalid; leading '[' is handled at pos == 0 below
        if (path[0] == '.') return PATH_FALLBACK
        current = root
        pos = 0
        expectNext = true
    }

    while (pos < len) {
        if (expectNext) {
            when (val ch = path[pos]) {
                '"', '\'', '\\', '.', ']' -> return PATH_FALLBACK
                '[' -> {
                    // Leading '[' is valid only at root (e.g. "[0].id"), never right after '.'
                    if (pos > 0) return PATH_FALLBACK
                    val closeIdx = path.indexOf(']', startIndex = pos + 1)
                    if (closeIdx <= pos + 1) return PATH_FALLBACK
                    val idx = parseSimpleIntSlice(path, pos + 1, closeIdx) ?: return PATH_FALLBACK
                    val list = current as? List<*> ?: return null
                    val resolved = resolveExistingIndex(list.size, idx) ?: return null
                    current = list[resolved] ?: return null
                    pos = closeIdx + 1
                    expectNext = false
                }
                else -> {
                    val keyStart = pos
                    while (pos < len) {
                        val c = path[pos]
                        if (c == '.' || c == '[') break
                        if (c == ']' || c == '"' || c == '\'' || c == '\\' || c.code < 0x20) {
                            return PATH_FALLBACK
                        }
                        pos++
                    }
                    val map = current as? Map<*, *> ?: return null
                    current = map[path.substring(keyStart, pos)] ?: return null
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
                    val closeIdx = path.indexOf(']', startIndex = pos + 1)
                    if (closeIdx <= pos + 1) return PATH_FALLBACK
                    val idx = parseSimpleIntSlice(path, pos + 1, closeIdx) ?: return PATH_FALLBACK
                    val list = current as? List<*> ?: return null
                    val resolved = resolveExistingIndex(list.size, idx) ?: return null
                    current = list[resolved] ?: return null
                    pos = closeIdx + 1
                    expectNext = false
                }
                else -> return PATH_FALLBACK
            }
        }
    }

    return if (expectNext) PATH_FALLBACK else current
}

private fun parseSimpleIntSlice(s: String, start: Int, end: Int): Int? {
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

internal fun evalSteps(node: Any?, steps: List<ReadStep>, stepIndex: Int): Any? {
    if (stepIndex == steps.size) return node
    if (node == null) return null

    return when (val step = steps[stepIndex]) {
        is ReadStep.Key -> {
            val next = (node as? Map<*, *>)?.get(step.name) ?: return null
            evalSteps(next, steps, stepIndex + 1)
        }
        is ReadStep.Index -> {
            val list = node as? List<*> ?: return null
            val resolved = resolveExistingIndex(list.size, step.index) ?: return null
            evalSteps(list[resolved], steps, stepIndex + 1)
        }
        is ReadStep.Wildcard -> {
            val list = node as? List<*> ?: return null
            continueAfterProjection(list.toList(), steps, stepIndex)
        }
        is ReadStep.Slice -> {
            val list = node as? List<*> ?: return null
            continueAfterProjection(sliceList(list, step.start, step.end), steps, stepIndex)
        }
        is ReadStep.MultiIndex -> {
            val list = node as? List<*> ?: return null
            val selected = step.indices.mapNotNull { idx ->
                resolveExistingIndex(list.size, idx)?.let { list[it] }
            }
            continueAfterProjection(selected, steps, stepIndex)
        }
    }
}

/**
 * Continues evaluation after a multi-element list projection (`*`, `a..b`, `0,2`).
 *
 * - A following key step (`ReadStep.Key`) fans out across each projected element
 *   (e.g., `users[*].name` or `users[*]["first.name"]`).
 * - A following list bracket step applies directly to the projected list (e.g., `users[1..3][0]`).
 */
private fun continueAfterProjection(
    selected: List<Any?>,
    steps: List<ReadStep>,
    stepIndex: Int
): Any? {
    if (stepIndex + 1 == steps.size) return selected
    return when (steps[stepIndex + 1]) {
        is ReadStep.Key -> selected.map { item -> evalSteps(item, steps, stepIndex + 1) }
        else -> evalSteps(selected, steps, stepIndex + 1)
    }
}

private fun sliceList(list: List<*>, rawStart: Int?, rawEnd: Int?): List<Any?> {
    if (list.isEmpty()) return emptyList()
    val resolvedStart = rawStart?.let { if (it < 0) list.size + it else it } ?: 0
    val resolvedEnd = rawEnd?.let { if (it < 0) list.size + it else it } ?: list.lastIndex
    val start = resolvedStart.coerceAtLeast(0)
    val end = resolvedEnd.coerceAtMost(list.lastIndex)
    return if (start > end) emptyList() else list.subList(start, end + 1).toList()
}

/** Strictly converts [value] to an exact [Int] without wrapping or saturating. */
internal fun evalInt(value: Any?): Int? = when (value) {
    is Long -> if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) value.toInt() else null
    is JsonNumber -> value.toExactIntOrNull()
    // Double/Float MUST precede Int so Kotlin/JS never misclassifies fractional/OOB/NaN numbers as Int.
    is Double -> doubleToExactIntOrNull(value)
    is Float -> doubleToExactIntOrNull(value.toDouble())
    is Int -> value
    is Number -> doubleToExactIntOrNull(value.toDouble())
    else -> null
}

private fun doubleToExactIntOrNull(d: Double): Int? =
    if (d.isFinite() && d >= Int.MIN_VALUE.toDouble() && d <= Int.MAX_VALUE.toDouble()) {
        val i = d.toInt()
        if (i.toDouble() == d) i else null
    } else {
        null
    }

/** Strictly converts [value] to an exact [Long] without wrapping or saturating. */
internal fun evalLong(value: Any?): Long? = when (value) {
    is Long -> value
    is JsonNumber -> value.toExactLongOrNull()
    // Double/Float MUST precede Int so Kotlin/JS never misclassifies fractional/OOB/NaN numbers as Int.
    is Double -> doubleToExactLongOrNull(value)
    is Float -> doubleToExactLongOrNull(value.toDouble())
    is Int -> value.toLong()
    is Number -> doubleToExactLongOrNull(value.toDouble())
    else -> null
}

private fun doubleToExactLongOrNull(d: Double): Long? =
    if (d.isFinite() && d >= LONG_MIN_DOUBLE && d < LONG_MAX_PLUS_ONE_DOUBLE) {
        val l = d.toLong()
        if (l.toDouble() == d) l else null
    } else {
        null
    }

/** Converts [value] to a finite [Double], or returns `null`. */
internal fun evalDbl(value: Any?): Double? = when (value) {
    is JsonNumber -> value.toDoubleOrNull()
    is Number -> value.toDouble().takeIf { it.isFinite() }
    else -> null
}

/** Converts [value] to a lossless [JsonNumber], or returns `null` if non-numeric or non-finite. */
internal fun evalNum(value: Any?): JsonNumber? = when (value) {
    is JsonNumber -> value
    is Long -> JsonNumber(value.toString())
    is Number -> {
        val d = value.toDouble()
        if (!d.isFinite()) null else JsonNumber(formatFiniteNumber(value))
    }
    else -> null
}

/**
 * Resolves [path] against [root] and returns a zero-copy read-only [List] view of [JMap] elements.
 */
internal fun evalObjs(root: Any?, path: String): List<JMap> {
    if (root == null) return emptyList()
    if (path.isEmpty() || path == "[*]") {
        return wrapObjList(root as? List<*> ?: return emptyList())
    }
    if (isSimpleKey(path)) {
        val list = (root as? Map<*, *>)?.get(path) as? List<*> ?: return emptyList()
        return wrapObjList(list)
    }
    if (path.endsWith("[*]") && path.length > 3) {
        val key = path.substring(0, path.length - 3)
        if (isSimpleKey(key)) {
            val list = (root as? Map<*, *>)?.get(key) as? List<*> ?: return emptyList()
            return wrapObjList(list)
        }
    }
    val list = evalPick(root, path) as? List<*> ?: return emptyList()
    return wrapObjList(list)
}

private fun wrapObjList(raw: List<*>): List<JMap> =
    if (raw.isEmpty()) emptyList() else FilteredObjList(raw)

/**
 * Zero-copy, thread-safe read-only [List] view filtering [raw] to [JMap] elements:
 * - Sequential iteration (`.asSequence()`, `for`, `filter`) streams directly over [raw] without
 *   building an index array or allocating coroutine state machines.
 * - Indexed access (`size`, `get`) computes [validIndices] lazily once (and stores `null` with zero
 *   `IntArray` allocation when all elements in [raw] are already maps).
 */
private class FilteredObjList(private val raw: List<*>) : AbstractList<JMap>() {
    private val validIndices: IntArray? by lazy {
        var firstNonMap = -1
        for (i in raw.indices) {
            if (raw[i] !is Map<*, *>) {
                firstNonMap = i
                break
            }
        }
        if (firstNonMap == -1) {
            null
        } else {
            val indices = IntArray(raw.size - 1)
            var count = 0
            for (i in 0 until firstNonMap) {
                indices[count++] = i
            }
            for (i in (firstNonMap + 1) until raw.size) {
                if (raw[i] is Map<*, *>) {
                    indices[count++] = i
                }
            }
            indices.copyOf(count)
        }
    }

    override val size: Int
        get() = validIndices?.size ?: raw.size

    override fun isEmpty(): Boolean {
        for (item in raw) {
            if (item is Map<*, *>) return false
        }
        return true
    }

    @Suppress("UNCHECKED_CAST")
    override fun get(index: Int): JMap {
        val idx = validIndices
        if (idx == null) {
            if (index !in 0 until raw.size) {
                throw IndexOutOfBoundsException("Index $index out of bounds for length ${raw.size}")
            }
            return raw[index] as JMap
        }
        if (index !in 0 until idx.size) {
            throw IndexOutOfBoundsException("Index $index out of bounds for length ${idx.size}")
        }
        return raw[idx[index]] as JMap
    }

    override fun iterator(): Iterator<JMap> = object : AbstractIterator<JMap>() {
        private var cursor = 0

        @Suppress("UNCHECKED_CAST")
        override fun computeNext() {
            while (cursor < raw.size) {
                val item = raw[cursor++]
                if (item is Map<*, *>) {
                    setNext(item as JMap)
                    return
                }
            }
            done()
        }
    }
}

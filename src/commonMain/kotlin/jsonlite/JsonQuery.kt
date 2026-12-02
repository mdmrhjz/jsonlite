package jsonlite

/**
 * Safely navigates nested maps and lists using dot, quoted, escaped, and bracket notation.
 *
 * Examples:
 * - `doc.pick("org.users[0].name")`
 * - `doc.pick("org.users[-1].email")`
 * - `doc.pick("org.users[*].name")` (fans out across all users)
 * - `doc.pick("org.users[0..2].id")`
 * - `doc.pick("hosts.\"192.168.1.1\".port")`
 * - `doc.pick("hosts['192.168.1.1'].port")`
 * - `doc.pick("hosts.192\\.168\\.1\\.1.port")`
 * - `list.pick("[0].title")`
 *
 * @return The resolved value, or `null` if any path segment is missing or invalid.
 */
fun Any?.pick(path: String): Any? {
    val steps = parseReadPath(path) ?: return null
    return evalSteps(this, steps, stepIndex = 0)
}

private fun evalSteps(node: Any?, steps: List<ReadStep>, stepIndex: Int): Any? {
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

// -----------------------------------------------------------------------------
// Typed path accessors (strictly non-wrapping and non-saturating)
// -----------------------------------------------------------------------------

private const val LONG_MIN_DOUBLE = -9223372036854775808.0 // -2^63 (exact in IEEE 754)
private const val LONG_MAX_PLUS_ONE_DOUBLE = 9223372036854775808.0 // +2^63 (exact in IEEE 754)

/** Returns the [String] at [path], or `null` if missing or not a string. */
fun Any?.str(path: String): String? = pick(path) as? String

/**
 * Returns the exact [Int] at [path], or `null` if missing, non-integral, or out of
 * `Int.MIN_VALUE..Int.MAX_VALUE` range (never wraps or saturates).
 */
fun Any?.int(path: String): Int? = when (val value = pick(path)) {
    is Int -> value
    is Short -> value.toInt()
    is Byte -> value.toInt()
    is Long -> if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) value.toInt() else null
    is Double -> {
        if (value.isFinite() && value >= Int.MIN_VALUE.toDouble() && value <= Int.MAX_VALUE.toDouble()) {
            val i = value.toInt()
            if (i.toDouble() == value) i else null
        } else {
            null
        }
    }
    is Float -> {
        val d = value.toDouble()
        if (d.isFinite() && d >= Int.MIN_VALUE.toDouble() && d <= Int.MAX_VALUE.toDouble()) {
            val i = value.toInt()
            if (i.toFloat() == value) i else null
        } else {
            null
        }
    }
    is JsonNumber -> value.toExactIntOrNull()
    else -> null
}

/**
 * Returns the exact [Long] at [path], or `null` if missing, non-integral, or out of
 * `Long.MIN_VALUE..Long.MAX_VALUE` range (never wraps or saturates).
 */
fun Any?.long(path: String): Long? = when (val value = pick(path)) {
    is Long -> value
    is Int -> value.toLong()
    is Short -> value.toLong()
    is Byte -> value.toLong()
    is Double -> {
        if (value.isFinite() && value >= LONG_MIN_DOUBLE && value < LONG_MAX_PLUS_ONE_DOUBLE) {
            val l = value.toLong()
            if (l.toDouble() == value) l else null
        } else {
            null
        }
    }
    is Float -> {
        val d = value.toDouble()
        if (d.isFinite() && d >= LONG_MIN_DOUBLE && d < LONG_MAX_PLUS_ONE_DOUBLE) {
            val l = value.toLong()
            if (l.toFloat() == value) l else null
        } else {
            null
        }
    }
    is JsonNumber -> value.toExactLongOrNull()
    else -> null
}

/** Returns the finite [Double] at [path], or `null` if missing, non-numeric, or non-finite. */
fun Any?.dbl(path: String): Double? = when (val value = pick(path)) {
    is Double -> value.takeIf { it.isFinite() }
    is Float -> value.toDouble().takeIf { it.isFinite() }
    is Number -> value.toDouble().takeIf { it.isFinite() }
    is JsonNumber -> value.toDoubleOrNull()
    else -> null
}

/** Returns a lossless [JsonNumber] at [path], or `null` if missing or not a finite number. */
fun Any?.num(path: String): JsonNumber? = when (val value = pick(path)) {
    is JsonNumber -> value
    is Double -> if (value.isFinite()) JsonNumber(value.toString()) else null
    is Float -> if (value.isFinite()) JsonNumber(value.toString()) else null
    is Number -> JsonNumber(value.toString())
    else -> null
}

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

package jsonlite

// -----------------------------------------------------------------------------
// Top-level path & typed accessors on Map and List (use withJson { } for Any?)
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
 * @param path Path expression to evaluate against this map.
 * @return The resolved value, or `null` if any path segment is missing or invalid.
 */
fun Map<*, *>.pick(path: String): Any? = evalPick(this, path)

/**
 * Safely navigates this JSON array using bracket and dot notation.
 *
 * Examples:
 * - `list.pick("[0].title")`
 * - `list.pick("[-1].name")`
 * - `list.pick("[*].id")`
 * - `list.pick("[0..2].name")`
 *
 * @param path Path expression to evaluate against this list.
 * @return The resolved value, or `null` if any path segment is missing or invalid.
 */
fun List<*>.pick(path: String): Any? = evalPick(this, path)

/**
 * Returns the [String] at [path] in this map, or `null` if missing or not a string.
 *
 * @param path Path expression to evaluate.
 */
fun Map<*, *>.str(path: String): String? = evalPick(this, path) as? String

/**
 * Returns the [String] at [path] in this list, or `null` if missing or not a string.
 *
 * @param path Path expression to evaluate.
 */
fun List<*>.str(path: String): String? = evalPick(this, path) as? String

/**
 * Returns the exact [Int] at [path] in this map, or `null` if missing, non-integral,
 * or outside `Int.MIN_VALUE..Int.MAX_VALUE` (never wraps or saturates).
 *
 * @param path Path expression to evaluate.
 */
fun Map<*, *>.int(path: String): Int? = evalInt(evalPick(this, path))

/**
 * Returns the exact [Int] at [path] in this list, or `null` if missing, non-integral,
 * or outside `Int.MIN_VALUE..Int.MAX_VALUE` (never wraps or saturates).
 *
 * @param path Path expression to evaluate.
 */
fun List<*>.int(path: String): Int? = evalInt(evalPick(this, path))

/**
 * Returns the exact [Long] at [path] in this map, or `null` if missing, non-integral,
 * or outside `Long.MIN_VALUE..Long.MAX_VALUE` (never wraps or saturates).
 *
 * @param path Path expression to evaluate.
 */
fun Map<*, *>.long(path: String): Long? = evalLong(evalPick(this, path))

/**
 * Returns the exact [Long] at [path] in this list, or `null` if missing, non-integral,
 * or outside `Long.MIN_VALUE..Long.MAX_VALUE` (never wraps or saturates).
 *
 * @param path Path expression to evaluate.
 */
fun List<*>.long(path: String): Long? = evalLong(evalPick(this, path))

/**
 * Returns the finite [Double] at [path] in this map, or `null` if missing, non-numeric, or non-finite.
 *
 * @param path Path expression to evaluate.
 */
fun Map<*, *>.dbl(path: String): Double? = evalDbl(evalPick(this, path))

/**
 * Returns the finite [Double] at [path] in this list, or `null` if missing, non-numeric, or non-finite.
 *
 * @param path Path expression to evaluate.
 */
fun List<*>.dbl(path: String): Double? = evalDbl(evalPick(this, path))

/**
 * Returns a lossless [JsonNumber] at [path] in this map, or `null` if missing or not a finite number.
 *
 * @param path Path expression to evaluate.
 */
fun Map<*, *>.num(path: String): JsonNumber? = evalNum(evalPick(this, path))

/**
 * Returns a lossless [JsonNumber] at [path] in this list, or `null` if missing or not a finite number.
 *
 * @param path Path expression to evaluate.
 */
fun List<*>.num(path: String): JsonNumber? = evalNum(evalPick(this, path))

/**
 * Returns the [Boolean] at [path] in this map, or `null` if missing or not a boolean.
 *
 * @param path Path expression to evaluate.
 */
fun Map<*, *>.bool(path: String): Boolean? = evalPick(this, path) as? Boolean

/**
 * Returns the [Boolean] at [path] in this list, or `null` if missing or not a boolean.
 *
 * @param path Path expression to evaluate.
 */
fun List<*>.bool(path: String): Boolean? = evalPick(this, path) as? Boolean

/**
 * Returns all JSON object maps in the list at [path] within this map, ignoring non-map elements.
 *
 * @param path Path expression pointing to a JSON array.
 * @return List of [JMap] entries, or an empty list if [path] is missing or not a list.
 */
fun Map<*, *>.objs(path: String): List<JMap> = evalObjs(this, path)

/**
 * Returns all JSON object maps in the list at [path] within this list, ignoring non-map elements.
 *
 * @param path Path expression pointing to a JSON array.
 * @return List of [JMap] entries, or an empty list if [path] is missing or not a list.
 */
fun List<*>.objs(path: String): List<JMap> = evalObjs(this, path)

/**
 * Recursively collects all values associated with [key] anywhere in this map
 * in pre-order depth-first order.
 *
 * @param key Exact object key name to search for.
 * @return All matched values (including explicit `null` values), or an empty list if none are found.
 * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
 */
fun Map<*, *>.findAll(key: String): List<Any?> = evalFindAll(this, key)

/**
 * Recursively collects all values associated with [key] anywhere in this list
 * in pre-order depth-first order.
 *
 * @param key Exact object key name to search for.
 * @return All matched values (including explicit `null` values), or an empty list if none are found.
 * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
 */
fun List<*>.findAll(key: String): List<Any?> = evalFindAll(this, key)

// -----------------------------------------------------------------------------
// Internal evaluation engines (shared with JsonScope & RelationalScope)
// -----------------------------------------------------------------------------

private const val LONG_MIN_DOUBLE = -9223372036854775808.0 // -2^63 (exact in IEEE 754)
private const val LONG_MAX_PLUS_ONE_DOUBLE = 9223372036854775808.0 // +2^63 (exact in IEEE 754)

/** Evaluates a read [path] against [root], returning `null` if invalid or unresolved. */
internal fun evalPick(root: Any?, path: String): Any? {
    val steps = parseReadPath(path) ?: return null
    return evalSteps(root, steps, stepIndex = 0)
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

/** Strictly converts [value] to an exact [Int] without wrapping or saturating. */
internal fun evalInt(value: Any?): Int? = when (value) {
    is JsonNumber -> value.toExactIntOrNull()
    is Long -> if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) value.toInt() else null
    is Number -> {
        val d = value.toDouble()
        if (d.isFinite() && d >= Int.MIN_VALUE.toDouble() && d <= Int.MAX_VALUE.toDouble()) {
            val i = d.toInt()
            if (i.toDouble() == d) i else null
        } else {
            null
        }
    }
    else -> null
}

/** Strictly converts [value] to an exact [Long] without wrapping or saturating. */
internal fun evalLong(value: Any?): Long? = when (value) {
    is JsonNumber -> value.toExactLongOrNull()
    is Long -> value
    is Number -> {
        val d = value.toDouble()
        if (d.isFinite() && d >= LONG_MIN_DOUBLE && d < LONG_MAX_PLUS_ONE_DOUBLE) {
            val l = d.toLong()
            if (l.toDouble() == d) l else null
        } else {
            null
        }
    }
    else -> null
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

/** Resolves [path] against [root] and returns all [JMap] elements from the resulting list. */
@Suppress("UNCHECKED_CAST")
internal fun evalObjs(root: Any?, path: String): List<JMap> =
    (evalPick(root, path) as? List<*>).orEmpty().mapNotNull { it as? JMap }

private sealed interface FindFrame {
    val container: Any

    class MapFrame(
        override val container: Any,
        val entries: List<Map.Entry<*, *>>,
        var index: Int = 0
    ) : FindFrame

    class ListFrame(
        override val container: Any,
        val items: List<*>,
        var index: Int = 0
    ) : FindFrame
}

/**
 * Iterative DFS pre-order search for [key] with cycle detection and nesting depth guards.
 */
internal fun evalFindAll(root: Any?, key: String): List<Any?> {
    if (root !is Map<*, *> && root !is List<*>) return emptyList()

    val results = ArrayList<Any?>()
    val stack = ArrayList<FindFrame>()

    fun pushContainer(node: Any?) {
        when (node) {
            is Map<*, *> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum findAll nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                for (frame in stack) {
                    if (frame.container === node) {
                        throw IllegalArgumentException("Circular reference detected during findAll")
                    }
                }
                if (node.isNotEmpty()) {
                    stack += FindFrame.MapFrame(node, node.entries.toList())
                }
            }
            is List<*> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum findAll nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                for (frame in stack) {
                    if (frame.container === node) {
                        throw IllegalArgumentException("Circular reference detected during findAll")
                    }
                }
                if (node.isNotEmpty()) {
                    stack += FindFrame.ListFrame(node, node)
                }
            }
        }
    }

    pushContainer(root)

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is FindFrame.MapFrame -> {
                if (frame.index == frame.entries.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val entry = frame.entries[frame.index++]
                    if (entry.key == key) results += entry.value
                    pushContainer(entry.value)
                }
            }
            is FindFrame.ListFrame -> {
                if (frame.index == frame.items.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    pushContainer(frame.items[frame.index++])
                }
            }
        }
    }

    return results
}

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

/** Returns the [String] at [path] in this map, or `null` if missing or not a string. */
fun Map<*, *>.str(path: String): String? = evalPick(this, path) as? String

/** Returns the [String] at [path] in this list, or `null` if missing or not a string. */
fun List<*>.str(path: String): String? = evalPick(this, path) as? String

/**
 * Returns the exact [Int] at [path] in this map, or `null` if missing, non-integral,
 * or outside `Int.MIN_VALUE..Int.MAX_VALUE` (never wraps or saturates).
 */
fun Map<*, *>.int(path: String): Int? = evalInt(evalPick(this, path))

/**
 * Returns the exact [Int] at [path] in this list, or `null` if missing, non-integral,
 * or outside `Int.MIN_VALUE..Int.MAX_VALUE` (never wraps or saturates).
 */
fun List<*>.int(path: String): Int? = evalInt(evalPick(this, path))

/**
 * Returns the exact [Long] at [path] in this map, or `null` if missing, non-integral,
 * or outside `Long.MIN_VALUE..Long.MAX_VALUE` (never wraps or saturates).
 */
fun Map<*, *>.long(path: String): Long? = evalLong(evalPick(this, path))

/**
 * Returns the exact [Long] at [path] in this list, or `null` if missing, non-integral,
 * or outside `Long.MIN_VALUE..Long.MAX_VALUE` (never wraps or saturates).
 */
fun List<*>.long(path: String): Long? = evalLong(evalPick(this, path))

/** Returns the finite [Double] at [path] in this map, or `null` if missing, non-numeric, or non-finite. */
fun Map<*, *>.dbl(path: String): Double? = evalDbl(evalPick(this, path))

/** Returns the finite [Double] at [path] in this list, or `null` if missing, non-numeric, or non-finite. */
fun List<*>.dbl(path: String): Double? = evalDbl(evalPick(this, path))

/** Returns a lossless [JsonNumber] at [path] in this map, or `null` if missing or not a finite number. */
fun Map<*, *>.num(path: String): JsonNumber? = evalNum(evalPick(this, path))

/** Returns a lossless [JsonNumber] at [path] in this list, or `null` if missing or not a finite number. */
fun List<*>.num(path: String): JsonNumber? = evalNum(evalPick(this, path))

/** Returns the [Boolean] at [path] in this map, or `null` if missing or not a boolean. */
fun Map<*, *>.bool(path: String): Boolean? = evalPick(this, path) as? Boolean

/** Returns the [Boolean] at [path] in this list, or `null` if missing or not a boolean. */
fun List<*>.bool(path: String): Boolean? = evalPick(this, path) as? Boolean

/** Returns all JSON object maps in the list at [path] within this map, ignoring non-map elements. */
fun Map<*, *>.objs(path: String): List<JMap> = evalObjs(this, path)

/** Returns all JSON object maps in the list at [path] within this list, ignoring non-map elements. */
fun List<*>.objs(path: String): List<JMap> = evalObjs(this, path)

// -----------------------------------------------------------------------------
// Internal evaluation engines (shared with JsonScope, JsonStream, RelationalScope)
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

/**
 * Lazily streams [JMap] objects located at [path] without allocating intermediate lists.
 *
 * - For direct paths without projections (e.g., `"users"`, `"data.orders"`), resolves the
 *   target list in O(depth) and streams its [JMap] elements directly.
 * - For paths containing projections (e.g., `"users[0..10]"`, `"depts[*].employees[*]"`),
 *   fans out lazily across slices/wildcards so downstream `limit`/`firstOrNull` short-circuits
 *   before visiting untouched branches.
 */
internal fun evalObjSequence(root: Any?, path: String): Sequence<JMap> {
    val steps = parseReadPath(path) ?: return emptySequence()
    val hasProjection = steps.any {
        it is ReadStep.Wildcard || it is ReadStep.Slice || it is ReadStep.MultiIndex
    }

    if (!hasProjection) {
        val target = evalSteps(root, steps, stepIndex = 0)
        return (target as? List<*>)?.asSequence()?.filterIsInstance<JMap>() ?: emptySequence()
    }

    return evalProjectedSequence(root, steps, stepIndex = 0).filterIsInstance<JMap>()
}

private fun evalProjectedSequence(
    node: Any?,
    steps: List<ReadStep>,
    stepIndex: Int
): Sequence<Any?> = sequence {
    if (stepIndex == steps.size) {
        yield(node)
        return@sequence
    }
    if (node == null) return@sequence

    when (val step = steps[stepIndex]) {
        is ReadStep.Key -> {
            val next = (node as? Map<*, *>)?.get(step.name) ?: return@sequence
            yieldAll(evalProjectedSequence(next, steps, stepIndex + 1))
        }
        is ReadStep.Index -> {
            val list = node as? List<*> ?: return@sequence
            val resolved = resolveExistingIndex(list.size, step.index) ?: return@sequence
            yieldAll(evalProjectedSequence(list[resolved], steps, stepIndex + 1))
        }
        is ReadStep.Wildcard -> {
            val list = node as? List<*> ?: return@sequence
            val nextStep = steps.getOrNull(stepIndex + 1)
            if (nextStep != null && nextStep !is ReadStep.Key) {
                // Chained bracket directly on projected list (e.g. users[*][0])
                yieldAll(evalProjectedSequence(list, steps, stepIndex + 1))
            } else {
                for (item in list) {
                    yieldAll(evalProjectedSequence(item, steps, stepIndex + 1))
                }
            }
        }
        is ReadStep.Slice -> {
            val list = node as? List<*> ?: return@sequence
            if (list.isEmpty()) return@sequence
            val resolvedStart = step.start?.let { if (it < 0) list.size + it else it } ?: 0
            val resolvedEnd = step.end?.let { if (it < 0) list.size + it else it } ?: list.lastIndex
            val start = resolvedStart.coerceAtLeast(0)
            val end = resolvedEnd.coerceAtMost(list.lastIndex)
            if (start > end) return@sequence

            val nextStep = steps.getOrNull(stepIndex + 1)
            if (nextStep != null && nextStep !is ReadStep.Key) {
                yieldAll(evalProjectedSequence(list.subList(start, end + 1), steps, stepIndex + 1))
            } else {
                for (i in start..end) {
                    yieldAll(evalProjectedSequence(list[i], steps, stepIndex + 1))
                }
            }
        }
        is ReadStep.MultiIndex -> {
            val list = node as? List<*> ?: return@sequence
            val nextStep = steps.getOrNull(stepIndex + 1)
            if (nextStep != null && nextStep !is ReadStep.Key) {
                val selected = step.indices.mapNotNull { idx ->
                    resolveExistingIndex(list.size, idx)?.let { list[it] }
                }
                yieldAll(evalProjectedSequence(selected, steps, stepIndex + 1))
            } else {
                for (idx in step.indices) {
                    val resolved = resolveExistingIndex(list.size, idx) ?: continue
                    yieldAll(evalProjectedSequence(list[resolved], steps, stepIndex + 1))
                }
            }
        }
    }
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
internal fun evalObjs(root: Any?, path: String): List<JMap> =
    evalObjSequence(root, path).toList()

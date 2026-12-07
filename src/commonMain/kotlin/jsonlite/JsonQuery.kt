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

/**
 * Returns a lossless [JsonNumber] at [path], or `null` if missing or not a finite number.
 *
 * Prefer [Double] or [JsonNumber] over [Float] in hand-built maps: [Float] formats via
 * `Float.toString()` (which varies by platform and can differ from `Float.toDouble()` in [Json.equals]).
 */
fun JMap.num(path: String): JsonNumber? = evalNum(evalPick(this, path))

/** Returns the [Boolean] at [path], or `null` if missing or not a boolean. */
fun JMap.bool(path: String): Boolean? = evalPick(this, path) as? Boolean

/** Returns the JSON array at [path] as a [List], or `null` if missing, `null`, or not a list. */
fun JMap.list(path: String): List<Any?>? = evalPick(this, path) as? List<*>

/**
 * Returns the JSON object at [path] as a [JMap], or `null` if [path] is empty, missing, `null`,
 * or not an object map (eliminating unchecked `pick(...) as? JMap` casts).
 */
fun JMap.obj(path: String): JMap? = evalObj(this, path)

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

/**
 * Returns a zero-copy read-only [Map] view of all [String] entries in the JSON object at [path],
 * skipping `null` and non-string values. Defaults to `""` (this root map); quote `"\"\""` to read a literal `""` key.
 * Do not mutate the underlying map while iterating or sizing the returned view.
 */
fun JMap.strMap(path: String = ""): Map<String, String> = evalStrMap(this, path)

/**
 * Returns a zero-copy read-only [Map] view of all exact [Int] entries in the JSON object at [path]
 * (never wraps or saturates), skipping `null`, fractional, non-numeric, and out-of-range values.
 * Defaults to `""` (this root map).
 */
fun JMap.intMap(path: String = ""): Map<String, Int> = evalIntMap(this, path)

/**
 * Returns a zero-copy read-only [Map] view of all exact [Long] entries in the JSON object at [path]
 * (never wraps or saturates), skipping `null`, fractional, non-numeric, and out-of-range values.
 * Defaults to `""` (this root map).
 */
fun JMap.longMap(path: String = ""): Map<String, Long> = evalLongMap(this, path)

/**
 * Returns a zero-copy read-only [Map] view of all finite [Double] entries in the JSON object at [path],
 * skipping `null`, non-numeric, and non-finite values. Defaults to `""` (this root map).
 */
fun JMap.dblMap(path: String = ""): Map<String, Double> = evalDblMap(this, path)

/**
 * Returns a zero-copy read-only [Map] view of all lossless [JsonNumber] entries in the JSON object at [path],
 * skipping `null`, non-numeric, and non-finite values. Defaults to `""` (this root map).
 */
fun JMap.numMap(path: String = ""): Map<String, JsonNumber> = evalNumMap(this, path)

/**
 * Returns a zero-copy read-only [Map] view of all [Boolean] entries in the JSON object at [path],
 * skipping `null` and non-boolean values. Defaults to `""` (this root map).
 */
fun JMap.boolMap(path: String = ""): Map<String, Boolean> = evalBoolMap(this, path)

/**
 * Returns a zero-copy read-only [Map] view of all JSON array ([List]) entries in the JSON object at [path],
 * skipping `null` and non-list values. Defaults to `""` (this root map).
 */
fun JMap.listMap(path: String = ""): Map<String, List<Any?>> = evalListMap(this, path)

/**
 * Returns a zero-copy read-only [Map] view of all nested JSON object ([JMap]) entries in the JSON object
 * at [path], skipping `null` and non-map values. Defaults to `""` (this root map); quote `"\"\""` to read
 * a literal `""` key.
 *
 * Ideal for dictionary-shaped JSON trees (e.g., `for ((id, item) in doc.objMap("items"))`) with O(1)
 * key lookups and zero copying. Do not mutate the underlying map while iterating or sizing the returned view.
 */
fun JMap.objMap(path: String = ""): Map<String, JMap> = evalObjMap(this, path)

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
            if (stepIndex + 1 == steps.size) return list.toList()
            evalRangeProjection(list, 0, list.lastIndex, steps, stepIndex)
        }
        is ReadStep.Slice -> {
            val list = node as? List<*> ?: return null
            val size = list.size
            if (size == 0) {
                return evalEmptyProjection(steps, stepIndex)
            }
            val rawStart = step.start
            val rawEnd = step.end
            val start = (if (rawStart == null) 0 else if (rawStart < 0) size + rawStart else rawStart)
                .coerceAtLeast(0)
            val end = (if (rawEnd == null) size - 1 else if (rawEnd < 0) size + rawEnd else rawEnd)
                .coerceAtMost(size - 1)
            if (start > end) {
                return evalEmptyProjection(steps, stepIndex)
            }
            if (stepIndex + 1 == steps.size) {
                val count = end - start + 1
                val out = ArrayList<Any?>(count)
                if (list is ArrayList<*>) {
                    var i = start
                    val endExclusive = end + 1
                    while (i < endExclusive) {
                        out.add(list[i])
                        i++
                    }
                } else {
                    val view = if (start == 0 && end == size - 1) list else list.subList(start, end + 1)
                    for (item in view) out.add(item)
                }
                return out
            }
            evalRangeProjection(list, start, end, steps, stepIndex)
        }
        is ReadStep.MultiIndex -> {
            val list = node as? List<*> ?: return null
            evalMultiIndexProjection(list, step.indices, steps, stepIndex)
        }
    }
}

private fun evalEmptyProjection(steps: List<ReadStep>, stepIndex: Int): Any? {
    if (stepIndex + 1 == steps.size) return emptyList<Any?>()
    return when (steps[stepIndex + 1]) {
        is ReadStep.Key -> emptyList<Any?>()
        else -> evalSteps(emptyList<Any?>(), steps, stepIndex + 1)
    }
}

/**
 * Evaluates a non-terminal contiguous list projection (`[*]` or `[start..end]`) without
 * allocating a throwaway intermediate list copy:
 * - A trailing `ReadStep.Key` (e.g., `users[*].name`) runs [projectKeyRange] with a monomorphic
 *   `ArrayList` counted loop and an O(N) iterator fallback for non-`ArrayList` lists.
 * - A deeper key chain fans out directly over `start..end`.
 * - A following bracket step (e.g., `users[1..3][0]`) operates on an O(1) `subList` view
 *   (which never escapes because terminal projections always detach).
 */
private fun evalRangeProjection(
    list: List<*>,
    start: Int,
    end: Int,
    steps: List<ReadStep>,
    stepIndex: Int
): Any? {
    val nextIdx = stepIndex + 1
    val nextStep = steps[nextIdx]
    if (nextStep is ReadStep.Key) {
        val count = end - start + 1
        if (count <= 0) return emptyList<Any?>()
        if (nextIdx + 1 == steps.size) {
            return projectKeyRange(list, start, end + 1, nextStep.name)
        }
        val out = ArrayList<Any?>(count)
        if (list is ArrayList<*>) {
            var i = start
            val endExclusive = end + 1
            while (i < endExclusive) {
                out.add(evalSteps(list[i], steps, nextIdx))
                i++
            }
        } else {
            val view = if (start == 0 && end == list.lastIndex) list else list.subList(start, end + 1)
            for (item in view) {
                out.add(evalSteps(item, steps, nextIdx))
            }
        }
        return out
    }
    val view = if (start == 0 && end == list.lastIndex) list else list.subList(start, end + 1)
    return evalSteps(view, steps, nextIdx)
}

private fun projectKeyRange(
    list: List<*>,
    start: Int,
    endExclusive: Int,
    keyName: String
): ArrayList<Any?> {
    val out = ArrayList<Any?>(endExclusive - start)
    if (list is ArrayList<*>) {
        var i = start
        while (i < endExclusive) {
            val item = list[i]
            out.add(if (item is Map<*, *>) item[keyName] else null)
            i++
        }
    } else {
        val view = if (start == 0 && endExclusive == list.size) list else list.subList(start, endExclusive)
        for (item in view) {
            out.add(if (item is Map<*, *>) item[keyName] else null)
        }
    }
    return out
}

/**
 * Evaluates a multi-index projection (`[0, 2, -1]`) directly into the final list without
 * intermediate copies, preserving valid in-bounds `null` elements just like `[*]` and `[a..b]`
 * and guaranteeing O(N + K) traversal even on non-[RandomAccess] lists.
 */
private fun evalMultiIndexProjection(
    list: List<*>,
    indices: IntArray,
    steps: List<ReadStep>,
    stepIndex: Int
): Any? {
    val source = if (list is RandomAccess || indices.size <= 1) list else ArrayList(list)
    val listSize = source.size
    val nextIdx = stepIndex + 1
    if (nextIdx == steps.size) {
        val out = ArrayList<Any?>(indices.size)
        for (k in indices.indices) {
            val raw = indices[k]
            val resolved = if (raw < 0) listSize + raw else raw
            if (resolved in 0 until listSize) out.add(source[resolved])
        }
        return out
    }
    val nextStep = steps[nextIdx]
    if (nextStep is ReadStep.Key) {
        val out = ArrayList<Any?>(indices.size)
        if (nextIdx + 1 == steps.size) {
            val keyName = nextStep.name
            for (k in indices.indices) {
                val raw = indices[k]
                val resolved = if (raw < 0) listSize + raw else raw
                if (resolved in 0 until listSize) {
                    val item = source[resolved]
                    out.add(if (item is Map<*, *>) item[keyName] else null)
                }
            }
        } else {
            for (k in indices.indices) {
                val raw = indices[k]
                val resolved = if (raw < 0) listSize + raw else raw
                if (resolved in 0 until listSize) {
                    out.add(evalSteps(source[resolved], steps, nextIdx))
                }
            }
        }
        return out
    }
    val selected = ArrayList<Any?>(indices.size)
    for (k in indices.indices) {
        val raw = indices[k]
        val resolved = if (raw < 0) listSize + raw else raw
        if (resolved in 0 until listSize) selected.add(source[resolved])
    }
    return evalSteps(selected, steps, nextIdx)
}

/** Strictly converts [value] to an exact [Int] without wrapping or saturating. */
internal fun evalInt(value: Any?): Int? = when (value) {
    is Long -> if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) value.toInt() else null
    is JsonNumber -> value.toIntOrNull()
    // Double/Float MUST precede Int/Short/Byte so Kotlin/JS never misclassifies fractional/OOB/NaN numbers.
    is Double -> doubleToExactIntOrNull(value)
    is Float -> doubleToExactIntOrNull(value.toDouble())
    is Int -> value
    is Short -> value.toInt()
    is Byte -> value.toInt()
    is Number -> {
        val raw = value.toString()
        if (isValidJsonNumber(raw)) exactIntFromValidJsonNumber(raw) else doubleToExactIntOrNull(value.toDouble())
    }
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
    is JsonNumber -> value.toLongOrNull()
    // Double/Float MUST precede Int/Short/Byte so Kotlin/JS never misclassifies fractional/OOB/NaN numbers.
    is Double -> doubleToExactLongOrNull(value)
    is Float -> doubleToExactLongOrNull(value.toDouble())
    is Int -> value.toLong()
    is Short -> value.toLong()
    is Byte -> value.toLong()
    is Number -> {
        val raw = value.toString()
        if (isValidJsonNumber(raw)) exactLongFromValidJsonNumber(raw) else doubleToExactLongOrNull(value.toDouble())
    }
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
    // Double/Float MUST precede Int/Short/Byte for Kotlin/JS finite checks.
    is Double -> if (!value.isFinite()) null else JsonNumber(formatFiniteNumber(value))
    is Float -> if (!value.isFinite()) null else JsonNumber(formatFiniteNumber(value))
    is Int -> JsonNumber(value.toString())
    is Short -> JsonNumber(value.toString())
    is Byte -> JsonNumber(value.toString())
    is Number -> {
        val raw = value.toString()
        if (isValidJsonNumber(raw)) {
            JsonNumber(raw)
        } else {
            val d = value.toDouble()
            if (!d.isFinite()) null else JsonNumber(formatFiniteNumber(d))
        }
    }
    else -> null
}

/** Resolves [path] against [root] as a [JMap], or returns `null` if missing or not a map. */
@Suppress("UNCHECKED_CAST")
internal fun evalObj(root: Any?, path: String): JMap? {
    val value = evalPick(root, path)
    return if (value is Map<*, *>) value as JMap else null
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
 * Zero-copy read-only [List] view filtering [raw] to [JMap] elements
 * (safe to initialize concurrently; the source list must not be mutated):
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

// -----------------------------------------------------------------------------
// Zero-copy typed dictionary views (*Map)
// -----------------------------------------------------------------------------

private val AS_STRING: (Any?) -> String? = { it as? String }
private val AS_INT: (Any?) -> Int? = ::evalInt
private val AS_LONG: (Any?) -> Long? = ::evalLong
private val AS_DBL: (Any?) -> Double? = ::evalDbl
private val AS_NUM: (Any?) -> JsonNumber? = ::evalNum
private val AS_BOOL: (Any?) -> Boolean? = { it as? Boolean }
private val AS_LIST: (Any?) -> List<Any?>? = { it as? List<*> }
@Suppress("UNCHECKED_CAST")
private val AS_OBJ: (Any?) -> JMap? = { if (it is Map<*, *>) it as JMap else null }

internal fun evalStrMap(root: Any?, path: String): Map<String, String> = wrapTypedMap(root, path, AS_STRING)

internal fun evalIntMap(root: Any?, path: String): Map<String, Int> = wrapTypedMap(root, path, AS_INT)

internal fun evalLongMap(root: Any?, path: String): Map<String, Long> = wrapTypedMap(root, path, AS_LONG)

internal fun evalDblMap(root: Any?, path: String): Map<String, Double> = wrapTypedMap(root, path, AS_DBL)

internal fun evalNumMap(root: Any?, path: String): Map<String, JsonNumber> = wrapTypedMap(root, path, AS_NUM)

internal fun evalBoolMap(root: Any?, path: String): Map<String, Boolean> = wrapTypedMap(root, path, AS_BOOL)

internal fun evalListMap(root: Any?, path: String): Map<String, List<Any?>> = wrapTypedMap(root, path, AS_LIST)

internal fun evalObjMap(root: Any?, path: String): Map<String, JMap> = wrapTypedMap(root, path, AS_OBJ)

private fun <V : Any> wrapTypedMap(root: Any?, path: String, convert: (Any?) -> V?): Map<String, V> {
    if (root == null) return emptyMap()
    val raw = if (path.isEmpty()) root as? Map<*, *> else evalPick(root, path) as? Map<*, *>
    if (raw == null || raw.isEmpty()) return emptyMap()
    return FilteredValueMap(raw, convert)
}

/**
 * Zero-copy read-only [Map] view filtering [raw] to [String]-keyed entries whose values convert
 * to non-null [V] via [convert] (safe to initialize concurrently; the source map must not be mutated):
 * - [get] and [containsKey] run in O(1) directly against [raw] with zero scanning or copying.
 * - [isEmpty] short-circuits on the first matching entry.
 * - Sequential iteration (`for`, `.asSequence()`) streams directly over [raw] without copying.
 * - [size] is computed lazily once only when requested.
 */
private class FilteredValueMap<V : Any>(
    private val raw: Map<*, *>,
    private val convert: (Any?) -> V?
) : AbstractMap<String, V>() {

    private val cachedSize: Int by lazy {
        var count = 0
        for (entry in raw.entries) {
            if (entry.key is String) {
                val rawVal = entry.value
                if (rawVal != null && convert(rawVal) != null) {
                    count++
                }
            }
        }
        count
    }

    override val size: Int
        get() = cachedSize

    override fun isEmpty(): Boolean {
        for (entry in raw.entries) {
            if (entry.key is String) {
                val rawVal = entry.value
                if (rawVal != null && convert(rawVal) != null) {
                    return false
                }
            }
        }
        return true
    }

    override fun containsKey(key: String): Boolean {
        val rawVal = raw[key] ?: return false
        return convert(rawVal) != null
    }

    override fun get(key: String): V? {
        val rawVal = raw[key] ?: return null
        return convert(rawVal)
    }

    override val entries: Set<Map.Entry<String, V>>
        get() = FilteredEntrySet()

    private inner class FilteredEntrySet : AbstractSet<Map.Entry<String, V>>() {
        override val size: Int
            get() = this@FilteredValueMap.size

        override fun isEmpty(): Boolean = this@FilteredValueMap.isEmpty()

        override fun contains(element: Map.Entry<String, V>): Boolean {
            val v = this@FilteredValueMap[element.key] ?: return false
            return v == element.value
        }

        override fun iterator(): Iterator<Map.Entry<String, V>> =
            object : AbstractIterator<Map.Entry<String, V>>() {
                private val rawIter = raw.entries.iterator()

                override fun computeNext() {
                    while (rawIter.hasNext()) {
                        val entry = rawIter.next()
                        val k = entry.key as? String ?: continue
                        val rawVal = entry.value ?: continue
                        val converted = convert(rawVal)
                        if (converted != null) {
                            setNext(FilteredMapEntry(k, converted))
                            return
                        }
                    }
                    done()
                }
            }
    }
}

private class FilteredMapEntry<V>(
    override val key: String,
    override val value: V
) : Map.Entry<String, V> {
    override fun equals(other: Any?): Boolean =
        other is Map.Entry<*, *> && key == other.key && value == other.value

    override fun hashCode(): Int =
        key.hashCode() xor (value?.hashCode() ?: 0)

    override fun toString(): String = "$key=$value"
}

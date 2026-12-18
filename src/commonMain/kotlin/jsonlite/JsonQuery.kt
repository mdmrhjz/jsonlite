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

/**
 * Returns `true` if [path] resolves to an existing map entry or in-bounds list slot in this
 * JSON object, even when the stored value is explicit JSON `null`.
 *
 * Distinguishes a missing property (`{"a":{}}`) from an explicit `null` (`{"a":{"b":null}}`).
 * Returns `false` for empty or syntactically invalid paths. For wildcard, slice, or multi-index
 * paths, returns `true` if at least one matching element satisfies the remaining path.
 */
fun JMap.containsPath(path: String): Boolean = evalContainsPath(this, path)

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
 * or not a JSON object.
 */
fun JMap.obj(path: String): JMap? = evalObj(this, path)

/**
 * Returns a live read-only [List] view of all JSON object maps in the list at [path],
 * skipping non-map elements. Defaults to `""` (empty on a map root; views the root list in [JsonScope]).
 *
 * Matches [pick] semantics directly (does not flatten nested lists). Do not mutate the source list
 * while iterating or indexing the returned view.
 */
fun JMap.objList(path: String = ""): List<JMap> = evalObjList(this, path)

/**
 * Returns a live read-only [List] view of all [String] elements in the JSON array at [path],
 * skipping `null` and non-string values. Defaults to `""`.
 */
fun JMap.strList(path: String = ""): List<String> = evalStrList(this, path)

/**
 * Returns a live read-only [List] view of all exact [Int] elements in the JSON array at [path]
 * (never wraps or saturates), skipping `null`, fractional, non-numeric, and out-of-range values.
 */
fun JMap.intList(path: String = ""): List<Int> = evalIntList(this, path)

/**
 * Returns a live read-only [List] view of all exact [Long] elements in the JSON array at [path]
 * (never wraps or saturates), skipping `null`, fractional, non-numeric, and out-of-range values.
 */
fun JMap.longList(path: String = ""): List<Long> = evalLongList(this, path)

/**
 * Returns a live read-only [List] view of all finite [Double] elements in the JSON array at [path],
 * skipping `null`, non-numeric, and non-finite values.
 */
fun JMap.dblList(path: String = ""): List<Double> = evalDblList(this, path)

/**
 * Returns a live read-only [List] view of all lossless [JsonNumber] elements in the JSON array at [path]
 * (converting mixed `Int`/`Long`/`Double`/`JsonNumber` entries uniformly), skipping `null` and non-finite values.
 */
fun JMap.numList(path: String = ""): List<JsonNumber> = evalNumList(this, path)

/**
 * Returns a live read-only [List] view of all [Boolean] elements in the JSON array at [path],
 * skipping `null` and non-boolean values.
 */
fun JMap.boolList(path: String = ""): List<Boolean> = evalBoolList(this, path)

/**
 * Returns a live read-only [Map] view of all [String] entries in the JSON object at [path],
 * skipping `null` and non-string values. Defaults to `""` (this root map); quote `"\"\""` to read a literal `""` key.
 * Do not mutate the underlying map while iterating or sizing the returned view.
 */
fun JMap.strMap(path: String = ""): Map<String, String> = evalStrMap(this, path)

/**
 * Returns a live read-only [Map] view of all exact [Int] entries in the JSON object at [path]
 * (never wraps or saturates), skipping `null`, fractional, non-numeric, and out-of-range values.
 * Defaults to `""` (this root map).
 */
fun JMap.intMap(path: String = ""): Map<String, Int> = evalIntMap(this, path)

/**
 * Returns a live read-only [Map] view of all exact [Long] entries in the JSON object at [path]
 * (never wraps or saturates), skipping `null`, fractional, non-numeric, and out-of-range values.
 * Defaults to `""` (this root map).
 */
fun JMap.longMap(path: String = ""): Map<String, Long> = evalLongMap(this, path)

/**
 * Returns a live read-only [Map] view of all finite [Double] entries in the JSON object at [path],
 * skipping `null`, non-numeric, and non-finite values. Defaults to `""` (this root map).
 */
fun JMap.dblMap(path: String = ""): Map<String, Double> = evalDblMap(this, path)

/**
 * Returns a live read-only [Map] view of all lossless [JsonNumber] entries in the JSON object at [path],
 * skipping `null`, non-numeric, and non-finite values. Defaults to `""` (this root map).
 */
fun JMap.numMap(path: String = ""): Map<String, JsonNumber> = evalNumMap(this, path)

/**
 * Returns a live read-only [Map] view of all [Boolean] entries in the JSON object at [path],
 * skipping `null` and non-boolean values. Defaults to `""` (this root map).
 */
fun JMap.boolMap(path: String = ""): Map<String, Boolean> = evalBoolMap(this, path)

/**
 * Returns a live read-only [Map] view of all JSON array ([List]) entries in the JSON object at [path],
 * skipping `null` and non-list values. Defaults to `""` (this root map).
 */
fun JMap.listMap(path: String = ""): Map<String, List<Any?>> = evalListMap(this, path)

/**
 * Returns a live read-only [Map] view of all nested JSON object ([JMap]) entries in the JSON object
 * at [path], skipping `null` and non-map values. Defaults to `""` (this root map); quote `"\"\""` to read
 * a literal `""` key.
 *
 * Ideal for dictionary-shaped JSON trees (e.g., `for ((id, item) in doc.objMap("items"))`) with O(1)
 * key lookups. Do not mutate the underlying map while iterating or sizing the returned view.
 */
fun JMap.objMap(path: String = ""): Map<String, JMap> = evalObjMap(this, path)

// -----------------------------------------------------------------------------
// Internal evaluation engines (shared with JsonScope, JsonPath, JsonJoin, JsonNumber)
// -----------------------------------------------------------------------------

private const val LONG_MIN_DOUBLE = -4294967296.0 * 2147483648.0 // -2^63 (exact in IEEE 754)
private const val LONG_MAX_PLUS_ONE_DOUBLE = 4294967296.0 * 2147483648.0 // +2^63 (exact in IEEE 754)

private val PATH_FALLBACK = Any()

/** Evaluates a read [path] against [root], returning `null` if invalid or unresolved. */
internal fun evalPick(root: Any?, path: String): Any? {
    if (root == null) return null
    val len = path.length
    if (len == 0) return null
    val table = PATH_CHAR_CLASS
    var pos = 0
    while (pos < len) {
        val code = path[pos].code
        if (code < 128) {
            val cls = table[code].toInt()
            if (cls != 0) {
                return if (cls == 1) evalPickNestedOrComplex(root, path, pos) else evalPickComplex(root, path)
            }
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
    return evalSteps(root, steps)
}

/**
 * Evaluates whether [path] resolves to an existing map key or in-bounds list slot in [root],
 * returning `true` even when the leaf value is JSON `null` and `false` for empty/invalid paths.
 */
internal fun evalContainsPath(root: Any?, path: String): Boolean {
    if (root == null) return false
    val len = path.length
    if (len == 0) return false
    val table = PATH_CHAR_CLASS
    var pos = 0
    while (pos < len) {
        val code = path[pos].code
        if (code < 128) {
            val cls = table[code].toInt()
            if (cls != 0) {
                return if (cls == 1) {
                    evalContainsPathNestedOrComplex(root, path, pos)
                } else {
                    evalContainsPathComplex(root, path)
                }
            }
        }
        pos++
    }
    return (root as? Map<*, *>)?.containsKey(path) == true
}

private fun evalContainsPathNestedOrComplex(root: Any, path: String, firstDelimPos: Int): Boolean {
    val fast = walkSimpleNestedExists(root, path, firstDelimPos)
    if (fast >= 0) return fast == 1
    return evalContainsPathComplex(root, path)
}

private fun evalContainsPathComplex(root: Any, path: String): Boolean {
    val steps = parseReadPath(path) ?: return false
    return evalStepsContainsPath(root, steps)
}

/**
 * Single-pass zero-allocation existence walker for common unquoted nested paths.
 * Returns `1` if the path exists, `0` if absent, or `-1` to fall back to [parseReadPath].
 */
private fun walkSimpleNestedExists(root: Any, path: String, firstDelimPos: Int): Int {
    val len = path.length
    var pos: Int
    var current: Any?
    var expectNext: Boolean

    if (firstDelimPos > 0) {
        val map = root as? Map<*, *> ?: return 0
        current = map[path.substring(0, firstDelimPos)] ?: return 0
        pos = firstDelimPos
        expectNext = false
    } else {
        if (path[0] == '.') return -1
        current = root
        pos = 0
        expectNext = true
    }

    while (pos < len) {
        if (expectNext) {
            when (path[pos]) {
                '"', '\'', '\\', '.', ']' -> return -1
                '[' -> {
                    if (pos > 0) return -1
                    val closeIdx = path.indexOf(']', startIndex = pos + 1)
                    if (closeIdx <= pos + 1) return -1
                    val idx = parseSimpleIntSlice(path, pos + 1, closeIdx) ?: return -1
                    val list = current as? List<*> ?: return 0
                    val resolved = resolveExistingIndex(list.size, idx)
                    if (resolved < 0) return 0
                    pos = closeIdx + 1
                    if (pos == len) return 1
                    current = list[resolved] ?: return 0
                    expectNext = false
                }
                else -> {
                    val keyStart = pos
                    val table = PATH_CHAR_CLASS
                    while (pos < len) {
                        val code = path[pos].code
                        if (code < 128) {
                            val cls = table[code].toInt()
                            if (cls == 1) break
                            if (cls != 0) return -1
                        }
                        pos++
                    }
                    val map = current as? Map<*, *> ?: return 0
                    val key = path.substring(keyStart, pos)
                    if (pos == len) return if (map.containsKey(key)) 1 else 0
                    current = map[key] ?: return 0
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
                    if (closeIdx <= pos + 1) return -1
                    val idx = parseSimpleIntSlice(path, pos + 1, closeIdx) ?: return -1
                    val list = current as? List<*> ?: return 0
                    val resolved = resolveExistingIndex(list.size, idx)
                    if (resolved < 0) return 0
                    pos = closeIdx + 1
                    if (pos == len) return 1
                    current = list[resolved] ?: return 0
                    expectNext = false
                }
                else -> return -1
            }
        }
    }

    return -1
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
                    if (pos > 0) return PATH_FALLBACK
                    val closeIdx = path.indexOf(']', startIndex = pos + 1)
                    if (closeIdx <= pos + 1) return PATH_FALLBACK
                    val idx = parseSimpleIntSlice(path, pos + 1, closeIdx) ?: return PATH_FALLBACK
                    val list = current as? List<*> ?: return null
                    val resolved = resolveExistingIndex(list.size, idx)
                    if (resolved < 0) return null
                    current = list[resolved] ?: return null
                    pos = closeIdx + 1
                    expectNext = false
                }
                else -> {
                    val keyStart = pos
                    val table = PATH_CHAR_CLASS
                    while (pos < len) {
                        val code = path[pos].code
                        if (code < 128) {
                            val cls = table[code].toInt()
                            if (cls == 1) break
                            if (cls != 0) return PATH_FALLBACK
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
                    val resolved = resolveExistingIndex(list.size, idx)
                    if (resolved < 0) return null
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

// -----------------------------------------------------------------------------
// Iterative Read-Step Evaluator (Zero Call-Stack Recursion)
// -----------------------------------------------------------------------------

/** Flat O(1) slice view that never nests `subList` wrappers even across thousands of chained slices. */
private class ContiguousListView(
    val backing: List<*>,
    val offset: Int,
    override val size: Int
) : AbstractList<Any?>(), RandomAccess {
    override fun get(index: Int): Any? {
        if (index !in 0 until size) {
            throw IndexOutOfBoundsException("Index $index out of bounds for length $size")
        }
        return backing[offset + index]
    }
}

private fun sliceView(list: List<*>, start: Int, end: Int): List<*> {
    if (start > end) return emptyList<Any?>()
    if (start == 0 && end == list.lastIndex) return list
    val count = end - start + 1
    return when {
        list is ContiguousListView -> ContiguousListView(list.backing, list.offset + start, count)
        list is RandomAccess -> ContiguousListView(list, start, count)
        else -> copyRange(list, start, end)
    }
}

private fun copyRange(list: List<*>, start: Int, end: Int): ArrayList<Any?> {
    if (start > end) return ArrayList(0)
    val count = end - start + 1
    val out = ArrayList<Any?>(count)
    if (list is ArrayList<*>) {
        var i = start
        val endExclusive = end + 1
        while (i < endExclusive) {
            out.add(list[i])
            i++
        }
    } else if (list is RandomAccess) {
        var i = start
        val endExclusive = end + 1
        while (i < endExclusive) {
            out.add(list[i])
            i++
        }
    } else {
        var i = 0
        for (item in list) {
            if (i >= start) {
                if (i > end) break
                out.add(item)
            }
            i++
        }
    }
    return out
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
    } else if (list is RandomAccess) {
        var i = start
        while (i < endExclusive) {
            val item = list[i]
            out.add(if (item is Map<*, *>) item[keyName] else null)
            i++
        }
    } else {
        var i = 0
        for (item in list) {
            if (i >= start) {
                if (i >= endExclusive) break
                out.add(if (item is Map<*, *>) item[keyName] else null)
            }
            i++
        }
    }
    return out
}

private class FanOutFrame(
    val source: List<*>,
    val iter: Iterator<*>?,
    var index: Int,
    val endExclusive: Int,
    val nextStepIndex: Int,
    val results: ArrayList<Any?>
) {
    fun hasNext(): Boolean = if (iter != null) iter.hasNext() else index < endExclusive
    fun next(): Any? = if (iter != null) iter.next() else source[index++]
}

/**
 * Tight zero-allocation existence evaluator for compiled linear [JsonPath]s containing only
 * [ReadStep.Key] and [ReadStep.Index] steps.
 */
internal fun evalLinearContainsPath(root: Any, steps: Array<ReadStep>): Boolean {
    val lastIdx = steps.size - 1
    var node: Any = root
    var i = 0
    while (i < lastIdx) {
        val next = when (val step = steps[i++]) {
            is ReadStep.Key -> (node as? Map<*, *>)?.get(step.name)
            is ReadStep.Index -> {
                val list = node as? List<*> ?: return false
                val resolved = resolveExistingIndex(list.size, step.index)
                if (resolved < 0) return false
                list[resolved]
            }
            else -> return false
        } ?: return false
        node = next
    }
    return when (val last = steps[lastIdx]) {
        is ReadStep.Key -> (node as? Map<*, *>)?.containsKey(last.name) == true
        is ReadStep.Index -> {
            val list = node as? List<*> ?: return false
            resolveExistingIndex(list.size, last.index) >= 0
        }
        else -> false
    }
}

private class ExistsFanOutFrame(
    val source: List<*>,
    val iter: Iterator<*>?,
    var index: Int,
    val endExclusive: Int,
    val nextStepIndex: Int
) {
    fun hasNext(): Boolean = if (iter != null) iter.hasNext() else index < endExclusive
    fun next(): Any? = if (iter != null) iter.next() else source[index++]
}

private fun anyKeyInRange(list: List<*>, start: Int, endExclusive: Int, keyName: String): Boolean {
    if (list is RandomAccess) {
        var i = start
        while (i < endExclusive) {
            val item = list[i]
            if (item is Map<*, *> && item.containsKey(keyName)) return true
            i++
        }
        return false
    }
    var i = 0
    for (item in list) {
        if (i >= start) {
            if (i >= endExclusive) break
            if (item is Map<*, *> && item.containsKey(keyName)) return true
        }
        i++
    }
    return false
}

/**
 * Iterative existence evaluator mirroring [evalSteps] semantics across keys, indices, wildcards,
 * slices, and multi-indices, short-circuiting immediately on the first matching slot.
 */
internal fun evalStepsContainsPath(root: Any?, steps: List<ReadStep>): Boolean {
    val totalSteps = steps.size
    if (root == null || totalSteps == 0) return false
    var node: Any? = root
    var stepIndex = 0
    var stack: ArrayList<ExistsFanOutFrame>? = null

    while (true) {
        var deadEnd = false
        while (stepIndex < totalSteps) {
            val current = node
            if (current == null) {
                deadEnd = true
                break
            }
            val isLast = stepIndex == totalSteps - 1
            when (val step = steps[stepIndex]) {
                is ReadStep.Key -> {
                    val map = current as? Map<*, *>
                    if (map == null) {
                        deadEnd = true
                        break
                    }
                    if (isLast) {
                        if (map.containsKey(step.name)) return true
                        deadEnd = true
                        break
                    }
                    node = map[step.name]
                    stepIndex++
                }
                is ReadStep.Index -> {
                    val list = current as? List<*>
                    if (list == null) {
                        deadEnd = true
                        break
                    }
                    val resolved = resolveExistingIndex(list.size, step.index)
                    if (resolved < 0) {
                        deadEnd = true
                        break
                    }
                    if (isLast) return true
                    node = list[resolved]
                    stepIndex++
                }
                is ReadStep.Wildcard -> {
                    val list = current as? List<*>
                    if (list == null) {
                        deadEnd = true
                        break
                    }
                    val nextIdx = stepIndex + 1
                    if (nextIdx == totalSteps) {
                        if (list.isNotEmpty()) return true
                        deadEnd = true
                        break
                    }
                    val nextStep = steps[nextIdx]
                    if (nextStep is ReadStep.Key) {
                        if (list.isEmpty()) {
                            deadEnd = true
                            break
                        }
                        if (nextIdx + 1 == totalSteps) {
                            if (anyKeyInRange(list, 0, list.size, nextStep.name)) return true
                            deadEnd = true
                            break
                        }
                        val frame = if (list is RandomAccess) {
                            ExistsFanOutFrame(list, null, 0, list.size, nextIdx)
                        } else {
                            ExistsFanOutFrame(list, list.iterator(), 0, 0, nextIdx)
                        }
                        val s = stack ?: ArrayList<ExistsFanOutFrame>(4).also { stack = it }
                        s += frame
                        break
                    }
                    node = list
                    stepIndex = nextIdx
                }
                is ReadStep.Slice -> {
                    val list = current as? List<*>
                    if (list == null) {
                        deadEnd = true
                        break
                    }
                    val size = list.size
                    val rawStart = step.start
                    val rawEnd = step.end
                    val start = if (size == 0) 0 else {
                        (if (rawStart == null) 0 else if (rawStart < 0) size + rawStart else rawStart)
                            .coerceAtLeast(0)
                    }
                    val end = if (size == 0) -1 else {
                        (if (rawEnd == null) size - 1 else if (rawEnd < 0) size + rawEnd else rawEnd)
                            .coerceAtMost(size - 1)
                    }
                    val nextIdx = stepIndex + 1
                    if (nextIdx == totalSteps) {
                        if (start <= end) return true
                        deadEnd = true
                        break
                    }
                    val nextStep = steps[nextIdx]
                    if (nextStep is ReadStep.Key) {
                        if (start > end) {
                            deadEnd = true
                            break
                        }
                        if (nextIdx + 1 == totalSteps) {
                            if (anyKeyInRange(list, start, end + 1, nextStep.name)) return true
                            deadEnd = true
                            break
                        }
                        val frame = if (list is RandomAccess) {
                            ExistsFanOutFrame(list, null, start, end + 1, nextIdx)
                        } else {
                            val sliced = copyRange(list, start, end)
                            ExistsFanOutFrame(sliced, null, 0, sliced.size, nextIdx)
                        }
                        val s = stack ?: ArrayList<ExistsFanOutFrame>(4).also { stack = it }
                        s += frame
                        break
                    }
                    node = if (start > end) emptyList<Any?>() else sliceView(list, start, end)
                    stepIndex = nextIdx
                }
                is ReadStep.MultiIndex -> {
                    val list = current as? List<*>
                    if (list == null) {
                        deadEnd = true
                        break
                    }
                    val indices = step.indices
                    val source = if (list is RandomAccess || indices.size <= 1) list else ArrayList(list)
                    val listSize = source.size
                    val nextIdx = stepIndex + 1
                    if (nextIdx == totalSteps) {
                        for (k in indices.indices) {
                            val raw = indices[k]
                            val resolved = if (raw < 0) listSize + raw else raw
                            if (resolved in 0 until listSize) return true
                        }
                        deadEnd = true
                        break
                    }
                    val nextStep = steps[nextIdx]
                    if (nextStep is ReadStep.Key) {
                        if (nextIdx + 1 == totalSteps) {
                            val keyName = nextStep.name
                            for (k in indices.indices) {
                                val raw = indices[k]
                                val resolved = if (raw < 0) listSize + raw else raw
                                if (resolved in 0 until listSize) {
                                    val item = source[resolved]
                                    if (item is Map<*, *> && item.containsKey(keyName)) return true
                                }
                            }
                            deadEnd = true
                            break
                        }
                        val selected = ArrayList<Any?>(indices.size)
                        for (k in indices.indices) {
                            val raw = indices[k]
                            val resolved = if (raw < 0) listSize + raw else raw
                            if (resolved in 0 until listSize) selected.add(source[resolved])
                        }
                        if (selected.isEmpty()) {
                            deadEnd = true
                            break
                        }
                        val s = stack ?: ArrayList<ExistsFanOutFrame>(4).also { stack = it }
                        s += ExistsFanOutFrame(selected, null, 0, selected.size, nextIdx)
                        break
                    }
                    val selected = ArrayList<Any?>(indices.size)
                    for (k in indices.indices) {
                        val raw = indices[k]
                        val resolved = if (raw < 0) listSize + raw else raw
                        if (resolved in 0 until listSize) selected.add(source[resolved])
                    }
                    node = selected
                    stepIndex = nextIdx
                }
            }
        }

        val s = stack
        if (s == null || s.isEmpty()) return false
        if (deadEnd) {
            while (s.isNotEmpty() && !s.last().hasNext()) {
                s.removeAt(s.lastIndex)
            }
            if (s.isEmpty()) return false
        }
        val top = s.last()
        node = top.next()
        stepIndex = top.nextStepIndex
    }
}

/**
 * Tight zero-allocation evaluator for compiled linear [JsonPath]s containing only
 * [ReadStep.Key] and [ReadStep.Index] steps (small enough for direct JIT inlining).
 */
internal fun evalLinearSteps(root: Any, steps: Array<ReadStep>): Any? {
    var node: Any = root
    var i = 0
    val n = steps.size
    while (i < n) {
        val next = when (val step = steps[i++]) {
            is ReadStep.Key -> (node as? Map<*, *>)?.get(step.name)
            is ReadStep.Index -> {
                val list = node as? List<*> ?: return null
                val resolved = resolveExistingIndex(list.size, step.index)
                if (resolved < 0) return null
                list[resolved]
            }
            else -> return null
        } ?: return null
        node = next
    }
    return node
}

/**
 * Compact iterative path evaluator: keeps straight-line `Key`/`Index` walks and single-key
 * projections (`events[*].statusCode`) small and fast for JIT inlining, delegating deeper
 * fan-out chains to [evalStepsWithFanOut] with zero call-stack recursion.
 */
internal fun evalSteps(root: Any?, steps: List<ReadStep>): Any? {
    val totalSteps = steps.size
    var node: Any? = root
    var stepIndex = 0

    while (stepIndex < totalSteps) {
        val current = node ?: return null
        when (val step = steps[stepIndex]) {
            is ReadStep.Key -> {
                val map = current as? Map<*, *> ?: return null
                node = map[step.name]
                stepIndex++
            }
            is ReadStep.Index -> {
                val list = current as? List<*> ?: return null
                val resolved = resolveExistingIndex(list.size, step.index)
                if (resolved < 0) return null
                node = list[resolved]
                stepIndex++
            }
            is ReadStep.Wildcard -> {
                val list = current as? List<*> ?: return null
                val nextIdx = stepIndex + 1
                if (nextIdx == totalSteps) return copyRange(list, 0, list.lastIndex)
                val nextStep = steps[nextIdx]
                if (nextStep is ReadStep.Key) {
                    if (list.isEmpty()) return emptyList<Any?>()
                    if (nextIdx + 1 == totalSteps) {
                        return projectKeyRange(list, 0, list.size, nextStep.name)
                    }
                    val frame = if (list is RandomAccess) {
                        FanOutFrame(list, null, 0, list.size, nextIdx, ArrayList(list.size))
                    } else {
                        FanOutFrame(list, list.iterator(), 0, 0, nextIdx, ArrayList())
                    }
                    return evalStepsWithFanOut(frame, steps)
                }
                node = list
                stepIndex = nextIdx
            }
            is ReadStep.Slice -> {
                val list = current as? List<*> ?: return null
                val size = list.size
                val rawStart = step.start
                val rawEnd = step.end
                val start = if (size == 0) 0 else {
                    (if (rawStart == null) 0 else if (rawStart < 0) size + rawStart else rawStart)
                        .coerceAtLeast(0)
                }
                val end = if (size == 0) -1 else {
                    (if (rawEnd == null) size - 1 else if (rawEnd < 0) size + rawEnd else rawEnd)
                        .coerceAtMost(size - 1)
                }
                val nextIdx = stepIndex + 1
                if (nextIdx == totalSteps) {
                    return if (start > end) emptyList<Any?>() else copyRange(list, start, end)
                }
                val nextStep = steps[nextIdx]
                if (nextStep is ReadStep.Key) {
                    if (start > end) return emptyList<Any?>()
                    if (nextIdx + 1 == totalSteps) {
                        return projectKeyRange(list, start, end + 1, nextStep.name)
                    }
                    val frame = if (list is RandomAccess) {
                        FanOutFrame(list, null, start, end + 1, nextIdx, ArrayList(end - start + 1))
                    } else {
                        val sliced = copyRange(list, start, end)
                        FanOutFrame(sliced, null, 0, sliced.size, nextIdx, ArrayList(sliced.size))
                    }
                    return evalStepsWithFanOut(frame, steps)
                }
                node = if (start > end) emptyList<Any?>() else sliceView(list, start, end)
                stepIndex = nextIdx
            }
            is ReadStep.MultiIndex -> {
                val list = current as? List<*> ?: return null
                val indices = step.indices
                val source = if (list is RandomAccess || indices.size <= 1) list else ArrayList(list)
                val listSize = source.size
                val nextIdx = stepIndex + 1
                if (nextIdx == totalSteps) {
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
                    if (nextIdx + 1 == totalSteps) {
                        val out = ArrayList<Any?>(indices.size)
                        val keyName = nextStep.name
                        for (k in indices.indices) {
                            val raw = indices[k]
                            val resolved = if (raw < 0) listSize + raw else raw
                            if (resolved in 0 until listSize) {
                                val item = source[resolved]
                                out.add(if (item is Map<*, *>) item[keyName] else null)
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
                    if (selected.isEmpty()) return emptyList<Any?>()
                    return evalStepsWithFanOut(
                        FanOutFrame(selected, null, 0, selected.size, nextIdx, ArrayList(selected.size)),
                        steps
                    )
                }
                val selected = ArrayList<Any?>(indices.size)
                for (k in indices.indices) {
                    val raw = indices[k]
                    val resolved = if (raw < 0) listSize + raw else raw
                    if (resolved in 0 until listSize) selected.add(source[resolved])
                }
                node = selected
                stepIndex = nextIdx
            }
        }
    }

    return node
}

/**
 * Out-of-line iterative fan-out driver for multi-step projections (`a[*].b.c`, `a[*].b[*].c`).
 */
private fun evalStepsWithFanOut(initialFrame: FanOutFrame, steps: List<ReadStep>): Any? {
    val totalSteps = steps.size
    val stack = ArrayList<FanOutFrame>(4)
    stack += initialFrame
    var node: Any? = initialFrame.next()
    var stepIndex = initialFrame.nextStepIndex

    while (true) {
        var completed = false
        var result: Any? = null

        while (stepIndex < totalSteps) {
            val current = node
            if (current == null) {
                result = null
                completed = true
                break
            }
            when (val step = steps[stepIndex]) {
                is ReadStep.Key -> {
                    val map = current as? Map<*, *>
                    if (map == null) {
                        result = null
                        completed = true
                        break
                    }
                    node = map[step.name]
                    stepIndex++
                }
                is ReadStep.Index -> {
                    val list = current as? List<*>
                    if (list == null) {
                        result = null
                        completed = true
                        break
                    }
                    val resolved = resolveExistingIndex(list.size, step.index)
                    if (resolved < 0) {
                        result = null
                        completed = true
                        break
                    }
                    node = list[resolved]
                    stepIndex++
                }
                is ReadStep.Wildcard -> {
                    val list = current as? List<*>
                    if (list == null) {
                        result = null
                        completed = true
                        break
                    }
                    val nextIdx = stepIndex + 1
                    if (nextIdx == totalSteps) {
                        result = copyRange(list, 0, list.lastIndex)
                        completed = true
                        break
                    }
                    val nextStep = steps[nextIdx]
                    if (nextStep is ReadStep.Key) {
                        if (list.isEmpty()) {
                            result = emptyList<Any?>()
                            completed = true
                            break
                        }
                        if (nextIdx + 1 == totalSteps) {
                            result = projectKeyRange(list, 0, list.size, nextStep.name)
                            completed = true
                            break
                        }
                        stack += if (list is RandomAccess) {
                            FanOutFrame(list, null, 0, list.size, nextIdx, ArrayList(list.size))
                        } else {
                            FanOutFrame(list, list.iterator(), 0, 0, nextIdx, ArrayList())
                        }
                        break
                    }
                    node = list
                    stepIndex = nextIdx
                }
                is ReadStep.Slice -> {
                    val list = current as? List<*>
                    if (list == null) {
                        result = null
                        completed = true
                        break
                    }
                    val size = list.size
                    val rawStart = step.start
                    val rawEnd = step.end
                    val start = if (size == 0) 0 else {
                        (if (rawStart == null) 0 else if (rawStart < 0) size + rawStart else rawStart)
                            .coerceAtLeast(0)
                    }
                    val end = if (size == 0) -1 else {
                        (if (rawEnd == null) size - 1 else if (rawEnd < 0) size + rawEnd else rawEnd)
                            .coerceAtMost(size - 1)
                    }
                    val nextIdx = stepIndex + 1
                    if (nextIdx == totalSteps) {
                        result = if (start > end) emptyList<Any?>() else copyRange(list, start, end)
                        completed = true
                        break
                    }
                    val nextStep = steps[nextIdx]
                    if (nextStep is ReadStep.Key) {
                        if (start > end) {
                            result = emptyList<Any?>()
                            completed = true
                            break
                        }
                        if (nextIdx + 1 == totalSteps) {
                            result = projectKeyRange(list, start, end + 1, nextStep.name)
                            completed = true
                            break
                        }
                        stack += if (list is RandomAccess) {
                            FanOutFrame(list, null, start, end + 1, nextIdx, ArrayList(end - start + 1))
                        } else {
                            val sliced = copyRange(list, start, end)
                            FanOutFrame(sliced, null, 0, sliced.size, nextIdx, ArrayList(sliced.size))
                        }
                        break
                    }
                    node = if (start > end) emptyList<Any?>() else sliceView(list, start, end)
                    stepIndex = nextIdx
                }
                is ReadStep.MultiIndex -> {
                    val list = current as? List<*>
                    if (list == null) {
                        result = null
                        completed = true
                        break
                    }
                    val indices = step.indices
                    val source = if (list is RandomAccess || indices.size <= 1) list else ArrayList(list)
                    val listSize = source.size
                    val nextIdx = stepIndex + 1
                    if (nextIdx == totalSteps) {
                        val out = ArrayList<Any?>(indices.size)
                        for (k in indices.indices) {
                            val raw = indices[k]
                            val resolved = if (raw < 0) listSize + raw else raw
                            if (resolved in 0 until listSize) out.add(source[resolved])
                        }
                        result = out
                        completed = true
                        break
                    }
                    val nextStep = steps[nextIdx]
                    if (nextStep is ReadStep.Key) {
                        if (nextIdx + 1 == totalSteps) {
                            val out = ArrayList<Any?>(indices.size)
                            val keyName = nextStep.name
                            for (k in indices.indices) {
                                val raw = indices[k]
                                val resolved = if (raw < 0) listSize + raw else raw
                                if (resolved in 0 until listSize) {
                                    val item = source[resolved]
                                    out.add(if (item is Map<*, *>) item[keyName] else null)
                                }
                            }
                            result = out
                            completed = true
                            break
                        }
                        val selected = ArrayList<Any?>(indices.size)
                        for (k in indices.indices) {
                            val raw = indices[k]
                            val resolved = if (raw < 0) listSize + raw else raw
                            if (resolved in 0 until listSize) selected.add(source[resolved])
                        }
                        if (selected.isEmpty()) {
                            result = emptyList<Any?>()
                            completed = true
                            break
                        }
                        stack += FanOutFrame(selected, null, 0, selected.size, nextIdx, ArrayList(selected.size))
                        break
                    }
                    val selected = ArrayList<Any?>(indices.size)
                    for (k in indices.indices) {
                        val raw = indices[k]
                        val resolved = if (raw < 0) listSize + raw else raw
                        if (resolved in 0 until listSize) selected.add(source[resolved])
                    }
                    node = selected
                    stepIndex = nextIdx
                }
            }
        }

        if (!completed && stepIndex == totalSteps) {
            result = node
            completed = true
        }

        if (completed) {
            while (true) {
                val top = stack.last()
                top.results.add(result)
                if (top.hasNext()) {
                    node = top.next()
                    stepIndex = top.nextStepIndex
                    break
                } else {
                    result = top.results
                    stack.removeAt(stack.lastIndex)
                    if (stack.isEmpty()) return result
                }
            }
        } else {
            val top = stack.last()
            node = top.next()
            stepIndex = top.nextStepIndex
        }
    }
}

internal fun evalListTargetForCompiledPath(root: Any?, steps: List<ReadStep>): List<*>? {
    if (root == null) return null
    if (steps.size == 1 && steps[0] === ReadStep.Wildcard) {
        return root as? List<*>
    }
    if (steps.size == 2 && steps[0] is ReadStep.Key && steps[1] === ReadStep.Wildcard) {
        val key = (steps[0] as ReadStep.Key).name
        return (root as? Map<*, *>)?.get(key) as? List<*>
    }
    return evalSteps(root, steps) as? List<*>
}

// -----------------------------------------------------------------------------
// Strict Scalar Converters (shared with Json.* & views)
// -----------------------------------------------------------------------------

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

/** Allocation-free membership check mirroring [evalNum] for [FilteredValueList] and [FilteredValueMap]. */
internal fun canEvalNum(value: Any?): Boolean = when (value) {
    is JsonNumber -> true
    is Long -> true
    // Double/Float MUST precede Int/Short/Byte for Kotlin/JS finite checks.
    is Double -> value.isFinite()
    is Float -> value.isFinite()
    is Int, is Short, is Byte -> true
    is Number -> isValidJsonNumber(value.toString()) || value.toDouble().isFinite()
    else -> false
}

/** Resolves [path] against [root] as a [JMap], or returns `null` if missing or not a map. */
@Suppress("UNCHECKED_CAST")
internal fun evalObj(root: Any?, path: String): JMap? {
    val value = evalPick(root, path)
    return if (value is Map<*, *>) value as JMap else null
}

// -----------------------------------------------------------------------------
// Live Object & Typed Scalar List Views (*List)
// -----------------------------------------------------------------------------

internal val AS_STRING: (Any?) -> String? = { it as? String }
internal val AS_INT: (Any?) -> Int? = ::evalInt
internal val AS_LONG: (Any?) -> Long? = ::evalLong
internal val AS_DBL: (Any?) -> Double? = ::evalDbl
internal val AS_NUM: (Any?) -> JsonNumber? = ::evalNum
internal val CAN_NUM: (Any?) -> Boolean = ::canEvalNum
internal val AS_BOOL: (Any?) -> Boolean? = { it as? Boolean }
internal val AS_LIST: (Any?) -> List<Any?>? = { it as? List<*> }
@Suppress("UNCHECKED_CAST")
internal val AS_OBJ: (Any?) -> JMap? = { if (it is Map<*, *>) it as JMap else null }

private fun resolveListForView(root: Any?, path: String): List<*>? {
    if (root == null) return null
    if (path.isEmpty() || path == "[*]") {
        return root as? List<*>
    }
    if (isSimpleKey(path)) {
        return (root as? Map<*, *>)?.get(path) as? List<*>
    }
    if (path.endsWith("[*]") && path.length > 3) {
        val key = path.substring(0, path.length - 3)
        if (isSimpleKey(key)) {
            return (root as? Map<*, *>)?.get(key) as? List<*>
        }
    }
    return evalPick(root, path) as? List<*>
}

internal fun evalObjList(root: Any?, path: String): List<JMap> {
    if (root == null) return emptyList()
    if (path.isEmpty() || path == "[*]") {
        return wrapObjList(root as? List<*>)
    }
    if (isSimpleKey(path)) {
        return wrapObjList((root as? Map<*, *>)?.get(path) as? List<*>)
    }
    if (path.endsWith("[*]") && path.length > 3) {
        val key = path.substring(0, path.length - 3)
        if (isSimpleKey(key)) {
            return wrapObjList((root as? Map<*, *>)?.get(key) as? List<*>)
        }
    }
    return wrapObjList(evalPick(root, path) as? List<*>)
}

internal fun wrapObjList(raw: List<*>?): List<JMap> =
    if (raw == null || raw.isEmpty()) emptyList() else FilteredObjList(raw)

internal fun evalStrList(root: Any?, path: String): List<String> =
    wrapTypedListFromRaw(resolveListForView(root, path), AS_STRING)

internal fun evalIntList(root: Any?, path: String): List<Int> =
    wrapTypedListFromRaw(resolveListForView(root, path), AS_INT)

internal fun evalLongList(root: Any?, path: String): List<Long> =
    wrapTypedListFromRaw(resolveListForView(root, path), AS_LONG)

internal fun evalDblList(root: Any?, path: String): List<Double> =
    wrapTypedListFromRaw(resolveListForView(root, path), AS_DBL)

internal fun evalNumList(root: Any?, path: String): List<JsonNumber> =
    wrapTypedListFromRaw(resolveListForView(root, path), AS_NUM, CAN_NUM)

internal fun evalBoolList(root: Any?, path: String): List<Boolean> =
    wrapTypedListFromRaw(resolveListForView(root, path), AS_BOOL)

internal fun <V : Any> wrapTypedListFromRaw(
    raw: List<*>?,
    convert: (Any?) -> V?,
    canConvert: ((Any?) -> Boolean)? = null
): List<V> =
    if (raw == null || raw.isEmpty()) emptyList() else FilteredValueList(raw, convert, canConvert)

/**
 * Live read-only [List] view filtering [raw] to [JMap] elements
 * (safe to initialize concurrently; the source list must not be mutated):
 * - Sequential iteration (`.asSequence()`, `for`, `filter`) streams directly over [raw] in O(N)
 *   using zero-iterator indexed scanning on [RandomAccess] lists and `iterator()` otherwise.
 * - Indexed access (`size`, `get`) computes [validIndices] lazily once (and stores `null` with no
 *   `IntArray` allocation when all elements in [raw] are already maps).
 */
private class FilteredObjList(private val raw: List<*>) : AbstractList<JMap>() {
    private val validIndices: IntArray? by lazy {
        if (raw is RandomAccess) {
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
                for (k in 0 until firstNonMap) {
                    indices[count++] = k
                }
                for (i in (firstNonMap + 1) until raw.size) {
                    if (raw[i] is Map<*, *>) {
                        indices[count++] = i
                    }
                }
                indices.copyOf(count)
            }
        } else {
            var firstNonMap = -1
            var i = 0
            for (item in raw) {
                if (item !is Map<*, *>) {
                    firstNonMap = i
                    break
                }
                i++
            }
            if (firstNonMap == -1) {
                null
            } else {
                val indices = IntArray(raw.size - 1)
                var count = 0
                for (k in 0 until firstNonMap) {
                    indices[count++] = k
                }
                var idx = 0
                for (item in raw) {
                    if (idx > firstNonMap && item is Map<*, *>) {
                        indices[count++] = idx
                    }
                    idx++
                }
                indices.copyOf(count)
            }
        }
    }

    override val size: Int
        get() = validIndices?.size ?: raw.size

    override fun isEmpty(): Boolean {
        if (raw is RandomAccess) {
            for (i in raw.indices) {
                if (raw[i] is Map<*, *>) return false
            }
            return true
        }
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

    override fun iterator(): Iterator<JMap> = if (raw is RandomAccess) {
        object : Iterator<JMap> {
            private val list = raw
            private val size = raw.size
            private var cursor = 0
            private var nextItem: JMap? = null

            @Suppress("UNCHECKED_CAST")
            private fun advance(): Boolean {
                while (cursor < size) {
                    val item = list[cursor++]
                    if (item is Map<*, *>) {
                        nextItem = item as JMap
                        return true
                    }
                }
                return false
            }

            override fun hasNext(): Boolean = nextItem != null || advance()

            override fun next(): JMap {
                val item = nextItem ?: if (advance()) nextItem!! else throw NoSuchElementException()
                nextItem = null
                return item
            }
        }
    } else {
        object : Iterator<JMap> {
            private val rawIter = raw.iterator()
            private var nextItem: JMap? = null

            @Suppress("UNCHECKED_CAST")
            private fun advance(): Boolean {
                while (rawIter.hasNext()) {
                    val item = rawIter.next()
                    if (item is Map<*, *>) {
                        nextItem = item as JMap
                        return true
                    }
                }
                return false
            }

            override fun hasNext(): Boolean = nextItem != null || advance()

            override fun next(): JMap {
                val item = nextItem ?: if (advance()) nextItem!! else throw NoSuchElementException()
                nextItem = null
                return item
            }
        }
    }
}

/**
 * Live read-only [List] view filtering and converting elements of [raw] via [convert]:
 * - Sequential iteration (`.asSequence()`, `for`) streams directly over [raw] in O(N)
 *   using zero-iterator indexed scanning on [RandomAccess] lists and `iterator()` otherwise.
 * - [isEmpty] short-circuits on the first matching element.
 * - Indexed access (`size`, `get`) materializes converted values lazily once so repeated
 *   random lookups run in O(1) without re-running [convert].
 */
private class FilteredValueList<V : Any>(
    private val raw: List<*>,
    private val convert: (Any?) -> V?,
    private val canConvert: ((Any?) -> Boolean)? = null
) : AbstractList<V>() {
    private val materialized: ArrayList<V> by lazy {
        val out = ArrayList<V>(raw.size)
        if (raw is RandomAccess) {
            for (i in raw.indices) {
                val item = raw[i]
                if (item != null) {
                    val converted = convert(item)
                    if (converted != null) out.add(converted)
                }
            }
        } else {
            for (item in raw) {
                if (item != null) {
                    val converted = convert(item)
                    if (converted != null) out.add(converted)
                }
            }
        }
        out
    }

    override val size: Int
        get() = materialized.size

    override fun isEmpty(): Boolean {
        val pred = canConvert
        if (raw is RandomAccess) {
            for (i in raw.indices) {
                val item = raw[i]
                if (item != null && (if (pred != null) pred(item) else convert(item) != null)) return false
            }
            return true
        }
        for (item in raw) {
            if (item != null && (if (pred != null) pred(item) else convert(item) != null)) return false
        }
        return true
    }

    override fun get(index: Int): V = materialized[index]

    override fun iterator(): Iterator<V> = if (raw is RandomAccess) {
        object : Iterator<V> {
            private val list = raw
            private val size = raw.size
            private var cursor = 0
            private var nextItem: V? = null

            private fun advance(): Boolean {
                while (cursor < size) {
                    val item = list[cursor++] ?: continue
                    val converted = convert(item)
                    if (converted != null) {
                        nextItem = converted
                        return true
                    }
                }
                return false
            }

            override fun hasNext(): Boolean = nextItem != null || advance()

            override fun next(): V {
                val item = nextItem ?: if (advance()) nextItem!! else throw NoSuchElementException()
                nextItem = null
                return item
            }
        }
    } else {
        object : Iterator<V> {
            private val rawIter = raw.iterator()
            private var nextItem: V? = null

            private fun advance(): Boolean {
                while (rawIter.hasNext()) {
                    val item = rawIter.next() ?: continue
                    val converted = convert(item)
                    if (converted != null) {
                        nextItem = converted
                        return true
                    }
                }
                return false
            }

            override fun hasNext(): Boolean = nextItem != null || advance()

            override fun next(): V {
                val item = nextItem ?: if (advance()) nextItem!! else throw NoSuchElementException()
                nextItem = null
                return item
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Live Typed Dictionary Views (*Map)
// -----------------------------------------------------------------------------

internal fun evalStrMap(root: Any?, path: String): Map<String, String> = wrapTypedMap(root, path, AS_STRING)

internal fun evalIntMap(root: Any?, path: String): Map<String, Int> = wrapTypedMap(root, path, AS_INT)

internal fun evalLongMap(root: Any?, path: String): Map<String, Long> = wrapTypedMap(root, path, AS_LONG)

internal fun evalDblMap(root: Any?, path: String): Map<String, Double> = wrapTypedMap(root, path, AS_DBL)

internal fun evalNumMap(root: Any?, path: String): Map<String, JsonNumber> =
    wrapTypedMap(root, path, AS_NUM, CAN_NUM)

internal fun evalBoolMap(root: Any?, path: String): Map<String, Boolean> = wrapTypedMap(root, path, AS_BOOL)

internal fun evalListMap(root: Any?, path: String): Map<String, List<Any?>> = wrapTypedMap(root, path, AS_LIST)

internal fun evalObjMap(root: Any?, path: String): Map<String, JMap> = wrapTypedMap(root, path, AS_OBJ)

private fun <V : Any> wrapTypedMap(
    root: Any?,
    path: String,
    convert: (Any?) -> V?,
    canConvert: ((Any?) -> Boolean)? = null
): Map<String, V> {
    if (root == null) return emptyMap()
    val raw = if (path.isEmpty()) root as? Map<*, *> else evalPick(root, path) as? Map<*, *>
    return wrapTypedMapFromRaw(raw, convert, canConvert)
}

internal fun <V : Any> wrapTypedMapFromRaw(
    raw: Map<*, *>?,
    convert: (Any?) -> V?,
    canConvert: ((Any?) -> Boolean)? = null
): Map<String, V> {
    if (raw == null || raw.isEmpty()) return emptyMap()
    return FilteredValueMap(raw, convert, canConvert)
}

/**
 * Live read-only [Map] view filtering [raw] to [String]-keyed entries whose values convert
 * to non-null [V] via [convert] (safe to initialize concurrently; the source map must not be mutated):
 * - [get] and [containsKey] run in O(1) directly against [raw].
 * - [isEmpty] short-circuits on the first matching entry.
 * - Sequential iteration (`for`, `.asSequence()`) streams directly over [raw].
 * - [size] is computed lazily once only when requested.
 */
private class FilteredValueMap<V : Any>(
    private val raw: Map<*, *>,
    private val convert: (Any?) -> V?,
    private val canConvert: ((Any?) -> Boolean)? = null
) : AbstractMap<String, V>() {

    private val cachedSize: Int by lazy {
        var count = 0
        val pred = canConvert
        for (entry in raw.entries) {
            if (entry.key is String) {
                val rawVal = entry.value
                if (rawVal != null && (if (pred != null) pred(rawVal) else convert(rawVal) != null)) {
                    count++
                }
            }
        }
        count
    }

    override val size: Int
        get() = cachedSize

    override fun isEmpty(): Boolean {
        val pred = canConvert
        for (entry in raw.entries) {
            if (entry.key is String) {
                val rawVal = entry.value
                if (rawVal != null && (if (pred != null) pred(rawVal) else convert(rawVal) != null)) {
                    return false
                }
            }
        }
        return true
    }

    override fun containsKey(key: String): Boolean {
        val rawVal = raw[key] ?: return false
        val pred = canConvert
        return if (pred != null) pred(rawVal) else convert(rawVal) != null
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
            object : Iterator<Map.Entry<String, V>> {
                private val rawIter = raw.entries.iterator()
                private var nextEntry: Map.Entry<String, V>? = null

                private fun advance(): Boolean {
                    while (rawIter.hasNext()) {
                        val entry = rawIter.next()
                        val k = entry.key as? String ?: continue
                        val rawVal = entry.value ?: continue
                        val converted = convert(rawVal)
                        if (converted != null) {
                            nextEntry = FilteredMapEntry(k, converted)
                            return true
                        }
                    }
                    return false
                }

                override fun hasNext(): Boolean = nextEntry != null || advance()

                override fun next(): Map.Entry<String, V> {
                    val entry = nextEntry ?: if (advance()) nextEntry!! else throw NoSuchElementException()
                    nextEntry = null
                    return entry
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

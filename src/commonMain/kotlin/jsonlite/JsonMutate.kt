package jsonlite

private const val MAX_LIST_PADDING = 100_000

private sealed interface CopyFrame {
    val source: Any

    class MapFrame(
        override val source: Any,
        val target: JMMap,
        val iterator: Iterator<Map.Entry<*, *>>
    ) : CopyFrame

    class ListFrame(
        override val source: Any,
        val target: MutableList<Any?>,
        val items: List<*>,
        var index: Int = 0
    ) : CopyFrame

    class ArrayFrame(
        override val source: Any,
        val target: Array<Any?>,
        val items: Array<*>,
        var index: Int = 0
    ) : CopyFrame
}

/**
 * Returns an isolated deep mutable copy of this JSON object map using an iterative traversal
 * with cycle detection and nesting depth guards.
 *
 * Maps copy into fresh [LinkedHashMap]s; lists, sets, and sequences copy into fresh [ArrayList]s;
 * object arrays and primitive arrays are cloned deeply so mutations never alias back.
 *
 * For arbitrary `Any?` values, use [Json.copy].
 *
 * @throws IllegalArgumentException if a circular container reference or excessive nesting depth is detected.
 */
@Suppress("UNCHECKED_CAST")
fun JMap.deepCopy(): JMMap = deepCopyBounded(this, MAX_TRAVERSAL_DEPTH) as JMMap

/**
 * Returns an isolated deep mutable copy of this list of JSON objects.
 *
 * @throws IllegalArgumentException if a circular container reference or excessive nesting depth is detected.
 */
@Suppress("UNCHECKED_CAST")
fun List<JMap>.deepCopy(): MutableList<JMMap> =
    deepCopyBounded(this, MAX_TRAVERSAL_DEPTH) as MutableList<JMMap>

internal fun deepCopyBounded(root: Any?, maxDepth: Int): Any? {
    when (root) {
        is ByteArray -> return root.copyOf()
        is ShortArray -> return root.copyOf()
        is IntArray -> return root.copyOf()
        is LongArray -> return root.copyOf()
        is FloatArray -> return root.copyOf()
        is DoubleArray -> return root.copyOf()
        is BooleanArray -> return root.copyOf()
        is CharArray -> return root.copyOf()
        is Map<*, *>, is Iterable<*>, is Sequence<*>, is Array<*> -> Unit
        else -> return root
    }

    val stack = ArrayList<CopyFrame>()

    fun checkEnterContainer(container: Any) {
        if (stack.size >= maxDepth) {
            throw IllegalArgumentException(
                "Maximum deepCopy nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        var i = 0
        val depth = stack.size
        while (i < depth) {
            if (stack[i].source === container) {
                throw IllegalArgumentException("Circular reference detected during deepCopy")
            }
            i++
        }
    }

    fun prepare(value: Any?): Any? = when (value) {
        null, is String, is Number, is Boolean, is JsonNumber -> value
        is Map<*, *> -> {
            checkEnterContainer(value)
            val copy: JMMap = LinkedHashMap(mapCapacity(value.size))
            if (value.isNotEmpty()) {
                stack += CopyFrame.MapFrame(value, copy, value.entries.iterator())
            }
            copy
        }
        is List<*> -> {
            checkEnterContainer(value)
            val copy = ArrayList<Any?>(value.size)
            if (value.isNotEmpty()) {
                stack += CopyFrame.ListFrame(value, copy, value)
            }
            copy
        }
        is Iterable<*> -> {
            checkEnterContainer(value)
            val items = value.toList()
            val copy = ArrayList<Any?>(items.size)
            if (items.isNotEmpty()) {
                stack += CopyFrame.ListFrame(value, copy, items)
            }
            copy
        }
        is Sequence<*> -> {
            checkEnterContainer(value)
            val items = value.toList()
            val copy = ArrayList<Any?>(items.size)
            if (items.isNotEmpty()) {
                stack += CopyFrame.ListFrame(value, copy, items)
            }
            copy
        }
        is Array<*> -> {
            checkEnterContainer(value)
            val copy = arrayOfNulls<Any?>(value.size)
            if (value.isNotEmpty()) {
                stack += CopyFrame.ArrayFrame(value, copy, value)
            }
            copy
        }
        is ByteArray -> value.copyOf()
        is ShortArray -> value.copyOf()
        is IntArray -> value.copyOf()
        is LongArray -> value.copyOf()
        is FloatArray -> value.copyOf()
        is DoubleArray -> value.copyOf()
        is BooleanArray -> value.copyOf()
        is CharArray -> value.copyOf()
        else -> value
    }

    val rootCopy = prepare(root)

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is CopyFrame.MapFrame -> {
                val iter = frame.iterator
                val target = frame.target
                var pushed = false
                while (iter.hasNext()) {
                    val entry = iter.next()
                    val rawKey = entry.key ?: continue
                    val k = if (rawKey is String) rawKey else rawKey.toString()
                    val v = entry.value
                    if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                        target[k] = v
                    } else {
                        val prevSize = stack.size
                        target[k] = prepare(v)
                        if (stack.size > prevSize) {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) stack.removeAt(stack.lastIndex)
            }
            is CopyFrame.ListFrame -> {
                val items = frame.items
                val target = frame.target
                val size = items.size
                var pushed = false
                while (frame.index < size) {
                    val v = items[frame.index++]
                    if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                        target.add(v)
                    } else {
                        val prevSize = stack.size
                        target.add(prepare(v))
                        if (stack.size > prevSize) {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) stack.removeAt(stack.lastIndex)
            }
            is CopyFrame.ArrayFrame -> {
                val items = frame.items
                val target = frame.target
                val size = items.size
                var pushed = false
                while (frame.index < size) {
                    val idx = frame.index++
                    val v = items[idx]
                    if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                        target[idx] = v
                    } else {
                        val prevSize = stack.size
                        target[idx] = prepare(v)
                        if (stack.size > prevSize) {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) stack.removeAt(stack.lastIndex)
            }
        }
    }

    return rootCopy
}

/**
 * Atomically writes [value] at the given [path], automatically creating missing intermediate
 * maps and padding lists with `null` for positive out-of-range indices (up to [MAX_LIST_PADDING]).
 *
 * The entire path is validated before any container is mutated: if a type conflict, negative
 * index underflow, or padding-limit violation occurs, the document remains completely unchanged.
 *
 * @throws IllegalArgumentException if [path] is invalid or list padding exceeds the safety limit.
 * @throws IllegalStateException if an intermediate non-null value conflicts with the required container type.
 * @throws IndexOutOfBoundsException if a negative list index underflows below `0`.
 */
fun JMMap.putAt(path: String, value: Any?) {
    if (isSimpleKey(path)) {
        this[path] = value
        return
    }
    val steps = parseWritePath(path)

    // Phase 1: Dry-run validation (zero mutations until the entire path is verified)
    validatePutPath(steps)

    // Phase 2: Apply mutations cleanly
    var current: Any = this
    for (i in 0 until steps.lastIndex) {
        current = stepOrCreateChild(current, steps[i], steps[i + 1])
    }

    when (val last = steps.last()) {
        is WriteStep.Key -> {
            @Suppress("UNCHECKED_CAST")
            (current as JMMap)[last.name] = value
        }
        is WriteStep.Index -> {
            @Suppress("UNCHECKED_CAST")
            val list = current as MutableList<Any?>
            val resolved = resolveWriteIndex(list.size, last.index)
            list.ensureSize(resolved + 1)
            list[resolved] = value
        }
    }
}

private fun JMMap.validatePutPath(steps: List<WriteStep>) {
    var current: Any? = this

    for (i in 0 until steps.lastIndex) {
        val step = steps[i]
        val nextStep = steps[i + 1]

        current = if (current == null) {
            if (step is WriteStep.Index) {
                val resolved = resolveWriteIndex(0, step.index)
                checkPaddingLimit(resolved + 1)
            }
            null
        } else {
            when (step) {
                is WriteStep.Key -> {
                    val map = current as Map<*, *>
                    val child = map[step.name]
                    if (child == null) {
                        null
                    } else {
                        validateChildContainer(child, step.name, nextStep)
                        child
                    }
                }
                is WriteStep.Index -> {
                    val list = current as List<*>
                    val resolved = resolveWriteIndex(list.size, step.index)
                    checkPaddingLimit((resolved + 1) - list.size)
                    val child = if (resolved < list.size) list[resolved] else null
                    if (child == null) {
                        null
                    } else {
                        validateChildContainer(child, "[$resolved]", nextStep)
                        child
                    }
                }
            }
        }
    }

    val last = steps.last()
    if (last is WriteStep.Index) {
        val listSize = if (current is List<*>) current.size else 0
        val resolved = resolveWriteIndex(listSize, last.index)
        checkPaddingLimit((resolved + 1) - listSize)
    }
}

private fun validateChildContainer(child: Any, label: String, nextStep: WriteStep) {
    when (nextStep) {
        is WriteStep.Key -> {
            if (child !is MutableMap<*, *>) {
                throw IllegalStateException(
                    "Path conflict at '$label': expected mutable JSON object, found ${child::class.simpleName}"
                )
            }
        }
        is WriteStep.Index -> {
            if (child !is MutableList<*>) {
                throw IllegalStateException(
                    "Path conflict at '$label': expected mutable JSON array, found ${child::class.simpleName}"
                )
            }
        }
    }
}

private fun checkPaddingLimit(padCount: Int) {
    if (padCount > MAX_LIST_PADDING) {
        throw IllegalArgumentException(
            "List padding of $padCount elements exceeds maximum allowed ($MAX_LIST_PADDING)"
        )
    }
}

/**
 * Removes the map entry or list element at [path] if it exists; otherwise does nothing.
 *
 * @throws IllegalArgumentException if [path] is empty or syntactically invalid.
 */
fun JMMap.removeAt(path: String) {
    if (isSimpleKey(path)) {
        remove(path)
        return
    }
    when (val target = resolveRemovalTarget(parseWritePath(path))) {
        is RemovalTarget.MapEntry -> target.map.remove(target.key)
        is RemovalTarget.ListItem -> target.list.removeAt(target.index)
        null -> Unit
    }
}

private class MergeFrame(
    val target: JMMap,
    val source: Map<*, *>,
    val iterator: Iterator<Map.Entry<*, *>>
)

/**
 * Iteratively performs a deep override merge of [override] onto this map with cycle and depth guards.
 *
 * This is a deep override merge (not RFC 7396 JSON Merge Patch): when [ignoreNulls] is `false`,
 * `null` entries in [override] write explicit `null` values rather than deleting keys.
 *
 * - Nested maps present in both maps are merged recursively (iteratively on the heap).
 * - All other values (primitives, lists, and explicit `null`s when [ignoreNulls] is `false`)
 *   from [override] replace values in this map.
 * - Neither the receiver nor [override] is ever mutated.
 *
 * @param override Patch map whose entries take precedence over this map.
 * @param ignoreNulls When `true`, skips every `null` map entry in [override] at every map nesting
 * depth (preserving existing keys in this map and omitting `null` fields from newly introduced
 * nested maps), while leaving `null` elements inside lists untouched. Defaults to `false`.
 * @param deepCopy When `true` (default, unlike [shape], because merging combines two existing
 * documents), all containers from both maps are deeply copied so mutating the result never aliases
 * either input. When `false`, only the root map and merged/filtered map branches are shallow-cloned
 * so untouched subtrees and non-map values are shared by reference.
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun JMap.mergeWith(
    override: JMap,
    ignoreNulls: Boolean = false,
    deepCopy: Boolean = true
): JMMap {
    val out: JMMap = if (deepCopy) deepCopy() else shallowCopyMap(this)
    if (override.isEmpty()) return out

    val stack = ArrayList<MergeFrame>()
    stack += MergeFrame(out, override, override.entries.iterator())

    while (stack.isNotEmpty()) {
        val frame = stack.last()
        if (!frame.iterator.hasNext()) {
            stack.removeAt(stack.lastIndex)
            continue
        }

        val entry = frame.iterator.next()
        val rawKey = entry.key ?: continue
        val key = if (rawKey is String) rawKey else rawKey.toString()
        val v = entry.value

        if (ignoreNulls && v == null) continue

        val existing = frame.target[key]

        if (v is Map<*, *> && (existing is Map<*, *> || ignoreNulls)) {
            if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                throw IllegalArgumentException(
                    "Maximum mergeWith nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                )
            }
            var i = 0
            val depth = stack.size
            while (i < depth) {
                if (stack[i].source === v) {
                    throw IllegalArgumentException("Circular reference detected during mergeWith")
                }
                i++
            }

            if (existing is Map<*, *>) {
                if (v.isNotEmpty()) {
                    @Suppress("UNCHECKED_CAST")
                    val childTarget: JMMap = if (deepCopy) {
                        existing as JMMap
                    } else {
                        shallowCopyMap(existing).also { frame.target[key] = it }
                    }
                    stack += MergeFrame(childTarget, v, v.entries.iterator())
                }
            } else {
                // ignoreNulls == true and existing is absent or non-map: create a fresh map and filter v recursively
                val childTarget: JMMap = LinkedHashMap(mapCapacity(v.size))
                frame.target[key] = childTarget
                if (v.isNotEmpty()) {
                    stack += MergeFrame(childTarget, v, v.entries.iterator())
                }
            }
        } else if (deepCopy) {
            val remaining = (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(0)
            frame.target[key] = deepCopyBounded(v, remaining)
        } else {
            frame.target[key] = v
        }
    }

    return out
}

private fun shallowCopyMap(source: Map<*, *>): JMMap {
    val copy: JMMap = LinkedHashMap(mapCapacity(source.size))
    for (entry in source.entries) {
        val rawKey = entry.key ?: continue
        val k = if (rawKey is String) rawKey else rawKey.toString()
        copy[k] = entry.value
    }
    return copy
}

// -----------------------------------------------------------------------------
// Internal traversal helpers (shared with JsonDiff)
// -----------------------------------------------------------------------------

internal sealed interface RemovalTarget {
    data class MapEntry(val map: JMMap, val key: String) : RemovalTarget
    data class ListItem(val list: MutableList<Any?>, val index: Int) : RemovalTarget
}

/**
 * Resolves parsed [steps] to their concrete mutable container and key/index without mutating anything.
 */
@Suppress("UNCHECKED_CAST")
internal fun JMMap.resolveRemovalTarget(steps: List<WriteStep>): RemovalTarget? {
    var current: Any? = this

    for (i in 0 until steps.lastIndex) {
        current = when (val step = steps[i]) {
            is WriteStep.Key -> (current as? Map<*, *>)?.get(step.name) ?: return null
            is WriteStep.Index -> {
                val list = current as? List<*> ?: return null
                val resolved = resolveExistingIndex(list.size, step.index) ?: return null
                list[resolved] ?: return null
            }
        }
    }

    return when (val last = steps.last()) {
        is WriteStep.Key -> {
            val map = current as? JMMap ?: return null
            RemovalTarget.MapEntry(map, last.name)
        }
        is WriteStep.Index -> {
            val list = current as? MutableList<Any?> ?: return null
            val resolved = resolveExistingIndex(list.size, last.index) ?: return null
            RemovalTarget.ListItem(list, resolved)
        }
    }
}

/**
 * Resolves the parent list and target index for a list insertion step (used by [applyDiff]).
 */
@Suppress("UNCHECKED_CAST")
internal fun JMMap.resolveListParent(steps: List<WriteStep>): Pair<MutableList<Any?>, Int>? {
    val last = steps.last() as? WriteStep.Index ?: return null
    var current: Any? = this

    for (i in 0 until steps.lastIndex) {
        current = when (val step = steps[i]) {
            is WriteStep.Key -> (current as? Map<*, *>)?.get(step.name) ?: return null
            is WriteStep.Index -> {
                val list = current as? List<*> ?: return null
                val resolved = resolveExistingIndex(list.size, step.index) ?: return null
                list[resolved] ?: return null
            }
        }
    }

    val list = current as? MutableList<Any?> ?: return null
    return list to last.index
}

@Suppress("UNCHECKED_CAST")
private fun stepOrCreateChild(current: Any, step: WriteStep, nextStep: WriteStep): Any =
    when (step) {
        is WriteStep.Key -> {
            val map = current as JMMap
            when (nextStep) {
                is WriteStep.Key -> {
                    map[step.name] as? JMMap
                        ?: LinkedHashMap<String, Any?>().also { map[step.name] = it }
                }
                is WriteStep.Index -> {
                    map[step.name] as? MutableList<Any?>
                        ?: ArrayList<Any?>().also { map[step.name] = it }
                }
            }
        }
        is WriteStep.Index -> {
            val list = current as MutableList<Any?>
            val resolved = resolveWriteIndex(list.size, step.index)
            list.ensureSize(resolved + 1)
            when (nextStep) {
                is WriteStep.Key -> {
                    list[resolved] as? JMMap
                        ?: LinkedHashMap<String, Any?>().also { list[resolved] = it }
                }
                is WriteStep.Index -> {
                    list[resolved] as? MutableList<Any?>
                        ?: ArrayList<Any?>().also { list[resolved] = it }
                }
            }
        }
    }

private fun MutableList<Any?>.ensureSize(minSize: Int) {
    while (size < minSize) add(null)
}

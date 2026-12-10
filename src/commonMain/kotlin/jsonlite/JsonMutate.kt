package jsonlite

private const val MAX_LIST_PADDING = 100_000
private val ROOT_PARENT_KEY = Any()

private sealed interface CopyFrame {
    val source: Any

    class MapFrame(
        override val source: Any,
        val target: JMMap,
        val iterator: Iterator<Map.Entry<*, *>>
    ) : CopyFrame

    class RandomListFrame(
        override val source: Any,
        val target: MutableList<Any?>,
        val items: List<*>,
        var index: Int = 0
    ) : CopyFrame

    class IterFrame(
        override val source: Any,
        val target: MutableList<Any?>,
        val iterator: Iterator<*>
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

private const val SHALLOW_COPY_DEPTH = 64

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

    return copyShallow(root, depth = 0, maxDepth = maxDepth, anc0 = null, anc1 = null, ancestors = null)
}

private fun copyShallow(
    value: Any?,
    depth: Int,
    maxDepth: Int,
    anc0: Any?,
    anc1: Any?,
    ancestors: Array<Any?>?
): Any? {
    if (value == null || value is String || value is Number || value is Boolean || value is JsonNumber) {
        return value
    }
    when (value) {
        is ByteArray -> return value.copyOf()
        is ShortArray -> return value.copyOf()
        is IntArray -> return value.copyOf()
        is LongArray -> return value.copyOf()
        is FloatArray -> return value.copyOf()
        is DoubleArray -> return value.copyOf()
        is BooleanArray -> return value.copyOf()
        is CharArray -> return value.copyOf()
        is Map<*, *>, is Iterable<*>, is Sequence<*>, is Array<*> -> Unit
        else -> return value
    }

    if (depth >= maxDepth) {
        throw IllegalArgumentException(
            "Maximum deepCopy nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
        )
    }
    if (ancestors != null) {
        var a = 0
        while (a < depth) {
            if (ancestors[a] === value) {
                throw IllegalArgumentException("Circular reference detected during deepCopy")
            }
            a++
        }
    } else {
        if (depth >= 1 && anc0 === value) {
            throw IllegalArgumentException("Circular reference detected during deepCopy")
        }
        if (depth >= 2 && anc1 === value) {
            throw IllegalArgumentException("Circular reference detected during deepCopy")
        }
    }

    if (depth >= SHALLOW_COPY_DEPTH) {
        return deepCopyIterative(value, maxDepth, ancestors!!, baseDepth = depth)
    }

    var anc = ancestors
    var nextAnc0 = anc0
    var nextAnc1 = anc1
    if (anc != null) {
        anc[depth] = value
    } else if (depth == 0) {
        nextAnc0 = value
    } else if (depth == 1) {
        nextAnc1 = value
    } else {
        anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also {
            it[0] = anc0
            it[1] = anc1
            it[2] = value
        }
    }

    // Allocate the shared 64-slot ancestor array lazily once at depth == 1 on the first nested
    // container child so sibling subtrees at depth == 2 (e.g., 6,000 list items) reuse one array.
    val childDepth = depth + 1
    val copied: Any = when (value) {
        is Map<*, *> -> {
            val copy: JMMap = if (value is HashMap<*, *>) {
                LinkedHashMap(mapCapacity(value.size))
            } else {
                LinkedHashMap()
            }
            for (entry in value.entries) {
                val rawKey = entry.key ?: continue
                val k = if (rawKey is String) rawKey else rawKey.toString()
                val v = entry.value
                copy[k] = if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                    v
                } else {
                    if (childDepth == 2 && anc == null && (v is Map<*, *> || v is Iterable<*> || v is Sequence<*> || v is Array<*>)) {
                        anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                    }
                    copyShallow(v, childDepth, maxDepth, nextAnc0, nextAnc1, anc)
                }
            }
            copy
        }
        is ArrayList<*> -> {
            val size = value.size
            val copy = ArrayList<Any?>(size)
            var i = 0
            while (i < size) {
                val v = value[i++]
                copy.add(
                    if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                        v
                    } else {
                        if (childDepth == 2 && anc == null && (v is Map<*, *> || v is Iterable<*> || v is Sequence<*> || v is Array<*>)) {
                            anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                        }
                        copyShallow(v, childDepth, maxDepth, nextAnc0, nextAnc1, anc)
                    }
                )
            }
            copy
        }
        is List<*> -> {
            if (value is RandomAccess) {
                val size = value.size
                val copy = ArrayList<Any?>(size)
                var i = 0
                while (i < size) {
                    val v = value[i++]
                    copy.add(
                        if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                            v
                        } else {
                            if (childDepth == 2 && anc == null && (v is Map<*, *> || v is Iterable<*> || v is Sequence<*> || v is Array<*>)) {
                                anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                            }
                            copyShallow(v, childDepth, maxDepth, nextAnc0, nextAnc1, anc)
                        }
                    )
                }
                copy
            } else {
                val copy = ArrayList<Any?>()
                for (v in value) {
                    copy.add(
                        if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                            v
                        } else {
                            if (childDepth == 2 && anc == null && (v is Map<*, *> || v is Iterable<*> || v is Sequence<*> || v is Array<*>)) {
                                anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                            }
                            copyShallow(v, childDepth, maxDepth, nextAnc0, nextAnc1, anc)
                        }
                    )
                }
                copy
            }
        }
        is Iterable<*> -> {
            val copy = if (value is Collection<*>) ArrayList<Any?>(value.size) else ArrayList()
            for (v in value) {
                copy.add(
                    if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                        v
                    } else {
                        if (childDepth == 2 && anc == null && (v is Map<*, *> || v is Iterable<*> || v is Sequence<*> || v is Array<*>)) {
                            anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                        }
                        copyShallow(v, childDepth, maxDepth, nextAnc0, nextAnc1, anc)
                    }
                )
            }
            copy
        }
        is Sequence<*> -> {
            val copy = ArrayList<Any?>()
            for (v in value) {
                copy.add(
                    if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                        v
                    } else {
                        if (childDepth == 2 && anc == null && (v is Map<*, *> || v is Iterable<*> || v is Sequence<*> || v is Array<*>)) {
                            anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                        }
                        copyShallow(v, childDepth, maxDepth, nextAnc0, nextAnc1, anc)
                    }
                )
            }
            copy
        }
        is Array<*> -> {
            val size = value.size
            val copy = arrayOfNulls<Any?>(size)
            var i = 0
            while (i < size) {
                val v = value[i]
                copy[i] = if (v == null || v is String || v is Number || v is Boolean || v is JsonNumber) {
                    v
                } else {
                    if (childDepth == 2 && anc == null && (v is Map<*, *> || v is Iterable<*> || v is Sequence<*> || v is Array<*>)) {
                        anc = arrayOfNulls<Any>(SHALLOW_COPY_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                    }
                    copyShallow(v, childDepth, maxDepth, nextAnc0, nextAnc1, anc)
                }
                i++
            }
            copy
        }
        else -> value
    }
    if (anc != null) anc[depth] = null
    return copied
}

/**
 * Explicit heap-stack deep copy invoked when container nesting reaches [SHALLOW_COPY_DEPTH].
 */
private fun deepCopyIterative(
    root: Any,
    maxDepth: Int,
    ancestors: Array<Any?>,
    baseDepth: Int
): Any? {
    val stack = ArrayList<CopyFrame>()

    fun checkEnterContainer(container: Any) {
        if (baseDepth + stack.size >= maxDepth) {
            throw IllegalArgumentException(
                "Maximum deepCopy nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        var i = 0
        while (i < baseDepth) {
            if (ancestors[i] === container) {
                throw IllegalArgumentException("Circular reference detected during deepCopy")
            }
            i++
        }
        i = 0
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
            val iter = value.entries.iterator()
            val copy: JMMap = if (value is HashMap<*, *>) {
                LinkedHashMap(mapCapacity(value.size))
            } else {
                LinkedHashMap()
            }
            if (iter.hasNext()) {
                stack += CopyFrame.MapFrame(value, copy, iter)
            }
            copy
        }
        is List<*> -> {
            checkEnterContainer(value)
            if (value is RandomAccess) {
                val copy = ArrayList<Any?>(value.size)
                if (value.isNotEmpty()) {
                    stack += CopyFrame.RandomListFrame(value, copy, value)
                }
                copy
            } else {
                val iter = value.iterator()
                val copy = ArrayList<Any?>()
                if (iter.hasNext()) {
                    stack += CopyFrame.IterFrame(value, copy, iter)
                }
                copy
            }
        }
        is Iterable<*> -> {
            checkEnterContainer(value)
            val iter = value.iterator()
            val copy = if (value is Collection<*>) ArrayList<Any?>(value.size) else ArrayList()
            if (iter.hasNext()) {
                stack += CopyFrame.IterFrame(value, copy, iter)
            }
            copy
        }
        is Sequence<*> -> {
            checkEnterContainer(value)
            val iter = value.iterator()
            val copy = ArrayList<Any?>()
            if (iter.hasNext()) {
                stack += CopyFrame.IterFrame(value, copy, iter)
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
            is CopyFrame.RandomListFrame -> {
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
            is CopyFrame.IterFrame -> {
                val iter = frame.iterator
                val target = frame.target
                var pushed = false
                while (iter.hasNext()) {
                    val v = iter.next()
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
 * Nested read-only `List`/`Map` containers (such as `listOf(...)` or `mapOf(...)` placed via
 * `shape(deepCopy = false)`) are transparently promoted to mutable copies on write.
 *
 * @throws IllegalArgumentException if [path] is invalid or list padding exceeds the safety limit.
 * @throws IllegalStateException if an intermediate non-null value conflicts with the required container type
 * or if the receiver map itself is read-only.
 * @throws IndexOutOfBoundsException if a negative list index underflows below `0`.
 */
fun JMMap.putAt(path: String, value: Any?) {
    if (isSimpleKey(path)) {
        try {
            this[path] = value
        } catch (e: UnsupportedOperationException) {
            throw IllegalStateException(
                "Target JSON object is read-only; call deepCopy() before mutating",
                e
            )
        }
        return
    }
    val steps = parseWritePath(path, requireLeadingKey = true)
    putAtSteps(this, steps, value, allowListNullPadding = true)
}

/**
 * Atomically writes [value] at the pre-compiled [path] without re-lexing the path string.
 *
 * Mirrors `JMMap.putAt(String, Any?)` semantics identically: rejects read-only wildcard, slice,
 * and multi-index paths, requires a leading map key, validates the full path upfront, and
 * transparently promotes nested read-only containers on write.
 *
 * @throws IllegalArgumentException if [path] contains wildcards/slices/multi-indices, does not
 * start with a map key, or list padding exceeds the safety limit.
 * @throws IllegalStateException if an intermediate non-null value conflicts with the required
 * container type or if the receiver map itself is read-only.
 * @throws IndexOutOfBoundsException if a negative list index underflows below `0`.
 */
fun JMMap.putAt(path: JsonPath, value: Any?) {
    val key = path.singleKey
    if (key != null) {
        try {
            this[key] = value
        } catch (e: UnsupportedOperationException) {
            throw IllegalStateException(
                "Target JSON object is read-only; call deepCopy() before mutating",
                e
            )
        }
        return
    }
    val steps = path.requireWriteSteps(requireLeadingKey = true, opName = "Write")
    putAtSteps(this, steps, value, allowListNullPadding = true)
}

/**
 * Atomically writes [value] at the root-array [path] (e.g., `"[0].port"`, `"[-1].name"`, or `"[2]"`)
 * on this mutable list of JSON objects.
 *
 * Every path must begin with an array index. Depth-0 replacements or appends (`"[i]"`) require
 * [value] to be a JSON object (`Map`) and never pad `null` gaps at root level (`i > size` throws
 * [IndexOutOfBoundsException]); nested lists inside elements may still auto-pad normally.
 *
 * @throws IllegalArgumentException if [path] is invalid or does not start with an index.
 * @throws IllegalStateException if a depth-0 write supplies a non-object value, if an intermediate
 * value conflicts with the required container type, or if this list is read-only.
 * @throws IndexOutOfBoundsException if a root index would pad nulls or a negative index underflows.
 */
fun MutableList<JMMap>.putAt(path: String, value: Any?) {
    val steps = parseWritePath(path, requireLeadingKey = false)
    require(steps.first() is WriteStep.Index) {
        "Write path on a JSON array must start with an index: '$path'"
    }
    val writeValue: Any? = if (steps.size == 1) {
        if (value !is Map<*, *>) {
            throw IllegalStateException(
                "Cannot write non-object ${value?.let { it::class.simpleName } ?: "null"} into MutableList<JMMap> at '$path'"
            )
        }
        if (value is MutableMap<*, *>) value else shallowCopyMap(value)
    } else {
        value
    }
    putAtSteps(this, steps, writeValue, allowListNullPadding = false)
}

/**
 * Atomically writes [value] at the pre-compiled root-array [path] without re-lexing the path string.
 *
 * Mirrors `MutableList<JMMap>.putAt(String, Any?)` semantics identically.
 *
 * @throws IllegalArgumentException if [path] contains wildcards/slices/multi-indices or does not
 * start with an index.
 * @throws IllegalStateException if a depth-0 write supplies a non-object value, if an intermediate
 * value conflicts with the required container type, or if this list is read-only.
 * @throws IndexOutOfBoundsException if a root index would pad nulls or a negative index underflows.
 */
fun MutableList<JMMap>.putAt(path: JsonPath, value: Any?) {
    val steps = path.requireWriteSteps(requireLeadingKey = false, opName = "Write")
    require(steps.first() is WriteStep.Index) {
        "Write path on a JSON array must start with an index: '${path.raw}'"
    }
    val writeValue: Any? = if (steps.size == 1) {
        if (value !is Map<*, *>) {
            throw IllegalStateException(
                "Cannot write non-object ${value?.let { it::class.simpleName } ?: "null"} into MutableList<JMMap> at '${path.raw}'"
            )
        }
        if (value is MutableMap<*, *>) value else shallowCopyMap(value)
    } else {
        value
    }
    putAtSteps(this, steps, writeValue, allowListNullPadding = false)
}

/**
 * Internal root-agnostic write engine supporting both [JMMap] and `MutableList<Any?>` roots
 * with upfront dry-run validation and transparent copy-on-write for nested read-only containers.
 */
@Suppress("UNCHECKED_CAST")
internal fun putAtSteps(
    root: Any,
    steps: List<WriteStep>,
    value: Any?,
    allowListNullPadding: Boolean = true
) {
    // Phase 1: Dry-run validation (zero mutations until the entire path is verified)
    validatePutPath(root, steps, allowListNullPadding)

    // Phase 2: Walk, create missing containers, and apply leaf write with read-only promotion
    val depthCount = steps.size
    val containers = arrayOfNulls<Any>(depthCount)
    val resolvedKeys = arrayOfNulls<Any>(depthCount)
    containers[0] = root

    fun writeSlot(level: Int, newValue: Any?) {
        var d = level
        var v = newValue
        while (d >= 0) {
            val container = containers[d]!!
            val key = resolvedKeys[d]!!
            if (key is String) {
                if (container is HashMap<*, *>) {
                    (container as JMMap)[key] = v
                    return
                }
                if (container is MutableMap<*, *>) {
                    try {
                        (container as JMMap)[key] = v
                        return
                    } catch (_: UnsupportedOperationException) {
                        // Fall through to copy-on-write promotion
                    }
                }
                if (d == 0) {
                    throw IllegalStateException(
                        "Target JSON object is read-only; call deepCopy() before mutating"
                    )
                }
                val promoted = shallowCopyMap(container as Map<*, *>)
                promoted[key] = v
                containers[d] = promoted
                v = promoted
                d--
            } else {
                val idx = key as Int
                if (container is ArrayList<*>) {
                    val list = container as MutableList<Any?>
                    list.ensureSize(idx + 1)
                    list[idx] = v
                    return
                }
                if (container is MutableList<*>) {
                    try {
                        val list = container as MutableList<Any?>
                        list.ensureSize(idx + 1)
                        list[idx] = v
                        return
                    } catch (_: UnsupportedOperationException) {
                        // Fall through to copy-on-write promotion
                    }
                }
                if (d == 0) {
                    throw IllegalStateException(
                        "Target JSON array is read-only; call deepCopy() before mutating"
                    )
                }
                val promoted = ArrayList<Any?>(container as List<*>)
                promoted.ensureSize(idx + 1)
                promoted[idx] = v
                containers[d] = promoted
                v = promoted
                d--
            }
        }
    }

    for (i in 0 until steps.lastIndex) {
        val current = containers[i]!!
        val step = steps[i]
        val nextStep = steps[i + 1]
        val child: Any = when (step) {
            is WriteStep.Key -> {
                resolvedKeys[i] = step.name
                val existing = (current as Map<*, *>)[step.name]
                if (existing != null) {
                    existing
                } else {
                    val created: Any = when (nextStep) {
                        is WriteStep.Key -> LinkedHashMap<String, Any?>()
                        is WriteStep.Index -> ArrayList<Any?>()
                    }
                    writeSlot(i, created)
                    created
                }
            }
            is WriteStep.Index -> {
                val list = current as List<*>
                val resolved = resolveWriteIndex(list.size, step.index)
                resolvedKeys[i] = resolved
                val existing = if (resolved < list.size) list[resolved] else null
                if (existing != null) {
                    existing
                } else {
                    val created: Any = when (nextStep) {
                        is WriteStep.Key -> LinkedHashMap<String, Any?>()
                        is WriteStep.Index -> ArrayList<Any?>()
                    }
                    writeSlot(i, created)
                    created
                }
            }
        }
        containers[i + 1] = child
    }

    val lastIdx = steps.lastIndex
    when (val last = steps[lastIdx]) {
        is WriteStep.Key -> {
            resolvedKeys[lastIdx] = last.name
            writeSlot(lastIdx, value)
        }
        is WriteStep.Index -> {
            val list = containers[lastIdx] as List<*>
            resolvedKeys[lastIdx] = resolveWriteIndex(list.size, last.index)
            writeSlot(lastIdx, value)
        }
    }
}

private fun validatePutPath(root: Any, steps: List<WriteStep>, allowListNullPadding: Boolean) {
    validateChildContainer(root, "<root>", steps[0])
    var current: Any? = root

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
                    if (!allowListNullPadding && i == 0 && resolved >= list.size) {
                        throw IndexOutOfBoundsException(
                            "Cannot pad typed object list with nulls at index ${step.index} (list size ${list.size})"
                        )
                    }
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
        if (!allowListNullPadding && steps.size == 1 && resolved > listSize) {
            throw IndexOutOfBoundsException(
                "Cannot pad typed object list with nulls at index ${last.index} (list size $listSize)"
            )
        }
        checkPaddingLimit((resolved + 1) - listSize)
    }
}

private fun validateChildContainer(child: Any, label: String, nextStep: WriteStep) {
    when (nextStep) {
        is WriteStep.Key -> {
            if (child !is Map<*, *>) {
                throw IllegalStateException(
                    "Path conflict at '$label': expected JSON object, found ${child::class.simpleName}"
                )
            }
        }
        is WriteStep.Index -> {
            if (child !is List<*>) {
                throw IllegalStateException(
                    "Path conflict at '$label': expected JSON array, found ${child::class.simpleName}"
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
 * Nested read-only `List`/`Map` containers are transparently promoted to mutable copies if modified.
 *
 * @throws IllegalArgumentException if [path] is empty or syntactically invalid.
 * @throws IllegalStateException if the receiver map itself is read-only.
 */
@Suppress("UNCHECKED_CAST")
fun JMMap.removeAt(path: String) {
    if (isSimpleKey(path)) {
        if (!containsKey(path)) return
        try {
            remove(path)
        } catch (e: UnsupportedOperationException) {
            throw IllegalStateException(
                "Target JSON object is read-only; call deepCopy() before mutating",
                e
            )
        }
        return
    }
    val steps = parseWritePath(path, requireLeadingKey = true)
    removeAtSteps(this, steps)
}

/**
 * Removes the key or list element at the pre-compiled [path] if it exists without re-lexing;
 * otherwise does nothing. Mirrors `JMMap.removeAt(String)` semantics identically.
 *
 * @throws IllegalArgumentException if [path] contains wildcards/slices/multi-indices or does not
 * start with a map key.
 * @throws IllegalStateException if the receiver map itself is read-only.
 */
fun JMMap.removeAt(path: JsonPath) {
    val key = path.singleKey
    if (key != null) {
        if (!containsKey(key)) return
        try {
            remove(key)
        } catch (e: UnsupportedOperationException) {
            throw IllegalStateException(
                "Target JSON object is read-only; call deepCopy() before mutating",
                e
            )
        }
        return
    }
    val steps = path.requireWriteSteps(requireLeadingKey = true, opName = "Remove")
    removeAtSteps(this, steps)
}

/**
 * Removes the element or nested field at root-array [path] (e.g., `"[0]"`, `"[-1]"`, `"[0].debug"`)
 * if it exists; otherwise does nothing.
 *
 * @throws IllegalArgumentException if [path] is empty, syntactically invalid, or does not start with an index.
 * @throws IllegalStateException if the receiver list itself is read-only.
 */
fun MutableList<JMMap>.removeAt(path: String) {
    val steps = parseWritePath(path, requireLeadingKey = false)
    require(steps.first() is WriteStep.Index) {
        "Remove path on a JSON array must start with an index: '$path'"
    }
    removeAtSteps(this, steps)
}

/**
 * Removes the element or nested field at the pre-compiled root-array [path] if it exists without
 * re-lexing; otherwise does nothing. Mirrors `MutableList<JMMap>.removeAt(String)` semantics identically.
 *
 * @throws IllegalArgumentException if [path] contains wildcards/slices/multi-indices or does not
 * start with an index.
 * @throws IllegalStateException if the receiver list itself is read-only.
 */
fun MutableList<JMMap>.removeAt(path: JsonPath) {
    val steps = path.requireWriteSteps(requireLeadingKey = false, opName = "Remove")
    require(steps.first() is WriteStep.Index) {
        "Remove path on a JSON array must start with an index: '${path.raw}'"
    }
    removeAtSteps(this, steps)
}

@Suppress("UNCHECKED_CAST")
private fun removeAtSteps(root: Any, steps: List<WriteStep>) {
    val depthCount = steps.size
    val containers = arrayOfNulls<Any>(depthCount)
    val resolvedKeys = arrayOfNulls<Any>(depthCount)
    var current: Any? = root

    for (i in 0 until steps.lastIndex) {
        containers[i] = current ?: return
        current = when (val step = steps[i]) {
            is WriteStep.Key -> {
                resolvedKeys[i] = step.name
                (current as? Map<*, *>)?.get(step.name) ?: return
            }
            is WriteStep.Index -> {
                val list = current as? List<*> ?: return
                val resolved = resolveExistingIndex(list.size, step.index) ?: return
                resolvedKeys[i] = resolved
                list[resolved] ?: return
            }
        }
    }

    val lastIdx = steps.lastIndex
    containers[lastIdx] = current ?: return

    fun propagateUp(fromLevel: Int, updated: Any) {
        var d = fromLevel
        var v: Any = updated
        while (d >= 0) {
            val parent = containers[d]!!
            val key = resolvedKeys[d]!!
            if (key is String) {
                if (parent is HashMap<*, *>) {
                    (parent as JMMap)[key] = v
                    return
                }
                if (parent is MutableMap<*, *>) {
                    try {
                        (parent as JMMap)[key] = v
                        return
                    } catch (_: UnsupportedOperationException) {
                        // Promote below
                    }
                }
                if (d == 0) {
                    throw IllegalStateException("Target JSON object is read-only; call deepCopy() before mutating")
                }
                val promoted = shallowCopyMap(parent as Map<*, *>)
                promoted[key] = v
                v = promoted
                d--
            } else {
                val idx = key as Int
                if (parent is ArrayList<*>) {
                    (parent as MutableList<Any?>)[idx] = v
                    return
                }
                if (parent is MutableList<*>) {
                    try {
                        (parent as MutableList<Any?>)[idx] = v
                        return
                    } catch (_: UnsupportedOperationException) {
                        // Promote below
                    }
                }
                if (d == 0) {
                    throw IllegalStateException("Target JSON array is read-only; call deepCopy() before mutating")
                }
                val promoted = ArrayList<Any?>(parent as List<*>)
                promoted[idx] = v
                v = promoted
                d--
            }
        }
    }

    when (val last = steps[lastIdx]) {
        is WriteStep.Key -> {
            val map = current as? Map<*, *> ?: return
            if (!map.containsKey(last.name)) return
            if (map is HashMap<*, *>) {
                (map as JMMap).remove(last.name)
                return
            }
            if (map is MutableMap<*, *>) {
                try {
                    (map as JMMap).remove(last.name)
                    return
                } catch (_: UnsupportedOperationException) {
                    // Promote below
                }
            }
            if (lastIdx == 0) {
                throw IllegalStateException("Target JSON object is read-only; call deepCopy() before mutating")
            }
            val promoted = shallowCopyMap(map)
            promoted.remove(last.name)
            propagateUp(lastIdx - 1, promoted)
        }
        is WriteStep.Index -> {
            val list = current as? List<*> ?: return
            val resolved = resolveExistingIndex(list.size, last.index) ?: return
            if (list is ArrayList<*>) {
                (list as MutableList<Any?>).removeAt(resolved)
                return
            }
            if (list is MutableList<*>) {
                try {
                    (list as MutableList<Any?>).removeAt(resolved)
                    return
                } catch (_: UnsupportedOperationException) {
                    // Promote below
                }
            }
            if (lastIdx == 0) {
                throw IllegalStateException("Target JSON array is read-only; call deepCopy() before mutating")
            }
            val promoted = ArrayList<Any?>(list)
            promoted.removeAt(resolved)
            propagateUp(lastIdx - 1, promoted)
        }
    }
}

private const val SHALLOW_MERGE_DEPTH = 64

private class MergeFrame(
    val target: JMMap,
    val source: Map<*, *>,
    val iterator: Iterator<Map.Entry<*, *>>
)

/**
 * Performs a deep override merge of [override] onto this map using hybrid shallow recursion (`< 64`)
 * with heap-stack fallback, cycle detection, and [MAX_TRAVERSAL_DEPTH] enforcement.
 *
 * This is a deep override merge (not RFC 7396 JSON Merge Patch): when [ignoreNulls] is `false`,
 * `null` entries in [override] write explicit `null` values rather than deleting keys.
 *
 * - Nested maps present in both maps are merged recursively.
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

    mergeShallow(
        target = out,
        source = override,
        depth = 0,
        ignoreNulls = ignoreNulls,
        deepCopy = deepCopy,
        anc0 = null,
        anc1 = null,
        ancestors = null
    )
    return out
}

@Suppress("UNCHECKED_CAST")
private fun mergeShallow(
    target: JMMap,
    source: Map<*, *>,
    depth: Int,
    ignoreNulls: Boolean,
    deepCopy: Boolean,
    anc0: Any?,
    anc1: Any?,
    ancestors: Array<Any?>?
) {
    var anc = ancestors
    var nextAnc0 = anc0
    var nextAnc1 = anc1
    if (anc != null) {
        anc[depth] = source
    } else if (depth == 0) {
        nextAnc0 = source
    } else if (depth == 1) {
        nextAnc1 = source
    } else {
        anc = arrayOfNulls<Any>(SHALLOW_MERGE_DEPTH).also {
            it[0] = anc0
            it[1] = anc1
            it[2] = source
        }
    }

    val childDepth = depth + 1
    for (entry in source.entries) {
        val rawKey = entry.key ?: continue
        val key = if (rawKey is String) rawKey else rawKey.toString()
        val v = entry.value

        if (ignoreNulls && v == null) continue

        val existing = target[key]

        if (v is Map<*, *> && (existing is Map<*, *> || ignoreNulls)) {
            if (childDepth >= MAX_TRAVERSAL_DEPTH) {
                throw IllegalArgumentException(
                    "Maximum mergeWith nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                )
            }
            if (anc != null) {
                var i = 0
                while (i < childDepth) {
                    if (anc[i] === v) {
                        throw IllegalArgumentException("Circular reference detected during mergeWith")
                    }
                    i++
                }
            } else {
                if (nextAnc0 === v || (childDepth >= 2 && nextAnc1 === v)) {
                    throw IllegalArgumentException("Circular reference detected during mergeWith")
                }
            }

            val childTarget: JMMap = if (existing is Map<*, *>) {
                if (v.isEmpty()) continue
                if (deepCopy) {
                    existing as JMMap
                } else {
                    shallowCopyMap(existing).also { target[key] = it }
                }
            } else {
                val fresh: JMMap = LinkedHashMap(mapCapacity(v.size))
                target[key] = fresh
                if (v.isEmpty()) continue
                fresh
            }

            if (childDepth >= SHALLOW_MERGE_DEPTH) {
                mergeIterative(childTarget, v, ignoreNulls, deepCopy, anc!!, baseDepth = childDepth)
            } else {
                if (childDepth == 2 && anc == null) {
                    anc = arrayOfNulls<Any>(SHALLOW_MERGE_DEPTH).also { it[0] = nextAnc0; it[1] = nextAnc1 }
                }
                mergeShallow(childTarget, v, childDepth, ignoreNulls, deepCopy, nextAnc0, nextAnc1, anc)
            }
        } else if (deepCopy) {
            val remaining = (MAX_TRAVERSAL_DEPTH - childDepth).coerceAtLeast(0)
            target[key] = deepCopyBounded(v, remaining)
        } else {
            target[key] = v
        }
    }
    if (anc != null) anc[depth] = null
}

/** Explicit heap-stack merge engine invoked when map nesting reaches [SHALLOW_MERGE_DEPTH]. */
@Suppress("UNCHECKED_CAST")
private fun mergeIterative(
    rootTarget: JMMap,
    rootSource: Map<*, *>,
    ignoreNulls: Boolean,
    deepCopy: Boolean,
    ancestors: Array<Any?>,
    baseDepth: Int
) {
    val stack = ArrayList<MergeFrame>()
    stack += MergeFrame(rootTarget, rootSource, rootSource.entries.iterator())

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
            if (baseDepth + stack.size >= MAX_TRAVERSAL_DEPTH) {
                throw IllegalArgumentException(
                    "Maximum mergeWith nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                )
            }
            var i = 0
            while (i < baseDepth) {
                if (ancestors[i] === v) {
                    throw IllegalArgumentException("Circular reference detected during mergeWith")
                }
                i++
            }
            i = 0
            val depth = stack.size
            while (i < depth) {
                if (stack[i].source === v) {
                    throw IllegalArgumentException("Circular reference detected during mergeWith")
                }
                i++
            }

            if (existing is Map<*, *>) {
                if (v.isNotEmpty()) {
                    val childTarget: JMMap = if (deepCopy) {
                        existing as JMMap
                    } else {
                        shallowCopyMap(existing).also { frame.target[key] = it }
                    }
                    stack += MergeFrame(childTarget, v, v.entries.iterator())
                }
            } else {
                val childTarget: JMMap = LinkedHashMap(mapCapacity(v.size))
                frame.target[key] = childTarget
                if (v.isNotEmpty()) {
                    stack += MergeFrame(childTarget, v, v.entries.iterator())
                }
            }
        } else if (deepCopy) {
            val remaining = (MAX_TRAVERSAL_DEPTH - baseDepth - stack.size).coerceAtLeast(0)
            frame.target[key] = deepCopyBounded(v, remaining)
        } else {
            frame.target[key] = v
        }
    }
}

private fun shallowCopyMap(source: Map<*, *>): JMMap {
    val copy: JMMap = if (source is HashMap<*, *>) LinkedHashMap(mapCapacity(source.size)) else LinkedHashMap()
    for (entry in source.entries) {
        val rawKey = entry.key ?: continue
        val k = if (rawKey is String) rawKey else rawKey.toString()
        copy[k] = entry.value
    }
    return copy
}

// -----------------------------------------------------------------------------
// Internal traversal helpers (shared with JsonDiff; O(1) parent-path keys)
// -----------------------------------------------------------------------------

internal sealed interface RemovalTarget {
    class MapEntry(val map: JMMap, val key: String) : RemovalTarget
    class ListItem(val parentKey: Any, val list: MutableList<Any?>, val index: Int) : RemovalTarget
}

internal class ResolvedListParent(
    val parentKey: Any,
    val list: MutableList<Any?>,
    val rawIndex: Int
)

/**
 * Resolves parsed [steps] against a deep-copied mutable tree [root] (`JMMap` or `MutableList<Any?>`)
 * to its concrete removal target and O(1) parent-path key without mutating anything.
 */
@Suppress("UNCHECKED_CAST")
internal fun resolveRemovalTargetWithKey(root: Any, steps: List<WriteStep>): RemovalTarget? {
    var current: Any? = root
    val depth = steps.size
    val keyParts = if (depth >= 3) ArrayList<Any>(depth - 1) else null
    var singleParentKey: Any = ROOT_PARENT_KEY

    for (i in 0 until steps.lastIndex) {
        current = when (val step = steps[i]) {
            is WriteStep.Key -> {
                if (keyParts != null) keyParts.add(step.name) else singleParentKey = step.name
                (current as? Map<*, *>)?.get(step.name) ?: return null
            }
            is WriteStep.Index -> {
                val list = current as? List<*> ?: return null
                val resolved = resolveExistingIndex(list.size, step.index) ?: return null
                if (keyParts != null) keyParts.add(resolved) else singleParentKey = resolved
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
            RemovalTarget.ListItem(keyParts ?: singleParentKey, list, resolved)
        }
    }
}

/**
 * Resolves the parent list, O(1) parent-path key, and raw target index for a [DiffKind.INSERTED] op
 * against a deep-copied mutable tree [root] (`JMMap` or `MutableList<Any?>`).
 *
 * Throws instead of silently skipping if the path does not end in a list index, if any intermediate
 * segment is missing/incompatible, or if the resolved parent is not a list.
 */
@Suppress("UNCHECKED_CAST")
internal fun resolveListParentOrThrowWithKey(
    root: Any,
    steps: List<WriteStep>,
    originalPath: String
): ResolvedListParent {
    val last = steps.last() as? WriteStep.Index
        ?: throw IllegalArgumentException("INSERTED diff path must end with a list index: '$originalPath'")

    var current: Any? = root
    val depth = steps.size
    val keyParts = if (depth >= 3) ArrayList<Any>(depth - 1) else null
    var singleParentKey: Any = ROOT_PARENT_KEY

    for (i in 0 until steps.lastIndex) {
        current = when (val step = steps[i]) {
            is WriteStep.Key -> {
                if (keyParts != null) keyParts.add(step.name) else singleParentKey = step.name
                val map = current as? Map<*, *>
                    ?: throw IllegalStateException(
                        "Cannot apply INSERTED diff at '$originalPath': expected JSON object before '${step.name}'"
                    )
                map[step.name]
                    ?: throw IllegalStateException(
                        "Cannot apply INSERTED diff at '$originalPath': missing parent '${step.name}'"
                    )
            }
            is WriteStep.Index -> {
                val list = current as? List<*>
                    ?: throw IllegalStateException(
                        "Cannot apply INSERTED diff at '$originalPath': expected JSON array before '[${step.index}]'"
                    )
                val resolved = resolveExistingIndex(list.size, step.index)
                    ?: throw IndexOutOfBoundsException(
                        "Parent index ${step.index} out of bounds for list of size ${list.size} in '$originalPath'"
                    )
                if (keyParts != null) keyParts.add(resolved) else singleParentKey = resolved
                list[resolved]
                    ?: throw IllegalStateException(
                        "Cannot apply INSERTED diff at '$originalPath': null parent at '[$resolved]'"
                    )
            }
        }
    }

    val list = current as? MutableList<Any?>
        ?: throw IllegalStateException(
            "Cannot apply INSERTED diff at '$originalPath': expected JSON array, found ${current?.let { it::class.simpleName } ?: "null"}"
        )
    return ResolvedListParent(keyParts ?: singleParentKey, list, last.index)
}

private fun MutableList<Any?>.ensureSize(minSize: Int) {
    while (size < minSize) add(null)
}

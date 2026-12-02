package jsonlite

private const val MAX_COPY_DEPTH = 2048
private const val MAX_LIST_PADDING = 100_000

private sealed interface CopyFrame {
    val source: Any

    class MapFrame(
        override val source: Any,
        val target: JMMap,
        val entries: List<Pair<String, Any?>>,
        var index: Int = 0
    ) : CopyFrame

    class ListFrame(
        override val source: Any,
        val target: MutableList<Any?>,
        val items: List<*>,
        var index: Int = 0
    ) : CopyFrame
}

/**
 * Returns a deep mutable copy of any JSON-compatible value using an iterative traversal
 * with cycle detection and nesting depth guards.
 *
 * Maps are copied into fresh [LinkedHashMap] instances and lists into fresh [ArrayList]
 * instances, so mutating the result never affects the original structure.
 *
 * @throws IllegalArgumentException if a circular container reference or excessive nesting depth is detected.
 */
fun Any?.deepCopy(): Any? {
    if (this !is Map<*, *> && this !is List<*>) return this

    val stack = ArrayList<CopyFrame>()

    fun checkEnterContainer(container: Any) {
        if (stack.size >= MAX_COPY_DEPTH) {
            throw IllegalArgumentException(
                "Maximum deepCopy nesting depth ($MAX_COPY_DEPTH) exceeded"
            )
        }
        for (frame in stack) {
            if (frame.source === container) {
                throw IllegalArgumentException("Circular reference detected during deepCopy")
            }
        }
    }

    fun prepare(value: Any?): Any? = when (value) {
        is Map<*, *> -> {
            checkEnterContainer(value)
            val copy: JMMap = LinkedHashMap(value.size)
            val entries = ArrayList<Pair<String, Any?>>(value.size)
            for ((k, v) in value) {
                if (k != null) entries += k.toString() to v
            }
            if (entries.isNotEmpty()) {
                stack += CopyFrame.MapFrame(value, copy, entries)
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
        else -> value
    }

    val rootCopy = prepare(this)

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is CopyFrame.MapFrame -> {
                if (frame.index == frame.entries.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val (k, v) = frame.entries[frame.index++]
                    frame.target[k] = prepare(v)
                }
            }
            is CopyFrame.ListFrame -> {
                if (frame.index == frame.items.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val item = frame.items[frame.index++]
                    frame.target.add(prepare(item))
                }
            }
        }
    }

    return rootCopy
}

/** Returns a deep mutable copy of this JSON object map. */
@Suppress("UNCHECKED_CAST")
fun JMap.deepCopy(): JMMap = (this as Any?).deepCopy() as JMMap

/**
 * Atomically writes [value] at the given [path], automatically creating missing intermediate
 * maps and padding lists with `null` for positive out-of-range indices (up to [MAX_LIST_PADDING]).
 *
 * The entire path is validated before any container is mutated: if a type conflict, negative
 * index underflow, or padding-limit violation occurs, the document remains completely unchanged.
 *
 * Supports unquoted, backslash-escaped, dot-quoted, and bracket-quoted keys:
 * - `doc.putAt("user.profile.name", "Ada")`
 * - `doc.putAt("hosts.\"192.168.1.1\".port", 8080)`
 * - `doc.putAt("hosts['192.168.1.1'].tls", true)`
 * - `doc.putAt("matrix[1][2]", 42)`
 *
 * @throws IllegalArgumentException if [path] is invalid or list padding exceeds the safety limit.
 * @throws IllegalStateException if an intermediate non-null value conflicts with the required container type.
 * @throws IndexOutOfBoundsException if a negative list index underflows below `0`.
 */
fun JMMap.putAt(path: String, value: Any?) {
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
            // Virtual creation mode: validate indices against an empty container (size 0)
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

    // Validate the final write step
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
    when (val target = resolveRemovalTarget(parseWritePath(path))) {
        is RemovalTarget.MapEntry -> target.map.remove(target.key)
        is RemovalTarget.ListItem -> target.list.removeAt(target.index)
        null -> Unit
    }
}

/**
 * Recursively merges [override] into a deep copy of this map.
 *
 * - Nested maps present in both maps are merged recursively.
 * - All other values (primitives, lists, nulls) from [override] replace values in this map.
 * - All nested maps and lists are deep-copied so mutating the result never mutates
 *   either the receiver or [override].
 */
fun JMap.mergeWith(override: JMap): JMMap {
    val out = deepCopy()
    mergeInto(out, override)
    return out
}

private fun mergeInto(target: JMMap, override: JMap) {
    for ((k, v) in override) {
        val existing = target[k]
        if (existing is MutableMap<*, *> && v is Map<*, *>) {
            @Suppress("UNCHECKED_CAST")
            mergeInto(existing as JMMap, v as JMap)
        } else {
            target[k] = v.deepCopy()
        }
    }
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

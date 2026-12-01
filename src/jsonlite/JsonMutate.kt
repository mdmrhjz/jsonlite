package jsonlite

/**
 * Returns a deep mutable copy of any JSON-compatible value.
 *
 * Maps are copied into fresh [LinkedHashMap] instances and lists into fresh [ArrayList]
 * instances, so mutating the result never affects the original structure.
 */
fun Any?.deepCopy(): Any? = when (this) {
    is Map<*, *> -> {
        val copy: JMMap = LinkedHashMap(size)
        for ((k, v) in this) {
            if (k != null) copy[k.toString()] = v.deepCopy()
        }
        copy
    }
    is List<*> -> ArrayList<Any?>(size).apply {
        for (item in this@deepCopy) add(item.deepCopy())
    }
    else -> this
}

/** Returns a deep mutable copy of this JSON object map. */
fun JMap.deepCopy(): JMMap {
    val copy: JMMap = LinkedHashMap(size)
    for ((k, v) in this) {
        copy[k] = v.deepCopy()
    }
    return copy
}

/**
 * Writes [value] at the given [path], automatically creating missing intermediate maps
 * and padding lists with `null` for positive out-of-range indices.
 *
 * Supports unquoted, backslash-escaped, dot-quoted, and bracket-quoted keys:
 * - `doc.putAt("user.profile.name", "Ada")`
 * - `doc.putAt("hosts.\"192.168.1.1\".port", 8080)`
 * - `doc.putAt("hosts['192.168.1.1'].tls", true)`
 * - `doc.putAt("matrix[1][2]", 42)`
 *
 * @throws IllegalArgumentException if [path] is empty or syntactically invalid.
 * @throws IndexOutOfBoundsException if a negative list index underflows below `0`.
 */
fun JMMap.putAt(path: String, value: Any?) {
    val steps = parseWritePath(path)
    var current: Any = this

    for (i in 0 until steps.lastIndex) {
        val step = steps[i]
        val nextStep = steps[i + 1]
        current = stepOrCreateChild(current, step, nextStep)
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
                    val existing = map[step.name] as? MutableList<Any?>
                    if (existing != null) {
                        existing
                    } else {
                        // Validate negative index before inserting an empty orphan list
                        if (nextStep.index < 0) resolveWriteIndex(0, nextStep.index)
                        ArrayList<Any?>().also { map[step.name] = it }
                    }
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
                    val existing = list[resolved] as? MutableList<Any?>
                    if (existing != null) {
                        existing
                    } else {
                        if (nextStep.index < 0) resolveWriteIndex(0, nextStep.index)
                        ArrayList<Any?>().also { list[resolved] = it }
                    }
                }
            }
        }
    }

private fun MutableList<Any?>.ensureSize(minSize: Int) {
    while (size < minSize) add(null)
}

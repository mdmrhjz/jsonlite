package jsonlite

/**
 * Writes [value] at the given dot/index [path], automatically creating missing
 * intermediate maps and padding lists with `null` as needed.
 *
 * Examples:
 * - `doc.putAt("user.profile.name", "Ada")`
 * - `doc.putAt("users[0].role", "admin")`
 * - `doc.putAt("matrix[1][2]", 42)`
 *
 * @throws IllegalArgumentException if [path] is blank or contains invalid segments.
 */
fun JMMap.putAt(path: String, value: Any?) {
    val segments = parseWritePath(path)
    var cur: JMMap = this

    // Traverse or create all intermediate containers
    for (seg in segments.dropLast(1)) {
        cur = if (seg.indices.isEmpty()) {
            cur.getOrCreateMap(seg.key)
        } else {
            var list = cur.getOrCreateList(seg.key)
            for (idx in seg.indices.dropLast(1)) {
                val resolved = resolveWriteIndex(list.size, idx)
                list = list.getOrCreateList(resolved)
            }
            val lastIdx = resolveWriteIndex(list.size, seg.indices.last())
            list.getOrCreateMap(lastIdx)
        }
    }

    // Assign the final key or list slot
    val last = segments.last()
    if (last.indices.isEmpty()) {
        cur[last.key] = value
    } else {
        var list = cur.getOrCreateList(last.key)
        for (idx in last.indices.dropLast(1)) {
            val resolved = resolveWriteIndex(list.size, idx)
            list = list.getOrCreateList(resolved)
        }
        val finalIdx = resolveWriteIndex(list.size, last.indices.last())
        list.ensureSize(finalIdx + 1)
        list[finalIdx] = value
    }
}

/**
 * Removes the map entry or list element at [path] if it exists; otherwise does nothing.
 *
 * @throws IllegalArgumentException if [path] is blank or contains invalid segments.
 */
fun JMMap.removeAt(path: String) {
    when (val target = resolveRemovalTarget(path)) {
        is RemovalTarget.MapEntry -> target.map.remove(target.key)
        is RemovalTarget.ListItem -> target.list.removeAt(target.index)
        null -> Unit
    }
}

/**
 * Recursively merges [override] into a copy of this map.
 *
 * - Nested maps present in both maps are merged recursively.
 * - All other values (primitives, lists, nulls) from [override] replace values in this map.
 * - Leaf containers that are not merged are copied by reference.
 */
@Suppress("UNCHECKED_CAST")
fun JMap.mergeWith(override: JMap): JMMap {
    val out: JMMap = LinkedHashMap(this)
    for ((k, v) in override) {
        val existing = out[k]
        out[k] = if (existing is Map<*, *> && v is Map<*, *>) {
            (existing as JMap).mergeWith(v as JMap)
        } else {
            v
        }
    }
    return out
}

// -----------------------------------------------------------------------------
// Internal traversal helpers (shared with JsonDiff)
// -----------------------------------------------------------------------------

internal sealed interface RemovalTarget {
    data class MapEntry(val map: JMMap, val key: String) : RemovalTarget
    data class ListItem(val list: MutableList<Any?>, val index: Int) : RemovalTarget
}

/**
 * Resolves [path] to its concrete mutable container and key/index without mutating anything.
 */
@Suppress("UNCHECKED_CAST")
internal fun JMMap.resolveRemovalTarget(path: String): RemovalTarget? {
    val segments = parseWritePath(path)
    var cur: JMMap = this

    for (seg in segments.dropLast(1)) {
        cur = if (seg.indices.isEmpty()) {
            cur[seg.key] as? JMMap ?: return null
        } else {
            var list = cur[seg.key] as? List<*> ?: return null
            for (idx in seg.indices.dropLast(1)) {
                val resolved = resolveExistingIndex(list.size, idx) ?: return null
                list = list[resolved] as? List<*> ?: return null
            }
            val lastIdx = resolveExistingIndex(list.size, seg.indices.last()) ?: return null
            list[lastIdx] as? JMMap ?: return null
        }
    }

    val last = segments.last()
    return if (last.indices.isEmpty()) {
        RemovalTarget.MapEntry(cur, last.key)
    } else {
        var list = cur[last.key] as? MutableList<Any?> ?: return null
        for (idx in last.indices.dropLast(1)) {
            val resolved = resolveExistingIndex(list.size, idx) ?: return null
            list = list[resolved] as? MutableList<Any?> ?: return null
        }
        val finalIdx = resolveExistingIndex(list.size, last.indices.last()) ?: return null
        RemovalTarget.ListItem(list, finalIdx)
    }
}

@Suppress("UNCHECKED_CAST")
private fun JMMap.getOrCreateMap(key: String): JMMap =
    this[key] as? JMMap ?: LinkedHashMap<String, Any?>().also { this[key] = it }

@Suppress("UNCHECKED_CAST")
private fun JMMap.getOrCreateList(key: String): MutableList<Any?> =
    this[key] as? MutableList<Any?> ?: ArrayList<Any?>().also { this[key] = it }

@Suppress("UNCHECKED_CAST")
private fun MutableList<Any?>.getOrCreateMap(index: Int): JMMap {
    ensureSize(index + 1)
    return this[index] as? JMMap ?: LinkedHashMap<String, Any?>().also { this[index] = it }
}

@Suppress("UNCHECKED_CAST")
private fun MutableList<Any?>.getOrCreateList(index: Int): MutableList<Any?> {
    ensureSize(index + 1)
    return this[index] as? MutableList<Any?> ?: ArrayList<Any?>().also { this[index] = it }
}

private fun MutableList<Any?>.ensureSize(minSize: Int) {
    while (size < minSize) add(null)
}

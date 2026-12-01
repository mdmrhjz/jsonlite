package jsonlite

/** Describes how a single value changed between two JSON structures. */
enum class DiffKind { ADDED, REMOVED, CHANGED }

/**
 * Represents a single structural difference at [path].
 *
 * @property path Dot/index path to the affected field or list element (e.g., `"users[0].name"`).
 * @property kind Whether the entry was added, removed, or changed.
 * @property oldValue Value in the source map (`null` when [kind] is [DiffKind.ADDED]).
 * @property newValue Value in the target map (`null` when [kind] is [DiffKind.REMOVED]).
 */
data class MapDiff(
    val path: String,
    val kind: DiffKind,
    val oldValue: Any?,
    val newValue: Any?
)

/**
 * Computes a structural diff between this map and [other], recursing arbitrarily
 * through nested maps and lists.
 *
 * Keys present with `null` values are distinguished from absent keys.
 */
fun JMap.diff(other: JMap): List<MapDiff> {
    val result = ArrayList<MapDiff>()
    walkMap(this, other, prefix = "", out = result)
    return result
}

private fun walkMap(
    left: Map<*, *>,
    right: Map<*, *>,
    prefix: String,
    out: MutableList<MapDiff>
) {
    val allKeys = LinkedHashSet<Any?>().apply {
        addAll(left.keys)
        addAll(right.keys)
    }

    for (rawKey in allKeys) {
        val key = rawKey?.toString() ?: continue
        val path = if (prefix.isEmpty()) key else "$prefix.$key"
        val inLeft = left.containsKey(rawKey)
        val inRight = right.containsKey(rawKey)

        when {
            !inLeft && inRight -> out += MapDiff(path, DiffKind.ADDED, null, right[rawKey])
            inLeft && !inRight -> out += MapDiff(path, DiffKind.REMOVED, left[rawKey], null)
            else -> diffValues(left[rawKey], right[rawKey], path, out)
        }
    }
}

private fun walkList(
    left: List<*>,
    right: List<*>,
    prefix: String,
    out: MutableList<MapDiff>
) {
    val maxLen = maxOf(left.size, right.size)
    for (i in 0 until maxLen) {
        val path = "$prefix[$i]"
        val inLeft = i < left.size
        val inRight = i < right.size

        when {
            !inLeft && inRight -> out += MapDiff(path, DiffKind.ADDED, null, right[i])
            inLeft && !inRight -> out += MapDiff(path, DiffKind.REMOVED, left[i], null)
            else -> diffValues(left[i], right[i], path, out)
        }
    }
}

private fun diffValues(
    left: Any?,
    right: Any?,
    path: String,
    out: MutableList<MapDiff>
) {
    when {
        left is Map<*, *> && right is Map<*, *> -> walkMap(left, right, path, out)
        left is List<*> && right is List<*> -> walkList(left, right, path, out)
        left != right -> out += MapDiff(path, DiffKind.CHANGED, left, right)
    }
}

/**
 * Applies a list of [MapDiff] operations to this map in place and returns `this`.
 *
 * Additions and changes are written first. List removals are resolved upfront and
 * executed in descending index order so shifting elements cannot invalidate earlier indices.
 */
fun JMMap.applyDiff(diffs: List<MapDiff>): JMMap {
    // 1. Apply additions and value changes
    for (d in diffs) {
        if (d.kind == DiffKind.ADDED || d.kind == DiffKind.CHANGED) {
            putAt(d.path, d.newValue)
        }
    }

    // 2. Resolve all removal targets before mutating any list lengths
    val mapRemovals = ArrayList<RemovalTarget.MapEntry>()
    val listRemovals = ArrayList<RemovalTarget.ListItem>()

    for (d in diffs) {
        if (d.kind != DiffKind.REMOVED) continue
        when (val target = resolveRemovalTarget(d.path)) {
            is RemovalTarget.MapEntry -> mapRemovals += target
            is RemovalTarget.ListItem -> listRemovals += target
            null -> Unit
        }
    }

    // 3. Remove map keys first, then list items from highest index to lowest
    for (entry in mapRemovals) {
        entry.map.remove(entry.key)
    }

    listRemovals
        .sortedByDescending { it.index }
        .forEach { item ->
            if (item.index in item.list.indices) {
                item.list.removeAt(item.index)
            }
        }

    return this
}

package jsonlite

import java.util.IdentityHashMap

/** Describes how a single value changed between two JSON structures. */
enum class DiffKind {
    /** A new map key or trailing list element was added (written via [putAt]). */
    ADDED,

    /** An existing map key or list element was removed. */
    REMOVED,

    /** An existing scalar or container value was replaced. */
    CHANGED,

    /** A new element was inserted into a list at its target index (shifting subsequent elements). */
    INSERTED
}

/**
 * Strategy used by [diff] when comparing two JSON arrays.
 */
enum class ListDiffMode {
    /** Compares lists strictly index-by-index (`0 until max(left.size, right.size)`). */
    INDEX,

    /**
     * Aligns lists via Longest Common Subsequence (LCS) so insertions and deletions
     * emit minimal [DiffKind.INSERTED]/[DiffKind.REMOVED] ops instead of cascading changes.
     */
    LCS
}

/**
 * Represents a single structural difference at [path].
 *
 * @property path Unambiguous path to the affected field or list element (keys containing dots
 * or special characters are automatically quoted, e.g., `hosts."192.168.1.1".port`).
 * @property kind Whether the entry was added, removed, changed, or inserted.
 * @property oldValue Value in the source map (`null` for [DiffKind.ADDED]/[DiffKind.INSERTED]).
 * @property newValue Value in the target map (`null` for [DiffKind.REMOVED]).
 */
data class MapDiff(
    val path: String,
    val kind: DiffKind,
    val oldValue: Any?,
    val newValue: Any?
)

/** Upper bound on `left.size * right.size` for DP table allocation in [ListDiffMode.LCS]. */
private const val MAX_LCS_CELLS = 10_000L

/**
 * Computes a structural diff between this map and [other], recursing arbitrarily
 * through nested maps and lists.
 *
 * - Keys present with `null` values are distinguished from absent keys.
 * - Keys containing dots, brackets, quotes, or backslashes are quoted automatically
 *   so [applyDiff] round-trips losslessly.
 *
 * @param other Target map to compare against.
 * @param listMode List comparison strategy ([ListDiffMode.INDEX] by default, or [ListDiffMode.LCS]).
 * @param matchBy Optional identity extractor for objects inside lists when using [ListDiffMode.LCS]
 * (e.g., `{ it["id"] }`) so moved/shifted objects still produce fine-grained field diffs.
 */
fun JMap.diff(
    other: JMap,
    listMode: ListDiffMode = ListDiffMode.INDEX,
    matchBy: ((JMap) -> Any?)? = null
): List<MapDiff> {
    val result = ArrayList<MapDiff>()
    walkMap(this, other, prefix = "", out = result, listMode = listMode, matchBy = matchBy)
    return result
}

private fun walkMap(
    left: Map<*, *>,
    right: Map<*, *>,
    prefix: String,
    out: MutableList<MapDiff>,
    listMode: ListDiffMode,
    matchBy: ((JMap) -> Any?)?
) {
    val allKeys = LinkedHashSet<Any?>().apply {
        addAll(left.keys)
        addAll(right.keys)
    }

    for (rawKey in allKeys) {
        val key = rawKey?.toString() ?: continue
        val path = appendKeyPath(prefix, key)
        val inLeft = left.containsKey(rawKey)
        val inRight = right.containsKey(rawKey)

        when {
            !inLeft && inRight -> out += MapDiff(path, DiffKind.ADDED, null, right[rawKey])
            inLeft && !inRight -> out += MapDiff(path, DiffKind.REMOVED, left[rawKey], null)
            else -> diffValues(left[rawKey], right[rawKey], path, out, listMode, matchBy)
        }
    }
}

private fun walkList(
    left: List<*>,
    right: List<*>,
    prefix: String,
    out: MutableList<MapDiff>,
    listMode: ListDiffMode,
    matchBy: ((JMap) -> Any?)?
) {
    val useLcs = listMode == ListDiffMode.LCS &&
        left.size.toLong() * right.size.toLong() <= MAX_LCS_CELLS

    if (useLcs) {
        walkListLcs(left, right, prefix, out, listMode, matchBy)
    } else {
        walkListByIndex(left, right, prefix, out, listMode, matchBy)
    }
}

private fun walkListByIndex(
    left: List<*>,
    right: List<*>,
    prefix: String,
    out: MutableList<MapDiff>,
    listMode: ListDiffMode,
    matchBy: ((JMap) -> Any?)?
) {
    val maxLen = maxOf(left.size, right.size)
    for (i in 0 until maxLen) {
        val path = "$prefix[$i]"
        val inLeft = i < left.size
        val inRight = i < right.size

        when {
            !inLeft && inRight -> out += MapDiff(path, DiffKind.ADDED, null, right[i])
            inLeft && !inRight -> out += MapDiff(path, DiffKind.REMOVED, left[i], null)
            else -> diffValues(left[i], right[i], path, out, listMode, matchBy)
        }
    }
}

private fun walkListLcs(
    left: List<*>,
    right: List<*>,
    prefix: String,
    out: MutableList<MapDiff>,
    listMode: ListDiffMode,
    matchBy: ((JMap) -> Any?)?
) {
    val n = left.size
    val m = right.size
    val dp = Array(n + 1) { IntArray(m + 1) }

    // Build LCS length table bottom-up
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            dp[i][j] = if (elementsMatch(left[i], right[j], matchBy)) {
                dp[i + 1][j + 1] + 1
            } else {
                maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
    }

    // Backtrack matched (leftIndex, rightIndex) pairs in ascending order
    val matched = ArrayList<Pair<Int, Int>>()
    val matchedLeft = BooleanArray(n)
    val matchedRight = BooleanArray(m)
    var i = 0
    var j = 0
    while (i < n && j < m) {
        if (elementsMatch(left[i], right[j], matchBy)) {
            matched += i to j
            matchedLeft[i] = true
            matchedRight[j] = true
            i++
            j++
        } else if (dp[i + 1][j] >= dp[i][j + 1]) {
            i++
        } else {
            j++
        }
    }

    // 1. Emit removals using source indices
    for (li in 0 until n) {
        if (!matchedLeft[li]) {
            out += MapDiff("$prefix[$li]", DiffKind.REMOVED, left[li], null)
        }
    }

    // 2. Emit insertions using post-alignment target indices
    for (rj in 0 until m) {
        if (!matchedRight[rj]) {
            out += MapDiff("$prefix[$rj]", DiffKind.INSERTED, null, right[rj])
        }
    }

    // 3. Emit nested diffs for matched pairs using post-alignment target indices
    for ((li, rj) in matched) {
        if (left[li] != right[rj]) {
            diffValues(left[li], right[rj], "$prefix[$rj]", out, listMode, matchBy)
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun elementsMatch(left: Any?, right: Any?, matchBy: ((JMap) -> Any?)?): Boolean {
    if (matchBy != null && left is Map<*, *> && right is Map<*, *>) {
        val leftKey = matchBy(left as JMap)
        val rightKey = matchBy(right as JMap)
        if (leftKey != null && rightKey != null) {
            return leftKey == rightKey
        }
    }
    return left == right
}

private fun diffValues(
    left: Any?,
    right: Any?,
    path: String,
    out: MutableList<MapDiff>,
    listMode: ListDiffMode,
    matchBy: ((JMap) -> Any?)?
) {
    when {
        left is Map<*, *> && right is Map<*, *> -> walkMap(left, right, path, out, listMode, matchBy)
        left is List<*> && right is List<*> -> walkList(left, right, path, out, listMode, matchBy)
        left != right -> out += MapDiff(path, DiffKind.CHANGED, left, right)
    }
}

/**
 * Applies a list of [MapDiff] operations to this map in place and returns `this`.
 *
 * Operations are applied shallowest-depth first so outer list removals and insertions
 * align containers before nested diffs execute. Within each depth:
 * 1. Redundant descendant removals are skipped, and remaining list removals execute
 *    in descending index order per list.
 * 2. List insertions ([DiffKind.INSERTED]) execute in ascending index order per list.
 * 3. Additions ([DiffKind.ADDED]) and changes ([DiffKind.CHANGED]) write deep-copied values.
 */
fun JMMap.applyDiff(diffs: List<MapDiff>): JMMap {
    if (diffs.isEmpty()) return this

    val parsed = diffs.map { it to parseWritePath(it.path) }

    // Collect all removal paths so strict descendant removals can be pruned
    val removedStepPaths = parsed
        .filter { it.first.kind == DiffKind.REMOVED }
        .map { it.second }

    val filtered = parsed.filter { (diff, steps) ->
        if (diff.kind != DiffKind.REMOVED) {
            true
        } else {
            removedStepPaths.none { ancestor -> isStrictPrefix(ancestor, steps) }
        }
    }

    // Group by path depth (shallowest first) so outer container alignments happen before inner patches
    val byDepth = filtered.groupBy { it.second.size }.toSortedMap()

    for ((_, group) in byDepth) {
        // 1. Resolve and apply REMOVED operations at this depth
        val mapRemovals = ArrayList<RemovalTarget.MapEntry>()
        val listRemovals = IdentityHashMap<MutableList<Any?>, MutableSet<Int>>()

        for ((diff, steps) in group) {
            if (diff.kind != DiffKind.REMOVED) continue
            when (val target = resolveRemovalTarget(steps)) {
                is RemovalTarget.MapEntry -> mapRemovals += target
                is RemovalTarget.ListItem -> {
                    listRemovals.getOrPut(target.list) { LinkedHashSet() }.add(target.index)
                }
                null -> Unit
            }
        }

        for (entry in mapRemovals) {
            entry.map.remove(entry.key)
        }
        for ((list, indices) in listRemovals) {
            indices.sortedDescending().forEach { idx ->
                if (idx in list.indices) list.removeAt(idx)
            }
        }

        // 2. Resolve and apply INSERTED operations in ascending index order per list
        val listInsertions = IdentityHashMap<MutableList<Any?>, MutableList<Pair<Int, Any?>>>()
        for ((diff, steps) in group) {
            if (diff.kind != DiffKind.INSERTED) continue
            val (list, idx) = resolveListParent(steps) ?: continue
            listInsertions.getOrPut(list) { ArrayList() }.add(idx to diff.newValue.deepCopy())
        }

        for ((list, entries) in listInsertions) {
            entries.sortedBy { it.first }.forEach { (idx, value) ->
                val clamped = idx.coerceIn(0, list.size)
                list.add(clamped, value)
            }
        }

        // 3. Apply ADDED and CHANGED operations with deep-copied values
        for ((diff, _) in group) {
            if (diff.kind == DiffKind.ADDED || diff.kind == DiffKind.CHANGED) {
                putAt(diff.path, diff.newValue.deepCopy())
            }
        }
    }

    return this
}

private fun isStrictPrefix(prefix: List<WriteStep>, full: List<WriteStep>): Boolean {
    if (prefix.size >= full.size) return false
    for (i in prefix.indices) {
        if (prefix[i] != full[i]) return false
    }
    return true
}

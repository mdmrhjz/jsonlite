package jsonlite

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
     * Aligns lists via Myers / Longest Common Subsequence (LCS) so insertions and deletions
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

/** Max edit distance for Myers O((N+M)D) search before falling back to DP. */
private const val MAX_MYERS_D = 1000

/** Upper bound on `midLeft.size * midRight.size` for fallback DP table allocation. */
private const val MAX_DP_CELLS = 1_000_000L

/**
 * Computes a structural diff between this map and [other], recursing arbitrarily
 * through nested maps and lists.
 *
 * - Keys present with `null` values are distinguished from absent keys.
 * - Numbers are compared by mathematical value (`1 == 1L == 1.0 == JsonNumber("1.00")`).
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
    if (listMode == ListDiffMode.LCS) {
        val matched = computeLcsMatches(left, right, matchBy)
        if (matched != null) {
            emitLcsDiffs(left, right, matched, prefix, out, listMode, matchBy)
            return
        }
    }
    walkListByIndex(left, right, prefix, out, listMode, matchBy)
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

/**
 * Computes optimal ascending `(leftIndex, rightIndex)` LCS matches using:
 * 1. Common prefix & suffix trimming (handles single-point edits in O(N))
 * 2. Myers O((N+M)D) shortest edit script up to [MAX_MYERS_D] edits
 * 3. Standard DP fallback up to [MAX_DP_CELLS] cells
 */
private fun computeLcsMatches(
    left: List<*>,
    right: List<*>,
    matchBy: ((JMap) -> Any?)?
): List<Pair<Int, Int>>? {
    val n = left.size
    val m = right.size

    // 1. Trim common prefix
    var start = 0
    while (start < n && start < m && elementsMatch(left[start], right[start], matchBy)) {
        start++
    }

    // 2. Trim common suffix
    var endL = n
    var endR = m
    while (endL > start && endR > start && elementsMatch(left[endL - 1], right[endR - 1], matchBy)) {
        endL--
        endR--
    }

    val midN = endL - start
    val midM = endR - start
    val suffixLen = n - endL

    if (midN == 0 || midM == 0) {
        return ArrayList<Pair<Int, Int>>(start + suffixLen).apply {
            for (i in 0 until start) add(i to i)
            for (k in 0 until suffixLen) add((endL + k) to (endR + k))
        }
    }

    // 3. Try Myers O((N'+M')D) shortest edit script
    val midMatches = myersMatches(left, right, start, midN, midM, matchBy)
        ?: dpMatches(left, right, start, midN, midM, matchBy)
        ?: return null

    return ArrayList<Pair<Int, Int>>(start + midMatches.size + suffixLen).apply {
        for (i in 0 until start) add(i to i)
        addAll(midMatches)
        for (k in 0 until suffixLen) add((endL + k) to (endR + k))
    }
}

private fun myersMatches(
    left: List<*>,
    right: List<*>,
    start: Int,
    midN: Int,
    midM: Int,
    matchBy: ((JMap) -> Any?)?
): List<Pair<Int, Int>>? {
    val limitD = minOf(midN + midM, MAX_MYERS_D)
    val offset = limitD
    val v = IntArray(2 * limitD + 1)
    val trace = ArrayList<IntArray>()

    var foundD = -1
    for (d in 0..limitD) {
        var k = -d
        while (k <= d) {
            var x = if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                v[offset + k + 1]
            } else {
                v[offset + k - 1] + 1
            }
            var y = x - k
            while (x < midN && y < midM && elementsMatch(left[start + x], right[start + y], matchBy)) {
                x++
                y++
            }
            v[offset + k] = x
            if (x >= midN && y >= midM) {
                foundD = d
                break
            }
            k += 2
        }
        trace += v.copyOfRange(offset - d, offset + d + 1)
        if (foundD != -1) break
    }

    if (foundD == -1) return null

    // Backtrack trace to recover diagonal (matched) pairs in ascending order
    val matches = ArrayList<Pair<Int, Int>>()
    var x = midN
    var y = midM
    for (d in foundD downTo 1) {
        val prevV = trace[d - 1]
        val prevOffset = d - 1
        val k = x - y
        val prevK = if (k == -d || (k != d && prevV[prevOffset + k - 1] < prevV[prevOffset + k + 1])) {
            k + 1
        } else {
            k - 1
        }
        val prevX = prevV[prevOffset + prevK]
        val prevY = prevX - prevK
        while (x > prevX && y > prevY) {
            x--
            y--
            matches += (start + x) to (start + y)
        }
        x = prevX
        y = prevY
    }
    while (x > 0 && y > 0) {
        x--
        y--
        matches += (start + x) to (start + y)
    }
    matches.reverse()
    return matches
}

private fun dpMatches(
    left: List<*>,
    right: List<*>,
    start: Int,
    midN: Int,
    midM: Int,
    matchBy: ((JMap) -> Any?)?
): List<Pair<Int, Int>>? {
    if (midN.toLong() * midM.toLong() > MAX_DP_CELLS) return null

    val dp = Array(midN + 1) { IntArray(midM + 1) }
    for (i in midN - 1 downTo 0) {
        for (j in midM - 1 downTo 0) {
            dp[i][j] = if (elementsMatch(left[start + i], right[start + j], matchBy)) {
                dp[i + 1][j + 1] + 1
            } else {
                maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
    }

    val matches = ArrayList<Pair<Int, Int>>()
    var i = 0
    var j = 0
    while (i < midN && j < midM) {
        if (elementsMatch(left[start + i], right[start + j], matchBy)) {
            matches += (start + i) to (start + j)
            i++
            j++
        } else if (dp[i + 1][j] >= dp[i][j + 1]) {
            i++
        } else {
            j++
        }
    }
    return matches
}

private fun emitLcsDiffs(
    left: List<*>,
    right: List<*>,
    matched: List<Pair<Int, Int>>,
    prefix: String,
    out: MutableList<MapDiff>,
    listMode: ListDiffMode,
    matchBy: ((JMap) -> Any?)?
) {
    val matchedLeft = BooleanArray(left.size)
    val matchedRight = BooleanArray(right.size)
    for ((li, rj) in matched) {
        matchedLeft[li] = true
        matchedRight[rj] = true
    }

    // 1. Emit removals using source indices
    for (li in left.indices) {
        if (!matchedLeft[li]) {
            out += MapDiff("$prefix[$li]", DiffKind.REMOVED, left[li], null)
        }
    }

    // 2. Emit insertions using post-alignment target indices
    for (rj in right.indices) {
        if (!matchedRight[rj]) {
            out += MapDiff("$prefix[$rj]", DiffKind.INSERTED, null, right[rj])
        }
    }

    // 3. Emit nested diffs for matched pairs using post-alignment target indices
    for ((li, rj) in matched) {
        if (!jsonValuesEqual(left[li], right[rj])) {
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
            return jsonValuesEqual(leftKey, rightKey)
        }
    }
    return jsonValuesEqual(left, right)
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
        !jsonValuesEqual(left, right) -> out += MapDiff(path, DiffKind.CHANGED, left, right)
    }
}

/**
 * Applies a list of [MapDiff] operations to this map in place and returns `this`.
 *
 * Operations are applied shallowest-depth first so outer list removals and insertions
 * align containers before nested diffs execute. Within each depth:
 * 1. Map removals execute, and list removals execute in descending index order per list.
 * 2. List insertions ([DiffKind.INSERTED]) execute in ascending index order per list.
 * 3. Additions ([DiffKind.ADDED]) and changes ([DiffKind.CHANGED]) write deep-copied values.
 */
fun JMMap.applyDiff(diffs: List<MapDiff>): JMMap {
    if (diffs.isEmpty()) return this

    val parsed = diffs.map { it to parseWritePath(it.path) }

    // Group by path depth (shallowest first) so outer container alignments happen before inner patches
    val byDepth = parsed.groupBy { it.second.size }
    for (depth in byDepth.keys.sorted()) {
        val group = byDepth.getValue(depth)

        // 1. Resolve and apply REMOVED operations at this depth
        val mapRemovals = ArrayList<RemovalTarget.MapEntry>()
        val listRemovals = IdentityBuckets<MutableList<Any?>, MutableSet<Int>>()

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
        listRemovals.forEach { list, indices ->
            indices.sortedDescending().forEach { idx ->
                if (idx in list.indices) list.removeAt(idx)
            }
        }

        // 2. Resolve and apply INSERTED operations in ascending index order per list
        val listInsertions = IdentityBuckets<MutableList<Any?>, MutableList<Pair<Int, Any?>>>()
        for ((diff, steps) in group) {
            if (diff.kind != DiffKind.INSERTED) continue
            val (list, idx) = resolveListParent(steps) ?: continue
            listInsertions.getOrPut(list) { ArrayList() }.add(idx to diff.newValue.deepCopy())
        }

        listInsertions.forEach { list, entries ->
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

/**
 * Reference-identity bucket map (`===`) that groups entries by object instance rather than
 * structural equality (`==`), preventing distinct mutable containers with identical contents
 * from colliding.
 */
private class IdentityBuckets<K : Any, V> {
    private val entries = ArrayList<Pair<K, V>>()

    fun getOrPut(key: K, defaultValue: () -> V): V {
        for ((existingKey, value) in entries) {
            if (existingKey === key) return value
        }
        val created = defaultValue()
        entries += key to created
        return created
    }

    fun forEach(action: (K, V) -> Unit) {
        for ((k, v) in entries) action(k, v)
    }
}

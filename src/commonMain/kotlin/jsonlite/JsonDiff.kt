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
     * Aligns lists via linear-space Myers divide-and-conquer LCS so insertions and deletions
     * emit minimal [DiffKind.INSERTED]/[DiffKind.REMOVED] ops at any edit distance.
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

private sealed interface DiffFrame {
    val left: Any
    val right: Any

    class MapFrame(
        override val left: Map<*, *>,
        override val right: Map<*, *>,
        val prefix: String,
        val keys: List<Any?>,
        var index: Int = 0
    ) : DiffFrame

    class IndexListFrame(
        override val left: List<*>,
        override val right: List<*>,
        val prefix: String,
        val maxLen: Int,
        var index: Int = 0
    ) : DiffFrame

    class MatchedListFrame(
        override val left: List<*>,
        override val right: List<*>,
        val prefix: String,
        val matched: List<Pair<Int, Int>>,
        var index: Int = 0
    ) : DiffFrame
}

/**
 * Computes a structural diff between this map and [other] iteratively, guarding against
 * circular references and excessive nesting depth without call-stack recursion.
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
    val stack = ArrayList<DiffFrame>()

    fun checkEnter(left: Any, right: Any) {
        if (stack.size >= MAX_TRAVERSAL_DEPTH) {
            throw IllegalArgumentException(
                "Maximum diff nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        for (frame in stack) {
            if (frame.left === left || frame.right === right) {
                throw IllegalArgumentException("Circular reference detected during diff")
            }
        }
    }

    fun pushMap(left: Map<*, *>, right: Map<*, *>, prefix: String) {
        checkEnter(left, right)
        val allKeys = LinkedHashSet<Any?>(left.size + right.size).apply {
            addAll(left.keys)
            addAll(right.keys)
        }
        if (allKeys.isNotEmpty()) {
            stack += DiffFrame.MapFrame(left, right, prefix, allKeys.toList())
        }
    }

    fun pushList(left: List<*>, right: List<*>, prefix: String) {
        checkEnter(left, right)
        if (listMode == ListDiffMode.LCS) {
            val remainingDepth = (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)
            val matched = computeLinearMyersLcs(left, right, matchBy, remainingDepth)

            val matchedLeft = BooleanArray(left.size)
            val matchedRight = BooleanArray(right.size)
            for ((li, rj) in matched) {
                matchedLeft[li] = true
                matchedRight[rj] = true
            }

            // 1. Emit removals using source indices
            for (li in left.indices) {
                if (!matchedLeft[li]) {
                    result += MapDiff("$prefix[$li]", DiffKind.REMOVED, left[li], null)
                }
            }

            // 2. Emit insertions using post-alignment target indices
            for (rj in right.indices) {
                if (!matchedRight[rj]) {
                    result += MapDiff("$prefix[$rj]", DiffKind.INSERTED, null, right[rj])
                }
            }

            // 3. Queue nested diffs for matched pairs using post-alignment target indices
            if (matched.isNotEmpty()) {
                stack += DiffFrame.MatchedListFrame(left, right, prefix, matched)
            }
        } else {
            val maxLen = maxOf(left.size, right.size)
            if (maxLen > 0) {
                stack += DiffFrame.IndexListFrame(left, right, prefix, maxLen)
            }
        }
    }

    fun diffValues(left: Any?, right: Any?, path: String) {
        when {
            left is Map<*, *> && right is Map<*, *> -> pushMap(left, right, path)
            left is List<*> && right is List<*> -> pushList(left, right, path)
            !jsonValuesEqual(left, right, (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)) -> {
                result += MapDiff(path, DiffKind.CHANGED, left, right)
            }
        }
    }

    pushMap(this, other, prefix = "")

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is DiffFrame.MapFrame -> {
                if (frame.index == frame.keys.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val rawKey = frame.keys[frame.index++]
                    val key = rawKey?.toString() ?: continue
                    val path = appendKeyPath(frame.prefix, key)
                    val inLeft = frame.left.containsKey(rawKey)
                    val inRight = frame.right.containsKey(rawKey)

                    when {
                        !inLeft && inRight -> result += MapDiff(path, DiffKind.ADDED, null, frame.right[rawKey])
                        inLeft && !inRight -> result += MapDiff(path, DiffKind.REMOVED, frame.left[rawKey], null)
                        else -> diffValues(frame.left[rawKey], frame.right[rawKey], path)
                    }
                }
            }
            is DiffFrame.IndexListFrame -> {
                if (frame.index == frame.maxLen) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val i = frame.index++
                    val path = "${frame.prefix}[$i]"
                    val inLeft = i < frame.left.size
                    val inRight = i < frame.right.size

                    when {
                        !inLeft && inRight -> result += MapDiff(path, DiffKind.ADDED, null, frame.right[i])
                        inLeft && !inRight -> result += MapDiff(path, DiffKind.REMOVED, frame.left[i], null)
                        else -> diffValues(frame.left[i], frame.right[i], path)
                    }
                }
            }
            is DiffFrame.MatchedListFrame -> {
                if (frame.index == frame.matched.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val (li, rj) = frame.matched[frame.index++]
                    val remainingDepth = (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)
                    if (!jsonValuesEqual(frame.left[li], frame.right[rj], remainingDepth)) {
                        diffValues(frame.left[li], frame.right[rj], "${frame.prefix}[$rj]")
                    }
                }
            }
        }
    }

    return result
}

// -----------------------------------------------------------------------------
// Linear-Space Iterative Myers Divide-and-Conquer LCS
// -----------------------------------------------------------------------------

/** Wraps non-null `matchBy` keys so they only match other maps with the same identity key. */
private data class MatchIdentityKey(val canonical: Any)

private sealed interface LcsTask {
    class Range(val a0: Int, val a1: Int, val b0: Int, val b1: Int) : LcsTask
    class EmitMatch(val aStart: Int, val bStart: Int, val length: Int) : LcsTask
}

private data class MiddleSnake(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

@Suppress("UNCHECKED_CAST")
private fun elementLcsKey(
    item: Any?,
    matchBy: ((JMap) -> Any?)?,
    maxDepth: Int
): Any? {
    if (matchBy != null && item is Map<*, *>) {
        val idKey = matchBy(item as JMap)
        if (idKey != null) {
            val canon = canonicalizeKey(idKey, maxDepth)
            if (canon != null) return MatchIdentityKey(canon)
        }
    }
    return canonicalizeKey(item, maxDepth)
}

/**
 * Computes an exact optimal ascending list of `(leftIndex, rightIndex)` LCS matches
 * in O(N + M) memory using:
 * 1. Canonical key -> dense integer ID mapping (`IntArray`)
 * 2. Absent-element pruning (elements not present on the opposite side cannot participate in LCS)
 * 3. Iterative Myers linear-space divide-and-conquer with reusable forward/reverse buffers
 */
private fun computeLinearMyersLcs(
    left: List<*>,
    right: List<*>,
    matchBy: ((JMap) -> Any?)?,
    maxDepth: Int
): List<Pair<Int, Int>> {
    if (left.isEmpty() || right.isEmpty()) return emptyList()

    val keyToId = HashMap<Any?, Int>(left.size + right.size)
    val leftIds = IntArray(left.size)
    val leftPresent = HashSet<Int>(left.size)
    for (i in left.indices) {
        val key = elementLcsKey(left[i], matchBy, maxDepth)
        val id = keyToId.getOrPut(key) { keyToId.size }
        leftIds[i] = id
        leftPresent += id
    }

    val rightIds = IntArray(right.size)
    val rightPresent = HashSet<Int>(right.size)
    for (j in right.indices) {
        val key = elementLcsKey(right[j], matchBy, maxDepth)
        val id = keyToId.getOrPut(key) { keyToId.size }
        rightIds[j] = id
        rightPresent += id
    }

    // Prune elements absent from the opposite side (mathematically preserves exact LCS)
    val aOrigList = ArrayList<Int>(left.size)
    for (i in leftIds.indices) {
        if (leftIds[i] in rightPresent) aOrigList += i
    }
    val bOrigList = ArrayList<Int>(right.size)
    for (j in rightIds.indices) {
        if (rightIds[j] in leftPresent) bOrigList += j
    }
    if (aOrigList.isEmpty() || bOrigList.isEmpty()) return emptyList()

    val aOrig = IntArray(aOrigList.size) { aOrigList[it] }
    val aIds = IntArray(aOrig.size) { leftIds[aOrig[it]] }
    val bOrig = IntArray(bOrigList.size) { bOrigList[it] }
    val bIds = IntArray(bOrig.size) { rightIds[bOrig[it]] }

    val maxBuf = 2 * ((aIds.size + bIds.size + 1) / 2) + 3
    val vf = IntArray(maxBuf)
    val vb = IntArray(maxBuf)

    fun findMiddleSnake(a0: Int, aLen: Int, b0: Int, bLen: Int): MiddleSnake {
        val delta = aLen - bLen
        val odd = (delta and 1) != 0
        val maxD = (aLen + bLen + 1) / 2
        val offset = maxD + 1
        vf[offset + 1] = 0
        vb[offset + 1] = 0

        for (d in 0..maxD) {
            // Forward pass
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && vf[offset + k - 1] < vf[offset + k + 1])) {
                    vf[offset + k + 1]
                } else {
                    vf[offset + k - 1] + 1
                }
                var y = x - k
                val x0 = x
                val y0 = y
                while (x < aLen && y < bLen && aIds[a0 + x] == bIds[b0 + y]) {
                    x++
                    y++
                }
                vf[offset + k] = x
                if (odd) {
                    val rk = delta - k
                    if (rk >= -(d - 1) && rk <= d - 1 && vf[offset + k] + vb[offset + rk] >= aLen) {
                        return MiddleSnake(x0, y0, x, y)
                    }
                }
                k += 2
            }

            // Backward pass
            k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && vb[offset + k - 1] < vb[offset + k + 1])) {
                    vb[offset + k + 1]
                } else {
                    vb[offset + k - 1] + 1
                }
                var y = x - k
                val xEnd = aLen - x
                val yEnd = bLen - y
                while (x < aLen && y < bLen && aIds[a0 + aLen - 1 - x] == bIds[b0 + bLen - 1 - y]) {
                    x++
                    y++
                }
                vb[offset + k] = x
                if (!odd) {
                    val fk = delta - k
                    if (fk >= -d && fk <= d && vf[offset + fk] + vb[offset + k] >= aLen) {
                        return MiddleSnake(aLen - x, bLen - y, xEnd, yEnd)
                    }
                }
                k += 2
            }
        }
        error("Myers middle snake invariant violated")
    }

    val matches = ArrayList<Pair<Int, Int>>()
    val stack = ArrayList<LcsTask>()
    stack += LcsTask.Range(0, aIds.size, 0, bIds.size)

    while (stack.isNotEmpty()) {
        when (val task = stack.removeAt(stack.lastIndex)) {
            is LcsTask.EmitMatch -> {
                for (k in 0 until task.length) {
                    matches += aOrig[task.aStart + k] to bOrig[task.bStart + k]
                }
            }
            is LcsTask.Range -> {
                var a0 = task.a0
                var a1 = task.a1
                var b0 = task.b0
                var b1 = task.b1

                // Trim common prefix
                var prefix = 0
                while (a0 + prefix < a1 && b0 + prefix < b1 && aIds[a0 + prefix] == bIds[b0 + prefix]) {
                    prefix++
                }
                if (prefix > 0) {
                    for (k in 0 until prefix) {
                        matches += aOrig[a0 + k] to bOrig[b0 + k]
                    }
                    a0 += prefix
                    b0 += prefix
                }

                // Trim common suffix
                var suffix = 0
                while (a1 - suffix > a0 && b1 - suffix > b0 && aIds[a1 - 1 - suffix] == bIds[b1 - 1 - suffix]) {
                    suffix++
                }
                if (suffix > 0) {
                    a1 -= suffix
                    b1 -= suffix
                    stack += LcsTask.EmitMatch(a1, b1, suffix)
                }

                val aLen = a1 - a0
                val bLen = b1 - b0
                if (aLen == 0 || bLen == 0) continue

                val snake = findMiddleSnake(a0, aLen, b0, bLen)
                val snakeLen = snake.x1 - snake.x0

                // Push in reverse order so LIFO produces ascending matches: left -> snake -> right
                if (a0 + snake.x1 < a1 && b0 + snake.y1 < b1) {
                    stack += LcsTask.Range(a0 + snake.x1, a1, b0 + snake.y1, b1)
                }
                if (snakeLen > 0) {
                    stack += LcsTask.EmitMatch(a0 + snake.x0, b0 + snake.y0, snakeLen)
                }
                if (snake.x0 > 0 && snake.y0 > 0) {
                    stack += LcsTask.Range(a0, a0 + snake.x0, b0, b0 + snake.y0)
                }
            }
        }
    }

    return matches
}

// -----------------------------------------------------------------------------
// Atomic applyDiff
// -----------------------------------------------------------------------------

/**
 * Atomically applies a list of [MapDiff] operations to this map in place and returns `this`.
 *
 * All operations are staged on a deep copy and committed only if every step succeeds. If any
 * path is invalid, conflicts with an existing scalar/container, or exceeds padding limits,
 * an exception is thrown and this map remains completely untouched.
 *
 * Within each path depth (shallowest first):
 * 1. Map removals execute, and list removals execute in descending index order per list.
 * 2. List insertions ([DiffKind.INSERTED]) execute in ascending index order per list.
 * 3. Additions ([DiffKind.ADDED]) and changes ([DiffKind.CHANGED]) write deep-copied values.
 */
fun JMMap.applyDiff(diffs: List<MapDiff>): JMMap {
    if (diffs.isEmpty()) return this

    // Parse all paths upfront before copying or mutating
    val parsed = diffs.map { it to parseWritePath(it.path) }

    // Stage all mutations on an isolated working copy for all-or-nothing atomicity
    val working = this.deepCopy()
    val byDepth = parsed.groupBy { it.second.size }

    for (depth in byDepth.keys.sorted()) {
        val group = byDepth.getValue(depth)

        // 1. Resolve and apply REMOVED operations at this depth
        val mapRemovals = ArrayList<RemovalTarget.MapEntry>()
        val listRemovals = IdentityBuckets<MutableList<Any?>, MutableSet<Int>>()

        for ((diff, steps) in group) {
            if (diff.kind != DiffKind.REMOVED) continue
            when (val target = working.resolveRemovalTarget(steps)) {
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
            val (list, idx) = working.resolveListParent(steps) ?: continue
            listInsertions.getOrPut(list) { ArrayList() }.add(idx to Json.copy(diff.newValue))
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
                working.putAt(diff.path, Json.copy(diff.newValue))
            }
        }
    }

    // Commit atomically in place
    this.clear()
    this.putAll(working)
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

package jsonlite

/** Describes how a single value changed between two JSON structures. */
enum class DiffKind {
    /** A new map key or trailing list element was added. */
    ADDED,

    /** An existing map key or list element was removed. */
    REMOVED,

    /** An existing scalar, container, or root value was replaced. */
    CHANGED,

    /** A new element was inserted into a list at its post-insertion index (shifting subsequent elements). */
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
 * or special characters are automatically quoted, e.g., `hosts."192.168.1.1".port`; root array
 * diffs start with `[i]`; incompatible root scalar/container changes use `""`).
 * @property kind Whether the entry was added, removed, changed, or inserted.
 * @property oldValue Value in the source structure (`null` for [DiffKind.ADDED]/[DiffKind.INSERTED]).
 * @property newValue Value in the target structure (`null` for [DiffKind.REMOVED]).
 */
data class JsonDiff(
    val path: String,
    val kind: DiffKind,
    val oldValue: Any?,
    val newValue: Any?
)

private sealed interface DiffFrame {
    val left: Any
    val right: Any

    /**
     * Two-phase map diff frame avoiding `LinkedHashSet` allocations:
     * - Phase 0 iterates [left] entries in order and counts keys present in [right].
     * - Phase 1 (skipped completely when `matchedInRight == right.size`) iterates [right]
     *   entries and emits `ADDED` for keys absent from [left].
     */
    class MapFrame(
        override val left: Map<*, *>,
        override val right: Map<*, *>,
        val prefix: String,
        val leftIter: Iterator<Map.Entry<*, *>>,
        var rightIter: Iterator<Map.Entry<*, *>>? = null,
        var matchedInRight: Int = 0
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
        val matchedLeftIdx: IntArray,
        val matchedRightIdx: IntArray,
        val matchCount: Int,
        var index: Int = 0
    ) : DiffFrame
}

/**
 * Computes a structural diff between this map and [other] iteratively, guarding against
 * circular references and excessive nesting depth without call-stack recursion.
 *
 * - Keys present with `null` values are distinguished from absent keys.
 * - Numbers are compared by mathematical value (`1 == 1L == 1.0 == JsonNumber("1.00")`).
 * - Because `jsonlite` uses no reflection, non-`Map`/`List` objects (such as Kotlin `data class`
 *   values placed directly in a map) are compared as opaque leaves via `==`.
 * - Keys containing dots, brackets, quotes, or backslashes are quoted automatically
 *   so [applyDiff] round-trips losslessly.
 *
 * @param other Target map to compare against.
 * @param listMode List comparison strategy ([ListDiffMode.INDEX] by default, or [ListDiffMode.LCS]).
 * @param matchBy Optional [JsonScope] identity extractor for objects inside lists when using
 * [ListDiffMode.LCS] (e.g., `{ it["id"] }` or `{ it.str("meta.sku") }`).
 */
fun JMap.diff(
    other: JMap,
    listMode: ListDiffMode = ListDiffMode.INDEX,
    matchBy: (JsonScope.(JMap) -> Any?)? = null
): List<JsonDiff> = diffAny(this, other, listMode, matchBy)

/**
 * Computes a structural diff between this list of JSON objects and [other], emitting real
 * root-array paths (e.g., `"[0].port"`, `"[2]"`).
 *
 * @param other Target list of JSON objects to compare against.
 * @param listMode List comparison strategy ([ListDiffMode.INDEX] by default, or [ListDiffMode.LCS]).
 * @param matchBy Optional [JsonScope] identity extractor for objects inside lists when using [ListDiffMode.LCS].
 */
fun List<JMap>.diff(
    other: List<JMap>,
    listMode: ListDiffMode = ListDiffMode.INDEX,
    matchBy: (JsonScope.(JMap) -> Any?)? = null
): List<JsonDiff> = diffAny(this, other, listMode, matchBy)

internal fun diffAny(
    rootLeft: Any?,
    rootRight: Any?,
    listMode: ListDiffMode = ListDiffMode.INDEX,
    matchBy: (JsonScope.(JMap) -> Any?)? = null
): List<JsonDiff> {
    if (rootLeft === rootRight) return emptyList()

    val result = ArrayList<JsonDiff>()
    val stack = ArrayList<DiffFrame>()

    fun checkEnter(left: Any, right: Any) {
        if (stack.size >= MAX_TRAVERSAL_DEPTH) {
            throw IllegalArgumentException(
                "Maximum diff nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        var i = 0
        val depth = stack.size
        while (i < depth) {
            val frame = stack[i]
            if (frame.left === left || frame.right === right) {
                throw IllegalArgumentException("Circular reference detected during diff")
            }
            i++
        }
    }

    fun pushMap(left: Map<*, *>, right: Map<*, *>, prefix: String) {
        checkEnter(left, right)
        if (left.isNotEmpty() || right.isNotEmpty()) {
            stack += DiffFrame.MapFrame(left, right, prefix, left.entries.iterator())
        }
    }

    fun pushList(left: List<*>, right: List<*>, prefix: String) {
        checkEnter(left, right)
        val leftRandom = if (left is RandomAccess) left else ArrayList(left)
        val rightRandom = if (right is RandomAccess) right else ArrayList(right)
        if (listMode == ListDiffMode.LCS) {
            val remainingDepth = (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)
            val lcs = computeLinearMyersLcs(leftRandom, rightRandom, matchBy, remainingDepth)

            val matchedLeft = BooleanArray(leftRandom.size)
            val matchedRight = BooleanArray(rightRandom.size)
            for (k in 0 until lcs.count) {
                matchedLeft[lcs.leftIdx[k]] = true
                matchedRight[lcs.rightIdx[k]] = true
            }

            // 1. Emit removals using source indices
            for (li in leftRandom.indices) {
                if (!matchedLeft[li]) {
                    result += JsonDiff("$prefix[$li]", DiffKind.REMOVED, leftRandom[li], null)
                }
            }

            // 2. Emit insertions using post-alignment target indices
            for (rj in rightRandom.indices) {
                if (!matchedRight[rj]) {
                    result += JsonDiff("$prefix[$rj]", DiffKind.INSERTED, null, rightRandom[rj])
                }
            }

            // 3. Queue nested diffs for matched pairs using post-alignment target indices
            if (lcs.count > 0) {
                stack += DiffFrame.MatchedListFrame(
                    leftRandom, rightRandom, prefix, lcs.leftIdx, lcs.rightIdx, lcs.count
                )
            }
        } else {
            val maxLen = maxOf(leftRandom.size, rightRandom.size)
            if (maxLen > 0) {
                stack += DiffFrame.IndexListFrame(leftRandom, rightRandom, prefix, maxLen)
            }
        }
    }

    fun diffValues(left: Any?, right: Any?, path: String) {
        if (left === right) return
        when {
            left is Map<*, *> && right is Map<*, *> -> pushMap(left, right, path)
            left is List<*> && right is List<*> -> pushList(left, right, path)
            !jsonValuesEqual(left, right, (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)) -> {
                result += JsonDiff(path, DiffKind.CHANGED, left, right)
            }
        }
    }

    diffValues(rootLeft, rootRight, path = "")

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is DiffFrame.MapFrame -> {
                val leftIter = frame.leftIter
                if (leftIter.hasNext()) {
                    val entry = leftIter.next()
                    val rawKey = entry.key
                    val inRight = frame.right.containsKey(rawKey)
                    if (inRight) frame.matchedInRight++
                    val key = if (rawKey == null) continue else if (rawKey is String) rawKey else rawKey.toString()

                    if (!inRight) {
                        result += JsonDiff(appendKeyPath(frame.prefix, key), DiffKind.REMOVED, entry.value, null)
                    } else {
                        val lv = entry.value
                        val rv = frame.right[rawKey]
                        if (lv !== rv) {
                            when {
                                lv is Map<*, *> && rv is Map<*, *> -> pushMap(lv, rv, appendKeyPath(frame.prefix, key))
                                lv is List<*> && rv is List<*> -> pushList(lv, rv, appendKeyPath(frame.prefix, key))
                                !jsonValuesEqual(lv, rv, (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)) -> {
                                    result += JsonDiff(appendKeyPath(frame.prefix, key), DiffKind.CHANGED, lv, rv)
                                }
                            }
                        }
                    }
                } else {
                    if (frame.matchedInRight == frame.right.size) {
                        stack.removeAt(stack.lastIndex)
                    } else {
                        val rightIter = frame.rightIter ?: frame.right.entries.iterator().also { frame.rightIter = it }
                        if (!rightIter.hasNext()) {
                            stack.removeAt(stack.lastIndex)
                        } else {
                            val entry = rightIter.next()
                            val rawKey = entry.key ?: continue
                            if (!frame.left.containsKey(rawKey)) {
                                val key = if (rawKey is String) rawKey else rawKey.toString()
                                result += JsonDiff(appendKeyPath(frame.prefix, key), DiffKind.ADDED, null, entry.value)
                            }
                        }
                    }
                }
            }
            is DiffFrame.IndexListFrame -> {
                if (frame.index == frame.maxLen) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val i = frame.index++
                    val inLeft = i < frame.left.size
                    val inRight = i < frame.right.size

                    when {
                        !inLeft && inRight -> result += JsonDiff("${frame.prefix}[$i]", DiffKind.ADDED, null, frame.right[i])
                        inLeft && !inRight -> result += JsonDiff("${frame.prefix}[$i]", DiffKind.REMOVED, frame.left[i], null)
                        else -> {
                            val lv = frame.left[i]
                            val rv = frame.right[i]
                            if (lv !== rv) {
                                when {
                                    lv is Map<*, *> && rv is Map<*, *> -> pushMap(lv, rv, "${frame.prefix}[$i]")
                                    lv is List<*> && rv is List<*> -> pushList(lv, rv, "${frame.prefix}[$i]")
                                    !jsonValuesEqual(lv, rv, (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)) -> {
                                        result += JsonDiff("${frame.prefix}[$i]", DiffKind.CHANGED, lv, rv)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            is DiffFrame.MatchedListFrame -> {
                val leftList = frame.left
                val rightList = frame.right
                val lIdx = frame.matchedLeftIdx
                val rIdx = frame.matchedRightIdx
                val count = frame.matchCount
                val remainingDepth = (MAX_TRAVERSAL_DEPTH - stack.size).coerceAtLeast(1)
                var pushed = false
                while (frame.index < count) {
                    val k = frame.index++
                    val li = lIdx[k]
                    val rj = rIdx[k]
                    val lv = leftList[li]
                    val rv = rightList[rj]
                    if (lv !== rv && !jsonValuesEqual(lv, rv, remainingDepth)) {
                        val prevSize = stack.size
                        diffValues(lv, rv, "${frame.prefix}[$rj]")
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

    return result
}

// -----------------------------------------------------------------------------
// Linear-Space Iterative Myers Divide-and-Conquer LCS (Zero-Boxing Primitive Arrays)
// -----------------------------------------------------------------------------

private class LcsMatches(
    val leftIdx: IntArray,
    val rightIdx: IntArray,
    val count: Int
)

private val EMPTY_LCS_MATCHES = LcsMatches(IntArray(0), IntArray(0), 0)

private sealed interface LcsTask {
    class Range(val a0: Int, val a1: Int, val b0: Int, val b1: Int) : LcsTask
    class EmitMatch(val aStart: Int, val bStart: Int, val length: Int) : LcsTask
}

private data class MiddleSnake(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

/**
 * Computes an exact optimal ascending set of `(leftIndex, rightIndex)` LCS matches
 * in O(N + M) memory using:
 * 1. Separate dense-ID maps for `matchBy` identities vs values
 * 2. Primitive `BooleanArray` / `IntArray` absent-element pruning
 * 3. Outer prefix/suffix trimming before lazy Myers buffer allocation
 */
@Suppress("UNCHECKED_CAST")
private fun computeLinearMyersLcs(
    left: List<*>,
    right: List<*>,
    matchBy: (JsonScope.(JMap) -> Any?)?,
    maxDepth: Int
): LcsMatches {
    if (left.isEmpty() || right.isEmpty()) return EMPTY_LCS_MATCHES

    val idKeyToDense = if (matchBy != null) HashMap<Any, Int>(mapCapacity(left.size)) else null
    val valKeyToDense = HashMap<Any?, Int>(if (matchBy != null) 16 else mapCapacity(left.size))
    var nextId = 0

    val leftIds = IntArray(left.size)
    for (i in left.indices) {
        val item = left[i]
        var denseId = -1
        if (matchBy != null && item is Map<*, *>) {
            val rawId = JsonScope.Default.matchBy(item as JMap)
            if (rawId != null) {
                val canon = canonicalizeKey(rawId, maxDepth)
                if (canon != null) {
                    denseId = idKeyToDense!!.getOrPut(canon) { nextId++ }
                }
            }
        }
        if (denseId == -1) {
            val canon = canonicalizeKey(item, maxDepth)
            denseId = valKeyToDense.getOrPut(canon) { nextId++ }
        }
        leftIds[i] = denseId
    }

    val leftUniqueCount = nextId
    val inRight = BooleanArray(leftUniqueCount)
    val bOrig = IntArray(right.size)
    val bIds = IntArray(right.size)
    var bCount = 0

    for (j in right.indices) {
        val item = right[j]
        var denseId: Int? = null
        var usedIdentity = false
        if (matchBy != null && item is Map<*, *>) {
            val rawId = JsonScope.Default.matchBy(item as JMap)
            if (rawId != null) {
                val canon = canonicalizeKey(rawId, maxDepth)
                if (canon != null) {
                    usedIdentity = true
                    denseId = idKeyToDense!![canon]
                }
            }
        }
        if (!usedIdentity) {
            val canon = canonicalizeKey(item, maxDepth)
            denseId = valKeyToDense[canon]
        }
        if (denseId != null) {
            inRight[denseId] = true
            bOrig[bCount] = j
            bIds[bCount] = denseId
            bCount++
        }
    }
    if (bCount == 0) return EMPTY_LCS_MATCHES

    val aOrig = IntArray(left.size)
    val aIds = IntArray(left.size)
    var aCount = 0
    for (i in leftIds.indices) {
        val id = leftIds[i]
        if (inRight[id]) {
            aOrig[aCount] = i
            aIds[aCount] = id
            aCount++
        }
    }
    if (aCount == 0) return EMPTY_LCS_MATCHES

    val maxMatches = minOf(aCount, bCount)
    val matchedLeftIdx = IntArray(maxMatches)
    val matchedRightIdx = IntArray(maxMatches)
    var matchCount = 0

    // Trim outer common prefix & suffix before allocating Myers diagonal buffers
    var outerA0 = 0
    var outerA1 = aCount
    var outerB0 = 0
    var outerB1 = bCount
    while (outerA0 < outerA1 && outerB0 < outerB1 && aIds[outerA0] == bIds[outerB0]) {
        matchedLeftIdx[matchCount] = aOrig[outerA0]
        matchedRightIdx[matchCount] = bOrig[outerB0]
        matchCount++
        outerA0++
        outerB0++
    }
    var outerSuffix = 0
    while (outerA1 - outerSuffix > outerA0 && outerB1 - outerSuffix > outerB0 &&
        aIds[outerA1 - 1 - outerSuffix] == bIds[outerB1 - 1 - outerSuffix]
    ) {
        outerSuffix++
    }
    outerA1 -= outerSuffix
    outerB1 -= outerSuffix

    val midALen = outerA1 - outerA0
    val midBLen = outerB1 - outerB0

    if (midALen > 0 && midBLen > 0) {
        val maxBuf = 2 * ((midALen + midBLen + 1) / 2) + 3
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

        val stack = ArrayList<LcsTask>()
        stack += LcsTask.Range(outerA0, outerA1, outerB0, outerB1)

        while (stack.isNotEmpty()) {
            when (val task = stack.removeAt(stack.lastIndex)) {
                is LcsTask.EmitMatch -> {
                    for (k in 0 until task.length) {
                        matchedLeftIdx[matchCount] = aOrig[task.aStart + k]
                        matchedRightIdx[matchCount] = bOrig[task.bStart + k]
                        matchCount++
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
                            matchedLeftIdx[matchCount] = aOrig[a0 + k]
                            matchedRightIdx[matchCount] = bOrig[b0 + k]
                            matchCount++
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
    }

    // Emit outer common suffix in ascending order
    for (k in 0 until outerSuffix) {
        matchedLeftIdx[matchCount] = aOrig[outerA1 + k]
        matchedRightIdx[matchCount] = bOrig[outerB1 + k]
        matchCount++
    }

    return LcsMatches(matchedLeftIdx, matchedRightIdx, matchCount)
}

// -----------------------------------------------------------------------------
// Atomic applyDiff (JMMap, MutableList<JMMap>, and Json.applyDiff)
// -----------------------------------------------------------------------------

/**
 * Atomically applies a list of [JsonDiff] operations to this map in place and returns `this`.
 *
 * All operations are staged on a full [deepCopy] (O(document) time and memory) and
 * committed only if every step succeeds. If any path is invalid, conflicts with an existing
 * scalar/container, targets a missing/non-list parent for [DiffKind.INSERTED], or is out of
 * bounds, an exception is thrown and this map remains completely untouched.
 *
 * **Negative `INSERTED` indices:** [DiffKind.INSERTED] resolves negative indices against the
 * post-insertion list length (`size + 1 + idx`), so `-1` appends to the end (even on `[]`) and
 * `-2` inserts before the last element. Non-negative insertions run in ascending index order,
 * followed by negative insertions in caller-supplied order.
 *
 * **Reference note:** While the top-level receiver identity stays unchanged, committing the
 * staged copy replaces every nested map and list inside it with new instances.
 */
fun JMMap.applyDiff(diffs: List<JsonDiff>): JMMap {
    if (diffs.isEmpty()) return this

    val parsed = diffs.map { it to parseWritePath(it.path, requireLeadingKey = true) }
    val working = this.deepCopy()
    applyParsedDiffsToRoot(working, parsed, requireMapRootElements = false)

    this.clear()
    this.putAll(working)
    return this
}

/**
 * Atomically applies a list of root-array [JsonDiff] operations to this mutable list of JSON
 * objects in place and returns `this`.
 *
 * Every path must begin with an array index (e.g., `"[0].port"`, `"[-1]"`). Any root-level
 * insertion, addition, or replacement whose `newValue` is not a `Map` (or attempts to pad
 * `null` gaps at root level) throws an exception and leaves this list untouched.
 */
@Suppress("UNCHECKED_CAST")
fun MutableList<JMMap>.applyDiff(diffs: List<JsonDiff>): MutableList<JMMap> {
    if (diffs.isEmpty()) return this

    val parsed = diffs.map { diff ->
        val steps = parseWritePath(diff.path, requireLeadingKey = false)
        require(steps.first() is WriteStep.Index) {
            "Write path on a JSON array must start with an index: '${diff.path}'"
        }
        if (steps.size == 1 && (diff.kind == DiffKind.INSERTED || diff.kind == DiffKind.ADDED || diff.kind == DiffKind.CHANGED)) {
            if (diff.newValue !is Map<*, *>) {
                throw IllegalStateException(
                    "Cannot write non-object ${diff.newValue?.let { it::class.simpleName } ?: "null"} into MutableList<JMMap> at '${diff.path}'"
                )
            }
        }
        diff to steps
    }

    val working = deepCopyBounded(this, MAX_TRAVERSAL_DEPTH) as MutableList<Any?>
    applyParsedDiffsToRoot(working, parsed, requireMapRootElements = true)

    this.clear()
    this.addAll(working as List<JMMap>)
    return this
}

@Suppress("UNCHECKED_CAST")
internal fun applyDiffAny(target: Any?, diffs: List<JsonDiff>): Any? {
    if (diffs.isEmpty()) return deepCopyBounded(target, MAX_TRAVERSAL_DEPTH)

    // Handle root-level replacement (path == "")
    val hasRootOp = diffs.any { it.path.isEmpty() }
    if (hasRootOp) {
        require(diffs.size == 1 && diffs[0].kind == DiffKind.CHANGED) {
            "Root-level diff (path == \"\") must be a single CHANGED operation"
        }
        return deepCopyBounded(diffs[0].newValue, MAX_TRAVERSAL_DEPTH)
    }

    return when (target) {
        is Map<*, *> -> {
            val parsed = diffs.map { it to parseWritePath(it.path, requireLeadingKey = true) }
            val working = deepCopyBounded(target, MAX_TRAVERSAL_DEPTH) as JMMap
            applyParsedDiffsToRoot(working, parsed, requireMapRootElements = false)
            working
        }
        is List<*> -> {
            val parsed = diffs.map { diff ->
                val steps = parseWritePath(diff.path, requireLeadingKey = false)
                require(steps.first() is WriteStep.Index) {
                    "Write path on a JSON array must start with an index: '${diff.path}'"
                }
                diff to steps
            }
            val working = deepCopyBounded(target, MAX_TRAVERSAL_DEPTH) as MutableList<Any?>
            applyParsedDiffsToRoot(working, parsed, requireMapRootElements = false)
            working
        }
        else -> throw IllegalStateException(
            "Cannot apply nested diff path '${diffs[0].path}' to non-container root (${target?.let { it::class.simpleName } ?: "null"})"
        )
    }
}

private class ListRemovalBucket(
    val list: MutableList<Any?>,
    val indices: LinkedHashSet<Int> = LinkedHashSet()
)

private class ListInsertionBucket(
    val list: MutableList<Any?>,
    val nonNegative: ArrayList<Pair<Int, Any?>> = ArrayList(),
    val negative: ArrayList<Pair<Int, Any?>> = ArrayList()
)

private fun applyParsedDiffsToRoot(
    working: Any,
    parsed: List<Pair<JsonDiff, List<WriteStep>>>,
    requireMapRootElements: Boolean
) {
    val byDepth = parsed.groupBy { it.second.size }

    for (depth in byDepth.keys.sorted()) {
        val group = byDepth.getValue(depth)

        // 1. Resolve and apply REMOVED operations at this depth (O(1) parent-path bucketing)
        val mapRemovals = ArrayList<RemovalTarget.MapEntry>()
        val listRemovals = LinkedHashMap<Any, ListRemovalBucket>()

        for ((diff, steps) in group) {
            if (diff.kind != DiffKind.REMOVED) continue
            when (val target = resolveRemovalTargetWithKey(working, steps)) {
                is RemovalTarget.MapEntry -> mapRemovals += target
                is RemovalTarget.ListItem -> {
                    listRemovals.getOrPut(target.parentKey) { ListRemovalBucket(target.list) }
                        .indices.add(target.index)
                }
                null -> Unit
            }
        }

        for (entry in mapRemovals) {
            entry.map.remove(entry.key)
        }
        for (bucket in listRemovals.values) {
            val list = bucket.list
            bucket.indices.sortedDescending().forEach { idx ->
                if (idx in list.indices) list.removeAt(idx)
            }
        }

        // 2. Resolve and apply INSERTED operations:
        //    non-negative indices in ascending order, then negative indices in caller order (size + 1 + idx)
        val listInsertions = LinkedHashMap<Any, ListInsertionBucket>()
        for ((diff, steps) in group) {
            if (diff.kind != DiffKind.INSERTED) continue
            val resolvedParent = resolveListParentOrThrowWithKey(working, steps, diff.path)
            val bucket = listInsertions.getOrPut(resolvedParent.parentKey) {
                ListInsertionBucket(resolvedParent.list)
            }
            val copiedVal = deepCopyBounded(diff.newValue, MAX_TRAVERSAL_DEPTH)
            if (resolvedParent.rawIndex >= 0) {
                bucket.nonNegative.add(resolvedParent.rawIndex to copiedVal)
            } else {
                bucket.negative.add(resolvedParent.rawIndex to copiedVal)
            }
        }

        for (bucket in listInsertions.values) {
            val list = bucket.list
            if (bucket.nonNegative.isNotEmpty()) {
                bucket.nonNegative.sortBy { it.first }
                for ((idx, value) in bucket.nonNegative) {
                    val slot = resolveInsertIndex(list.size, idx)
                    list.add(slot, value)
                }
            }
            for ((idx, value) in bucket.negative) {
                val slot = resolveInsertIndex(list.size, idx)
                list.add(slot, value)
            }
        }

        // 3. Apply ADDED and CHANGED operations reusing already-parsed steps
        for ((diff, steps) in group) {
            if (diff.kind == DiffKind.ADDED || diff.kind == DiffKind.CHANGED) {
                putAtSteps(
                    root = working,
                    steps = steps,
                    value = deepCopyBounded(diff.newValue, MAX_TRAVERSAL_DEPTH),
                    allowListNullPadding = !(requireMapRootElements && steps.size == 1)
                )
            }
        }
    }
}

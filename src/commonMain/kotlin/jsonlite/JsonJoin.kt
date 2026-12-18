package jsonlite

// -----------------------------------------------------------------------------
// Fluent lazy joins on Sequence<JMap> (zero-copy JoinedRowView overlays)
// -----------------------------------------------------------------------------

/**
 * Lazily performs an INNER JOIN between this sequence and [right], attaching each matched
 * right object under [asKey] using a zero-copy overlay view.
 *
 * - Rows whose left key is `null` or unmatched are dropped (`NULL != NULL`).
 * - Multiple matches expand into one row per match (standard SQL join semantics).
 * - Numeric keys match by mathematical value (`1 == 1L == 1.0 == JsonNumber("1.00")`).
 * - The right-side O(M) hash index is built on demand only when at least one left row is pulled.
 *
 * @throws IllegalArgumentException if [asKey] is empty or collides with an existing field in any left row.
 */
fun Sequence<JMap>.innerJoin(
    right: Sequence<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): Sequence<JMap> = joinSequence(this, right, JoinType.INNER, onLeft, onRight, asKey)

/** Lazily performs an INNER JOIN against an [Iterable] of JSON objects. */
fun Sequence<JMap>.innerJoin(
    right: Iterable<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): Sequence<JMap> = joinSequence(
    this,
    right.asSequence(),
    JoinType.INNER,
    onLeft,
    onRight,
    asKey,
    rightSizeHint = (right as? Collection<*>)?.size ?: -1
)

/** Path-based shorthand for lazy [innerJoin] matching `left.pick(leftPath)` to `right.pick(rightPath)`. */
fun Sequence<JMap>.innerJoin(
    right: Sequence<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): Sequence<JMap> = joinSequence(
    this,
    right,
    JoinType.INNER,
    compileJoinPathExtractor(leftPath),
    compileJoinPathExtractor(rightPath),
    asKey
)

/** Path-based shorthand for lazy [innerJoin] against an [Iterable] of JSON objects. */
fun Sequence<JMap>.innerJoin(
    right: Iterable<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): Sequence<JMap> = joinSequence(
    this,
    right.asSequence(),
    JoinType.INNER,
    compileJoinPathExtractor(leftPath),
    compileJoinPathExtractor(rightPath),
    asKey,
    rightSizeHint = (right as? Collection<*>)?.size ?: -1
)

/**
 * Lazily performs a LEFT JOIN between this sequence and [right], attaching each matched
 * right object under [asKey] (or `null` when no match exists) using a zero-copy overlay view.
 *
 * @throws IllegalArgumentException if [asKey] is empty or collides with an existing field in any left row.
 */
fun Sequence<JMap>.leftJoin(
    right: Sequence<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): Sequence<JMap> = joinSequence(this, right, JoinType.LEFT, onLeft, onRight, asKey)

/** Lazily performs a LEFT JOIN against an [Iterable] of JSON objects. */
fun Sequence<JMap>.leftJoin(
    right: Iterable<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): Sequence<JMap> = joinSequence(
    this,
    right.asSequence(),
    JoinType.LEFT,
    onLeft,
    onRight,
    asKey,
    rightSizeHint = (right as? Collection<*>)?.size ?: -1
)

/** Path-based shorthand for lazy [leftJoin] matching `left.pick(leftPath)` to `right.pick(rightPath)`. */
fun Sequence<JMap>.leftJoin(
    right: Sequence<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): Sequence<JMap> = joinSequence(
    this,
    right,
    JoinType.LEFT,
    compileJoinPathExtractor(leftPath),
    compileJoinPathExtractor(rightPath),
    asKey
)

/** Path-based shorthand for lazy [leftJoin] against an [Iterable] of JSON objects. */
fun Sequence<JMap>.leftJoin(
    right: Iterable<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): Sequence<JMap> = joinSequence(
    this,
    right.asSequence(),
    JoinType.LEFT,
    compileJoinPathExtractor(leftPath),
    compileJoinPathExtractor(rightPath),
    asKey,
    rightSizeHint = (right as? Collection<*>)?.size ?: -1
)

// -----------------------------------------------------------------------------
// Eager isolated joins on Iterable<JMap> (returning deep-copied List<JMMap>)
// -----------------------------------------------------------------------------

/**
 * Performs an INNER JOIN between this collection and [right], returning deeply copied [JMMap]
 * rows so mutating results never aliases source documents.
 *
 * @throws IllegalArgumentException if [asKey] is empty or collides with an existing field in any left row.
 */
fun Iterable<JMap>.innerJoin(
    right: Iterable<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): List<JMMap> = asSequence().innerJoin(right, onLeft, onRight, asKey).map { it.deepCopy() }.toList()

/** Performs an INNER JOIN against a lazy [Sequence] of JSON objects, returning isolated [JMMap]s. */
fun Iterable<JMap>.innerJoin(
    right: Sequence<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): List<JMMap> = asSequence().innerJoin(right, onLeft, onRight, asKey).map { it.deepCopy() }.toList()

/** Path-based shorthand for [innerJoin] returning isolated [JMMap]s. */
fun Iterable<JMap>.innerJoin(
    right: Iterable<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): List<JMMap> = asSequence().innerJoin(right, leftPath, rightPath, asKey).map { it.deepCopy() }.toList()

/** Path-based shorthand for [innerJoin] against a [Sequence], returning isolated [JMMap]s. */
fun Iterable<JMap>.innerJoin(
    right: Sequence<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): List<JMMap> = asSequence().innerJoin(right, leftPath, rightPath, asKey).map { it.deepCopy() }.toList()

/**
 * Performs a LEFT JOIN between this collection and [right], returning deeply copied [JMMap]
 * rows with each match (or `null`) attached under [asKey].
 *
 * @throws IllegalArgumentException if [asKey] is empty or collides with an existing field in any left row.
 */
fun Iterable<JMap>.leftJoin(
    right: Iterable<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): List<JMMap> = asSequence().leftJoin(right, onLeft, onRight, asKey).map { it.deepCopy() }.toList()

/** Performs a LEFT JOIN against a lazy [Sequence] of JSON objects, returning isolated [JMMap]s. */
fun Iterable<JMap>.leftJoin(
    right: Sequence<JMap>,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String
): List<JMMap> = asSequence().leftJoin(right, onLeft, onRight, asKey).map { it.deepCopy() }.toList()

/** Path-based shorthand for [leftJoin] returning isolated [JMMap]s. */
fun Iterable<JMap>.leftJoin(
    right: Iterable<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): List<JMMap> = asSequence().leftJoin(right, leftPath, rightPath, asKey).map { it.deepCopy() }.toList()

/** Path-based shorthand for [leftJoin] against a [Sequence], returning isolated [JMMap]s. */
fun Iterable<JMap>.leftJoin(
    right: Sequence<JMap>,
    leftPath: String,
    rightPath: String,
    asKey: String
): List<JMMap> = asSequence().leftJoin(right, leftPath, rightPath, asKey).map { it.deepCopy() }.toList()

// -----------------------------------------------------------------------------
// Internal Lazy Hash-Join Engine & Zero-Copy Overlay View
// -----------------------------------------------------------------------------

private enum class JoinType { INNER, LEFT }

/** Wraps multi-row buckets in the join hash index so 1-to-1 keys store [JMap] directly with zero list overhead. */
private class JoinBucket(val rows: ArrayList<JMap>)

private fun compileJoinPathExtractor(path: String): JsonScope.(JMap) -> Any? {
    if (isSimpleKey(path)) return { it[path] }
    val steps = parseReadPath(path) ?: return { null }
    return { evalSteps(it, steps) }
}

/**
 * Power-of-two linear-probing primitive hash table mapping any `Long` key (including `0L` and
 * `Long.MIN_VALUE`) to a single [JMap] or [JoinBucket], using `null` in [values] as the empty sentinel.
 */
private class LongObjHashMap(expectedSize: Int) {
    private var keys: LongArray
    private var values: Array<Any?>
    private var mask: Int
    private var size: Int = 0
    private var threshold: Int

    init {
        val cap = tableSizeFor(expectedSize)
        keys = LongArray(cap)
        values = arrayOfNulls(cap)
        mask = cap - 1
        threshold = cap - (cap ushr 2)
    }

    fun get(key: Long): Any? {
        val ks = keys
        val vs = values
        val m = mask
        var slot = mixLong(key) and m
        while (true) {
            val v = vs[slot] ?: return null
            if (ks[slot] == key) return v
            slot = (slot + 1) and m
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun putRow(key: Long, row: JMap) {
        val ks = keys
        val vs = values
        val m = mask
        var slot = mixLong(key) and m
        while (true) {
            val existing = vs[slot]
            if (existing == null) {
                ks[slot] = key
                vs[slot] = row
                if (++size >= threshold) rehash()
                return
            }
            if (ks[slot] == key) {
                if (existing is JoinBucket) {
                    existing.rows.add(row)
                } else {
                    val bucket = ArrayList<JMap>(2)
                    bucket.add(existing as JMap)
                    bucket.add(row)
                    vs[slot] = JoinBucket(bucket)
                }
                return
            }
            slot = (slot + 1) and m
        }
    }

    private fun rehash() {
        val oldKeys = keys
        val oldValues = values
        val newCap = oldKeys.size shl 1
        val newKeys = LongArray(newCap)
        val newValues = arrayOfNulls<Any>(newCap)
        val newMask = newCap - 1
        for (i in oldKeys.indices) {
            val v = oldValues[i]
            if (v != null) {
                val k = oldKeys[i]
                var slot = mixLong(k) and newMask
                while (newValues[slot] != null) {
                    slot = (slot + 1) and newMask
                }
                newKeys[slot] = k
                newValues[slot] = v
            }
        }
        keys = newKeys
        values = newValues
        mask = newMask
        threshold = newCap - (newCap ushr 2)
    }

    companion object {
        private fun mixLong(key: Long): Int {
            val h = (key xor (key ushr 32)).toInt()
            return (h xor (h ushr 16)) * -1640531527
        }

        private fun tableSizeFor(expectedSize: Int): Int {
            if (expectedSize <= 10) return 16
            val target = if (expectedSize > 536_870_912) 1_073_741_824 else expectedSize + (expectedSize ushr 1) + 1
            var cap = 16
            while (cap < target) cap = cap shl 1
            return cap
        }
    }
}

private fun joinSequence(
    left: Sequence<JMap>,
    right: Sequence<JMap>,
    type: JoinType,
    onLeft: JsonScope.(JMap) -> Any?,
    onRight: JsonScope.(JMap) -> Any?,
    asKey: String,
    rightSizeHint: Int = -1
): Sequence<JMap> {
    require(asKey.isNotEmpty()) { "Join alias key must not be empty" }
    return Sequence { JoinIterator(left, right, type, onLeft, onRight, asKey, rightSizeHint) }
}

private class JoinIterator(
    private val left: Sequence<JMap>,
    private val right: Sequence<JMap>,
    private val type: JoinType,
    private val onLeft: JsonScope.(JMap) -> Any?,
    private val onRight: JsonScope.(JMap) -> Any?,
    private val asKey: String,
    private val rightSizeHint: Int
) : Iterator<JMap> {
    private var initialized = false
    private var done = false
    private var leftIter: Iterator<JMap>? = null
    private var longIndex: LongObjHashMap? = null
    private var objIndex: HashMap<Any, Any>? = null

    private var currentLeft: JMap? = null
    private var currentBucket: ArrayList<JMap>? = null
    private var bucketIdx = 0
    private var nextRow: JMap? = null

    private fun indexLong(key: Long, row: JMap) {
        val map = longIndex ?: LongObjHashMap(if (rightSizeHint > 0) rightSizeHint else 16).also { longIndex = it }
        map.putRow(key, row)
    }

    @Suppress("UNCHECKED_CAST")
    private fun indexObj(key: Any, row: JMap) {
        val map = objIndex ?: (if (rightSizeHint > 0) {
            HashMap<Any, Any>(mapCapacity(rightSizeHint))
        } else {
            HashMap<Any, Any>()
        }).also { objIndex = it }
        val existing = map[key]
        when (existing) {
            null -> map[key] = row
            is JoinBucket -> existing.rows.add(row)
            else -> {
                val bucket = ArrayList<JMap>(2)
                bucket.add(existing as JMap)
                bucket.add(row)
                map[key] = JoinBucket(bucket)
            }
        }
    }

    private fun indexRow(rawKey: Any, row: JMap) {
        when (rawKey) {
            is Long -> indexLong(rawKey, row)
            // Double/Float MUST precede Int/Short/Byte for Kotlin/JS finite/integral checks.
            is Double -> {
                if (rawKey.isFinite()) {
                    if (rawKey == 0.0) {
                        indexLong(0L, row)
                    } else if (rawKey >= CANON_LONG_MIN_DBL && rawKey < CANON_LONG_MAX_PLUS_ONE_DBL) {
                        val l = rawKey.toLong()
                        if (l.toDouble() == rawKey) indexLong(l, row) else indexObj(rawKey, row)
                    } else {
                        indexObj(rawKey, row)
                    }
                } else {
                    indexObj(canonicalizeKey(rawKey)!!, row)
                }
            }
            is Float -> {
                val d = rawKey.toDouble()
                if (d.isFinite()) {
                    if (d == 0.0) {
                        indexLong(0L, row)
                    } else if (d >= CANON_LONG_MIN_DBL && d < CANON_LONG_MAX_PLUS_ONE_DBL) {
                        val l = d.toLong()
                        if (l.toDouble() == d) indexLong(l, row) else indexObj(d, row)
                    } else {
                        indexObj(d, row)
                    }
                } else {
                    indexObj(canonicalizeKey(rawKey)!!, row)
                }
            }
            is Int -> indexLong(rawKey.toLong(), row)
            is Short -> indexLong(rawKey.toLong(), row)
            is Byte -> indexLong(rawKey.toLong(), row)
            is String -> indexObj(rawKey, row)
            else -> {
                val canon = canonicalizeKey(rawKey) ?: return
                if (canon is Long) indexLong(canon, row) else indexObj(canon, row)
            }
        }
    }

    private fun lookup(rawKey: Any): Any? = when (rawKey) {
        is Long -> longIndex?.get(rawKey)
        // Double/Float MUST precede Int/Short/Byte for Kotlin/JS finite/integral checks.
        is Double -> {
            if (rawKey.isFinite()) {
                if (rawKey == 0.0) {
                    longIndex?.get(0L)
                } else if (rawKey >= CANON_LONG_MIN_DBL && rawKey < CANON_LONG_MAX_PLUS_ONE_DBL) {
                    val l = rawKey.toLong()
                    if (l.toDouble() == rawKey) longIndex?.get(l) else objIndex?.get(rawKey)
                } else {
                    objIndex?.get(rawKey)
                }
            } else {
                objIndex?.get(canonicalizeKey(rawKey)!!)
            }
        }
        is Float -> {
            val d = rawKey.toDouble()
            if (d.isFinite()) {
                if (d == 0.0) {
                    longIndex?.get(0L)
                } else if (d >= CANON_LONG_MIN_DBL && d < CANON_LONG_MAX_PLUS_ONE_DBL) {
                    val l = d.toLong()
                    if (l.toDouble() == d) longIndex?.get(l) else objIndex?.get(d)
                } else {
                    objIndex?.get(d)
                }
            } else {
                objIndex?.get(canonicalizeKey(rawKey)!!)
            }
        }
        is Int -> longIndex?.get(rawKey.toLong())
        is Short -> longIndex?.get(rawKey.toLong())
        is Byte -> longIndex?.get(rawKey.toLong())
        is String -> objIndex?.get(rawKey)
        else -> {
            val canon = canonicalizeKey(rawKey)
            when {
                canon == null -> null
                canon is Long -> longIndex?.get(canon)
                else -> objIndex?.get(canon)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun advance(): Boolean {
        if (done) return false
        if (!initialized) {
            initialized = true
            val lIter = left.iterator()
            if (!lIter.hasNext()) {
                done = true
                return false
            }
            leftIter = lIter
            for (rRow in right) {
                val rawKey = JsonScope.Default.onRight(rRow) ?: continue
                indexRow(rawKey, rRow)
            }
        }

        val bucket = currentBucket
        if (bucket != null) {
            if (bucketIdx < bucket.size) {
                nextRow = JoinedRowView(currentLeft!!, asKey, bucket[bucketIdx++])
                if (bucketIdx >= bucket.size) {
                    currentBucket = null
                    currentLeft = null
                }
                return true
            }
            currentBucket = null
            currentLeft = null
        }

        val lIter = leftIter!!
        while (lIter.hasNext()) {
            val lRow = lIter.next()
            if (lRow.containsKey(asKey)) {
                throw IllegalArgumentException(
                    "Join alias '$asKey' collides with an existing field in the left row"
                )
            }

            val rawKey = JsonScope.Default.onLeft(lRow)
            val matched = if (rawKey != null) lookup(rawKey) else null

            when (matched) {
                null -> if (type == JoinType.LEFT) {
                    nextRow = JoinedRowView(lRow, asKey, null)
                    return true
                }
                is JoinBucket -> {
                    val rows = matched.rows
                    nextRow = JoinedRowView(lRow, asKey, rows[0])
                    if (rows.size > 1) {
                        currentLeft = lRow
                        currentBucket = rows
                        bucketIdx = 1
                    }
                    return true
                }
                else -> {
                    nextRow = JoinedRowView(lRow, asKey, matched as JMap)
                    return true
                }
            }
        }

        done = true
        return false
    }

    override fun hasNext(): Boolean = nextRow != null || advance()

    override fun next(): JMap {
        val row = nextRow ?: if (advance()) nextRow!! else throw NoSuchElementException()
        nextRow = null
        return row
    }
}

/**
 * Lightweight, O(1) read-only [JMap] overlay exposing [base] plus a single joined field
 * `[alias] -> [joined]` without copying [base]'s entries into a new map.
 *
 * Invariant: `!base.containsKey(alias)` (enforced before construction).
 */
internal class JoinedRowView(
    private val base: JMap,
    private val alias: String,
    private val joined: JMap?
) : AbstractMap<String, Any?>() {
    override val size: Int get() = base.size + 1

    override fun containsKey(key: String): Boolean = key == alias || base.containsKey(key)

    override fun get(key: String): Any? = if (key == alias) joined else base[key]

    override val entries: Set<Map.Entry<String, Any?>>
        get() = JoinedEntrySet(base.entries, alias, joined)
}

private class SimpleMapEntry(
    override val key: String,
    override val value: Any?
) : Map.Entry<String, Any?> {
    override fun equals(other: Any?): Boolean =
        other is Map.Entry<*, *> && key == other.key && value == other.value

    override fun hashCode(): Int =
        key.hashCode() xor (value?.hashCode() ?: 0)

    override fun toString(): String = "$key=$value"
}

private class JoinedEntrySet(
    private val baseEntries: Set<Map.Entry<String, Any?>>,
    private val alias: String,
    private val joined: JMap?
) : AbstractSet<Map.Entry<String, Any?>>() {
    override val size: Int get() = baseEntries.size + 1

    override fun contains(element: Map.Entry<String, Any?>): Boolean =
        if (element.key == alias) element.value == joined else baseEntries.contains(element)

    override fun iterator(): Iterator<Map.Entry<String, Any?>> =
        object : Iterator<Map.Entry<String, Any?>> {
            private val baseIter = baseEntries.iterator()
            private var emittedJoined = false

            override fun hasNext(): Boolean = baseIter.hasNext() || !emittedJoined

            override fun next(): Map.Entry<String, Any?> = when {
                baseIter.hasNext() -> baseIter.next()
                !emittedJoined -> {
                    emittedJoined = true
                    SimpleMapEntry(alias, joined)
                }
                else -> throw NoSuchElementException()
            }
        }
}

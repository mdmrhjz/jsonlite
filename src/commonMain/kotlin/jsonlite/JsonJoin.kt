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

@Suppress("UNCHECKED_CAST")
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

    return sequence {
        val leftIter = left.iterator()
        if (!leftIter.hasNext()) return@sequence

        // Build O(M) hash index on demand; 1-to-1 keys store JMap directly (zero ArrayList per unique key)
        val rightIndex = if (rightSizeHint > 0) {
            HashMap<Any, Any>(mapCapacity(rightSizeHint))
        } else {
            HashMap<Any, Any>()
        }

        for (rRow in right) {
            val rawKey = JsonScope.Default.onRight(rRow) ?: continue
            val key = canonicalizeKey(rawKey) ?: continue
            val existing = rightIndex[key]
            when (existing) {
                null -> rightIndex[key] = rRow
                is JoinBucket -> existing.rows.add(rRow)
                else -> {
                    val bucket = ArrayList<JMap>(2)
                    bucket.add(existing as JMap)
                    bucket.add(rRow)
                    rightIndex[key] = JoinBucket(bucket)
                }
            }
        }

        while (leftIter.hasNext()) {
            val lRow = leftIter.next()
            if (lRow.containsKey(asKey)) {
                throw IllegalArgumentException(
                    "Join alias '$asKey' collides with an existing field in the left row"
                )
            }

            val rawKey = JsonScope.Default.onLeft(lRow)
            val matched = if (rawKey != null) {
                canonicalizeKey(rawKey)?.let { rightIndex[it] }
            } else {
                null
            }

            when (matched) {
                null -> if (type == JoinType.LEFT) yield(JoinedRowView(lRow, asKey, null))
                is JoinBucket -> {
                    for (match in matched.rows) {
                        yield(JoinedRowView(lRow, asKey, match))
                    }
                }
                else -> yield(JoinedRowView(lRow, asKey, matched as JMap))
            }
        }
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

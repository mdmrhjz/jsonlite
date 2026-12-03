package jsonlite

/**
 * Composable boolean filter DSL shared by [QueryBuilder] and [GroupQueryBuilder].
 *
 * Implements [JsonScope] so untyped `Any?` accessors (`pick`, `str`, `int`, etc.) are
 * available automatically inside every `where`, `anyOf`, and `allOf` block.
 * Multiple calls inside the same scope combine with logical AND.
 */
open class FilterScope : JsonScope {
    private val predicates = ArrayList<(JMap) -> Boolean>()

    /** Adds a condition. Multiple calls inside the same scope are combined with logical AND. */
    fun where(predicate: (JMap) -> Boolean) {
        predicates += predicate
    }

    /** Matches if AT LEAST ONE condition inside [block] is true (logical OR). */
    fun anyOf(block: FilterScope.() -> Unit) {
        val group = FilterScope().apply(block).predicates
        if (group.isNotEmpty()) {
            predicates += { item -> group.any { pred -> pred(item) } }
        }
    }

    /** Matches if ALL conditions inside [block] are true (logical AND, useful inside [anyOf]). */
    fun allOf(block: FilterScope.() -> Unit) {
        val group = FilterScope().apply(block).predicates
        if (group.isNotEmpty()) {
            predicates += { item -> group.all { pred -> pred(item) } }
        }
    }

    /** Lazily filters [source] in a single streaming pass with zero intermediate list allocations. */
    internal fun applyFiltersSequence(source: Sequence<JMap>): Sequence<JMap> {
        if (predicates.isEmpty()) return source
        val active = predicates.toList()
        return source.filter { item -> active.all { pred -> pred(item) } }
    }
}

private enum class JoinType { INNER, LEFT }

private data class JoinSpec(
    val type: JoinType,
    val rightSource: () -> Sequence<JMap>,
    val leftKey: (JMap) -> Any?,
    val rightKey: (JMap) -> Any?,
    val alias: String
)

/**
 * Relational base scope for [QueryBuilder] and [GroupQueryBuilder], combining lazy streaming
 * hash joins ([innerJoin], [leftJoin]) with composable boolean filtering ([where], [anyOf], [allOf])
 * and [JsonScope].
 *
 * - Joins execute lazily row-by-row using zero-copy [JoinedRowView] overlays instead of copying
 *   every left row into a new `LinkedHashMap`.
 * - Joins run before [where] filters so predicates can filter on joined fields or perform
 *   anti-joins (e.g., `where { it.pick("profile") == null }` after a [leftJoin]).
 * - Numeric join keys are matched by mathematical value (`1 == 1L == 1.0 == JsonNumber("1.00")`).
 * - A join alias that collides with an existing field in any left row throws [IllegalArgumentException].
 */
open class RelationalScope : FilterScope() {
    private val joins = ArrayList<JoinSpec>()

    /**
     * Performs an INNER JOIN against [rightList], attaching each matched right object under [asKey].
     *
     * Rows without a match in [rightList] are dropped. If multiple right rows share a key,
     * the left row expands into one output row per match (standard SQL join semantics).
     */
    fun innerJoin(
        rightList: List<*>,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = addJoin(JoinType.INNER, { rightList.asSequence().filterIsInstance<JMap>() }, onLeft, onRight, asKey)

    /**
     * Performs a LEFT JOIN against [rightList], attaching each matched right object under [asKey]
     * (or `null` when no match exists).
     */
    fun leftJoin(
        rightList: List<*>,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = addJoin(JoinType.LEFT, { rightList.asSequence().filterIsInstance<JMap>() }, onLeft, onRight, asKey)

    /** Performs an INNER JOIN against a lazy [JsonStream] without eager materialization. */
    fun innerJoin(
        rightStream: JsonStream,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = addJoin(JoinType.INNER, { rightStream.openSequence(isolate = false) }, onLeft, onRight, asKey)

    /** Performs a LEFT JOIN against a lazy [JsonStream] without eager materialization. */
    fun leftJoin(
        rightStream: JsonStream,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = addJoin(JoinType.LEFT, { rightStream.openSequence(isolate = false) }, onLeft, onRight, asKey)

    /** Convenience overload: INNER JOIN against a JSON object list located at [rightPath] in [doc]. */
    fun innerJoin(
        doc: Any?,
        rightPath: String,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = addJoin(JoinType.INNER, { evalObjSequence(doc, rightPath) }, onLeft, onRight, asKey)

    /** Convenience overload: LEFT JOIN against a JSON object list located at [rightPath] in [doc]. */
    fun leftJoin(
        doc: Any?,
        rightPath: String,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = addJoin(JoinType.LEFT, { evalObjSequence(doc, rightPath) }, onLeft, onRight, asKey)

    private fun addJoin(
        type: JoinType,
        rightSource: () -> Sequence<JMap>,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) {
        require(asKey.isNotEmpty()) { "Join alias key must not be empty" }
        require(joins.none { it.alias == asKey }) {
            "Join alias '$asKey' is already used by an earlier join"
        }
        joins += JoinSpec(type, rightSource, onLeft, onRight, asKey)
    }

    /**
     * Streams joined rows lazily using zero-copy [JoinedRowView] overlays.
     *
     * Right-side hash indexes are built on demand only when at least one left row is pulled.
     */
    internal fun applyJoinsSequence(initialRows: Sequence<JMap>): Sequence<JMap> {
        if (joins.isEmpty()) return initialRows

        val activeJoins = joins.toList()
        var current = initialRows
        for (spec in activeJoins) {
            val upstream = current
            current = sequence {
                val leftIter = upstream.iterator()
                if (!leftIter.hasNext()) return@sequence

                // Build O(M) hash index on demand using canonical keys
                val rightIndex = LinkedHashMap<Any, MutableList<JMap>>()
                for (rRow in spec.rightSource()) {
                    val rawKey = spec.rightKey(rRow) ?: continue
                    val key = canonicalizeKey(rawKey) ?: continue
                    rightIndex.getOrPut(key) { ArrayList() }.add(rRow)
                }

                while (leftIter.hasNext()) {
                    val lRow = leftIter.next()
                    if (lRow.containsKey(spec.alias)) {
                        throw IllegalArgumentException(
                            "Join alias '${spec.alias}' collides with an existing field in the left row"
                        )
                    }

                    val rawKey = spec.leftKey(lRow)
                    val matches = if (rawKey != null) {
                        canonicalizeKey(rawKey)?.let { rightIndex[it] }
                    } else {
                        null
                    }

                    if (!matches.isNullOrEmpty()) {
                        for (match in matches) {
                            yield(JoinedRowView(lRow, spec.alias, match))
                        }
                    } else if (spec.type == JoinType.LEFT) {
                        yield(JoinedRowView(lRow, spec.alias, null))
                    }
                }
            }
        }
        return current
    }
}

// -----------------------------------------------------------------------------
// Zero-Copy Lightweight Joined Row Overlay
// -----------------------------------------------------------------------------

/**
 * Lightweight, O(1) read-only [JMap] overlay that exposes [base] plus a single joined field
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

// -----------------------------------------------------------------------------
// Internal Lazy Distinct & KMP-Safe Nulls-Last Comparator Helpers
// -----------------------------------------------------------------------------

internal fun distinctCanonicalSequence(
    source: Sequence<JMap>,
    selector: (JMap) -> Any?
): Sequence<JMap> = sequence {
    val seen = HashSet<Any?>()
    for (row in source) {
        val canonical = canonicalizeKey(selector(row))
        if (seen.add(canonical)) {
            yield(row)
        }
    }
}

internal fun <E, T : Comparable<T>> ascendingNullsLast(selector: (E) -> T?): Comparator<E> =
    Comparator { a, b ->
        val va = selector(a)
        val vb = selector(b)
        when {
            va == null && vb == null -> 0
            va == null -> 1
            vb == null -> -1
            else -> va.compareTo(vb)
        }
    }

internal fun <E, T : Comparable<T>> descendingNullsLast(selector: (E) -> T?): Comparator<E> =
    Comparator { a, b ->
        val va = selector(a)
        val vb = selector(b)
        when {
            va == null && vb == null -> 0
            va == null -> 1
            vb == null -> -1
            else -> vb.compareTo(va)
        }
    }

internal fun <E> Comparator<E>?.chainWith(next: Comparator<E>): Comparator<E> =
    if (this == null) {
        next
    } else {
        Comparator { a, b ->
            val primary = this.compare(a, b)
            if (primary != 0) primary else next.compare(a, b)
        }
    }

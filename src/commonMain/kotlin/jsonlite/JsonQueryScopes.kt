package jsonlite

/**
 * Composable boolean filter DSL shared by [QueryBuilder] and [GroupQueryBuilder].
 *
 * Multiple calls to [where], [anyOf], and [allOf] inside the same scope combine with logical AND.
 */
open class FilterScope {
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

    internal fun applyFilters(source: List<JMap>): List<JMap> =
        if (predicates.isEmpty()) source
        else source.filter { item -> predicates.all { pred -> pred(item) } }
}

private enum class JoinType { INNER, LEFT }

private data class JoinSpec(
    val type: JoinType,
    val rightRows: List<JMap>,
    val leftKey: (JMap) -> Any?,
    val rightKey: (JMap) -> Any?,
    val alias: String
)

/**
 * Relational base scope for [QueryBuilder] and [GroupQueryBuilder], combining hash joins
 * ([innerJoin], [leftJoin]) with composable boolean filtering ([where], [anyOf], [allOf]).
 *
 * - Joins execute before [where] filters so predicates can filter on joined fields or perform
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
    ) {
        require(asKey.isNotEmpty()) { "Join alias key must not be empty" }
        joins += JoinSpec(
            type = JoinType.INNER,
            rightRows = rightList.filterIsInstance<JMap>(),
            leftKey = onLeft,
            rightKey = onRight,
            alias = asKey
        )
    }

    /**
     * Performs a LEFT JOIN against [rightList], attaching each matched right object under [asKey]
     * (or `null` when no match exists).
     */
    fun leftJoin(
        rightList: List<*>,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) {
        require(asKey.isNotEmpty()) { "Join alias key must not be empty" }
        joins += JoinSpec(
            type = JoinType.LEFT,
            rightRows = rightList.filterIsInstance<JMap>(),
            leftKey = onLeft,
            rightKey = onRight,
            alias = asKey
        )
    }

    /** Convenience overload: INNER JOIN against a JSON object list located at [rightPath] in [doc]. */
    fun innerJoin(
        doc: Any?,
        rightPath: String,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = innerJoin(evalObjs(doc, rightPath), onLeft, onRight, asKey)

    /** Convenience overload: LEFT JOIN against a JSON object list located at [rightPath] in [doc]. */
    fun leftJoin(
        doc: Any?,
        rightPath: String,
        onLeft: (JMap) -> Any?,
        onRight: (JMap) -> Any?,
        asKey: String
    ) = leftJoin(evalObjs(doc, rightPath), onLeft, onRight, asKey)

    internal fun applyJoins(initialRows: List<JMap>): List<JMap> {
        if (joins.isEmpty()) return initialRows

        var current = initialRows
        for (spec in joins) {
            // Index right side in O(M) using canonical keys so numeric values match across types
            val rightIndex = LinkedHashMap<Any, MutableList<JMap>>()
            for (rRow in spec.rightRows) {
                val rawKey = spec.rightKey(rRow) ?: continue
                val key = canonicalizeKey(rawKey) ?: continue
                rightIndex.getOrPut(key) { ArrayList() }.add(rRow)
            }

            val next = ArrayList<JMap>()
            for (lRow in current) {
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
                        val combined: JMMap = LinkedHashMap(lRow.size + 1)
                        combined.putAll(lRow)
                        combined[spec.alias] = match
                        next += combined
                    }
                } else if (spec.type == JoinType.LEFT) {
                    val combined: JMMap = LinkedHashMap(lRow.size + 1)
                    combined.putAll(lRow)
                    combined[spec.alias] = null
                    next += combined
                }
            }
            current = next
        }
        return current
    }
}

// -----------------------------------------------------------------------------
// Internal KMP-safe Nulls-Last Comparator Helpers
// -----------------------------------------------------------------------------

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

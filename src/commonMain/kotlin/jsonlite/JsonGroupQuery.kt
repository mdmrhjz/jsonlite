package jsonlite

/**
 * Opens a lazy, fused [JsonStream] grouping and aggregating JSON objects at [path] in this map.
 */
fun <K> Map<*, *>.groupStream(
    path: String,
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): JsonStream = GroupQueryBuilder({ evalObjSequence(this, path) }, keySelector).apply(block).buildStream()

/** Opens a lazy, fused [JsonStream] grouping and aggregating JSON objects at [path] in this list. */
fun <K> List<*>.groupStream(
    path: String,
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): JsonStream = GroupQueryBuilder({ evalObjSequence(this, path) }, keySelector).apply(block).buildStream()

/** Opens a lazy, fused [JsonStream] grouping and aggregating JSON objects in this root-level list. */
fun <K> List<*>.groupStream(
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): JsonStream = GroupQueryBuilder({ this.asSequence().filterIsInstance<JMap>() }, keySelector).apply(block).buildStream()

/**
 * Groups and aggregates a list of JSON objects at [path] within this map by [keySelector],
 * supporting joins (`innerJoin`, `leftJoin`), pre-group filtering (`where`, `anyOf`, `allOf`),
 * post-group filtering (`having`), sorting, pagination, and group-level projections.
 *
 * For untyped `Any?` receivers, use [withJson]. For lazy evaluation, use [groupStream].
 */
fun <K> Map<*, *>.groupBy(
    path: String,
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): List<JMMap> = groupStream(path, keySelector, block).toList()

/** Groups and aggregates a list of JSON objects located at [path] within this list. */
fun <K> List<*>.groupBy(
    path: String,
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): List<JMMap> = groupStream(path, keySelector, block).toList()

/**
 * Groups and aggregates a root-level list of JSON objects (e.g., from [parseJsonAny]).
 *
 * Named `groupQuery` on `List<*>` to avoid overload collisions with Kotlin stdlib's
 * two-argument `Iterable.groupBy(keySelector, valueTransform)`.
 */
fun <K> List<*>.groupQuery(
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): List<JMMap> = groupStream(keySelector, block).toList()

/**
 * Represents a single grouped bucket with its group [key] and matching [rows].
 */
data class QueryGroup<K>(val key: K, val rows: List<JMap>) {
    /** Number of rows in this group. */
    val count: Int get() = rows.size

    /**
     * Sums integer values extracted by [selector] (missing/null values count as `0`).
     *
     * @throws ArithmeticException if the running sum overflows `Int.MIN_VALUE..Int.MAX_VALUE`.
     */
    fun sumInt(selector: (JMap) -> Int?): Int {
        var total = 0L
        for (row in rows) {
            total += (selector(row) ?: 0).toLong()
            if (total < Int.MIN_VALUE || total > Int.MAX_VALUE) {
                throw ArithmeticException("Int overflow in sumInt")
            }
        }
        return total.toInt()
    }

    /**
     * Sums long values extracted by [selector] (missing/null values count as `0L`).
     *
     * @throws ArithmeticException if the running sum overflows `Long.MIN_VALUE..Long.MAX_VALUE`.
     */
    fun sumLong(selector: (JMap) -> Long?): Long {
        var total = 0L
        for (row in rows) {
            val v = selector(row) ?: 0L
            val sum = total + v
            // Standard two's-complement overflow test (same semantics as Math.addExact)
            if (((total xor sum) and (v xor sum)) < 0L) {
                throw ArithmeticException("Long overflow in sumLong")
            }
            total = sum
        }
        return total
    }

    /** Sums double values extracted by [selector] (missing/null values count as `0.0`). */
    fun sumDouble(selector: (JMap) -> Double?): Double =
        rows.sumOf { selector(it) ?: 0.0 }

    /** Losslessly sums [JsonNumber] or numeric values at [path] as a [JsonNumber]. */
    fun sumExact(path: String): JsonNumber = sumExact { it.num(path) }

    /** Losslessly sums [JsonNumber] values extracted by [selector] as a [JsonNumber]. */
    fun sumExact(selector: (JMap) -> JsonNumber?): JsonNumber {
        var total = JsonNumber.ZERO
        for (row in rows) {
            val num = selector(row)
            if (num != null) total += num
        }
        return total
    }

    /** Computes the average of numeric values extracted by [selector], or `null` if none exist. */
    fun avgOf(selector: (JMap) -> Number?): Double? {
        var sum = 0.0
        var count = 0
        for (row in rows) {
            val n = selector(row)
            if (n != null) {
                sum += n.toDouble()
                count++
            }
        }
        return if (count == 0) null else sum / count
    }

    /** Returns the minimum comparable value extracted by [selector], or `null` if none exist. */
    fun <T : Comparable<T>> minOf(selector: (JMap) -> T?): T? {
        var best: T? = null
        for (row in rows) {
            val v = selector(row) ?: continue
            if (best == null || v < best) best = v
        }
        return best
    }

    /** Returns the maximum comparable value extracted by [selector], or `null` if none exist. */
    fun <T : Comparable<T>> maxOf(selector: (JMap) -> T?): T? {
        var best: T? = null
        for (row in rows) {
            val v = selector(row) ?: continue
            if (best == null || v > best) best = v
        }
        return best
    }

    /** Collects non-null values from each row using [selector]. */
    fun <T> collect(selector: (JMap) -> T?): List<T> =
        rows.mapNotNull(selector)
}

/**
 * Group-level aggregation builder implementing [JsonScope] and executed lazily in SQL-like order:
 * `joins -> where/anyOf/allOf -> distinctBy -> groupBy -> having -> orderBy -> offset -> limit -> select`.
 *
 * Rows stream straight from joins/filters/distinct into group buckets with zero intermediate
 * row lists, and dropped groups are never projected or deep-copied.
 */
class GroupQueryBuilder<K> internal constructor(
    private val sourceFactory: () -> Sequence<JMap>,
    private val keySelector: (JMap) -> K
) : RelationalScope() {
    /** Creates a [GroupQueryBuilder] over an existing list of JSON objects. */
    constructor(source: List<JMap>, keySelector: (JMap) -> K) : this({ source.asSequence() }, keySelector)

    private var distinctRowSelector: ((JMap) -> Any?)? = null
    private val havingPredicates = ArrayList<(QueryGroup<K>) -> Boolean>()
    private var comparator: Comparator<QueryGroup<K>>? = null
    private var skipCount: Int = 0
    private var takeCount: Int? = null
    private var projection: (GroupProjectionScope<K>.() -> Unit)? = null

    /** Deduplicates input rows by [selector] before grouping. */
    fun distinctBy(selector: (JMap) -> Any?) {
        distinctRowSelector = selector
    }

    /** Filters grouped buckets after aggregation (equivalent to SQL `HAVING`). */
    fun having(predicate: (QueryGroup<K>) -> Boolean) {
        havingPredicates += predicate
    }

    /** Sorts grouped buckets in ascending order by [selector] (`null` values sort last). */
    fun <T : Comparable<T>> orderBy(selector: (QueryGroup<K>) -> T?) {
        comparator = comparator.chainWith(ascendingNullsLast(selector))
    }

    /** Sorts grouped buckets in descending order by [selector] (`null` values sort last). */
    fun <T : Comparable<T>> orderByDesc(selector: (QueryGroup<K>) -> T?) {
        comparator = comparator.chainWith(descendingNullsLast(selector))
    }

    /** Skips the first [count] groups after sorting. */
    fun offset(count: Int) {
        require(count >= 0) { "offset must be non-negative: $count" }
        skipCount = count
    }

    /** Caps the returned groups to [count]. */
    fun limit(count: Int) {
        require(count >= 0) { "limit must be non-negative: $count" }
        takeCount = count
    }

    /** Defines the output shape for each aggregated group bucket. */
    fun select(block: GroupProjectionScope<K>.() -> Unit) {
        projection = block
    }

    /** Compiles this group query into a fused, lazy [JsonStream]. */
    internal fun buildStream(): JsonStream {
        val dist = distinctRowSelector
        val having = havingPredicates.toList()
        val comp = comparator
        val skip = skipCount
        val take = takeCount
        val proj = projection

        fun groupSequence(): Sequence<QueryGroup<K>> = sequence {
            var rows = applyJoinsSequence(sourceFactory())
            rows = applyFiltersSequence(rows)
            if (dist != null) {
                rows = distinctCanonicalSequence(rows, dist)
            }

            // Stream rows straight into canonical group buckets (no intermediate row lists)
            val buckets = LinkedHashMap<Any?, Pair<K, ArrayList<JMap>>>()
            for (row in rows) {
                val rawKey = keySelector(row)
                val canonical = canonicalizeKey(rawKey)
                val bucket = buckets.getOrPut(canonical) { rawKey to ArrayList() }
                bucket.second += row
            }

            var groups: Sequence<QueryGroup<K>> = buckets.values.asSequence()
                .map { (k, items) -> QueryGroup(k, items) }

            if (having.isNotEmpty()) {
                groups = groups.filter { grp -> having.all { pred -> pred(grp) } }
            }

            if (comp != null) {
                val sorted = ArrayList<QueryGroup<K>>()
                for (grp in groups) sorted += grp
                sorted.sortWith(comp)
                groups = sorted.asSequence()
            }

            if (skip > 0) groups = groups.drop(skip)
            if (take != null) groups = groups.take(take)

            yieldAll(groups)
        }

        return JsonStream(
            rawFactory = {
                val gs = groupSequence()
                if (proj == null) {
                    gs.map { grp ->
                        val map: JMMap = LinkedHashMap(3)
                        map["key"] = grp.key
                        map["count"] = grp.count
                        map["items"] = grp.rows
                        map
                    }
                } else {
                    gs.map { grp -> GroupProjectionScope(grp, isolate = false).apply(proj).build() }
                }
            },
            isolatedFactory = {
                val gs = groupSequence()
                if (proj == null) {
                    gs.map { grp ->
                        shape {
                            "key" to grp.key.deepCopy()
                            "count" to grp.count
                            "items" to grp.rows.map { it.deepCopy() }
                        }
                    }
                } else {
                    gs.map { grp -> GroupProjectionScope(grp, isolate = true).apply(proj).build() }
                }
            }
        )
    }

    internal fun execute(): List<JMMap> = buildStream().toList()
}

/**
 * Projection scope for shaping each aggregated [QueryGroup] in [GroupQueryBuilder.select].
 *
 * Implements [JsonScope] so untyped `Any?` accessors work directly inside `select { ... }`.
 */
class GroupProjectionScope<K> internal constructor(
    val group: QueryGroup<K>,
    private val isolate: Boolean
) : JsonScope {
    /** Creates an isolating [GroupProjectionScope] for [group]. */
    constructor(group: QueryGroup<K>) : this(group, isolate = true)

    private val out: JMMap = LinkedHashMap()

    private fun prepare(value: Any?): Any? = when (value) {
        is JsonStream -> if (isolate) value.toList() else value.openSequence(isolate = false).toList()
        else -> if (isolate) value.deepCopy() else value
    }

    /** Assigns a group key, aggregate metric, or computed [value] to this destination path. */
    infix fun String.to(value: Any?) {
        out.putAt(this, prepare(value))
    }

    /** Conditionally includes a field only if [value] is non-null. */
    infix fun String.toIfNotNull(value: Any?) {
        if (value != null) out.putAt(this, prepare(value))
    }

    internal fun build(): JMMap = out
}

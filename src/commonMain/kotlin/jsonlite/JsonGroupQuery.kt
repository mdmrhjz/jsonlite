package jsonlite

/**
 * Groups and aggregates a list of JSON objects at [path] within this map by [keySelector],
 * supporting joins (`innerJoin`, `leftJoin`), pre-group filtering (`where`, `anyOf`, `allOf`),
 * post-group filtering (`having`), sorting, pagination, and group-level projections.
 *
 * For untyped `Any?` receivers, use [withJson].
 */
fun <K> Map<*, *>.groupBy(
    path: String,
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): List<JMMap> = GroupQueryBuilder(objs(path), keySelector).apply(block).execute()

/** Groups and aggregates a list of JSON objects located at [path] within this list. */
fun <K> List<*>.groupBy(
    path: String,
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): List<JMMap> = GroupQueryBuilder(objs(path), keySelector).apply(block).execute()

/**
 * Groups and aggregates a root-level list of JSON objects (e.g., from [parseJsonAny]).
 *
 * Named `groupQuery` on `List<*>` to avoid overload collisions with Kotlin stdlib's
 * two-argument `Iterable.groupBy(keySelector, valueTransform)`.
 */
fun <K> List<*>.groupQuery(
    keySelector: (JMap) -> K,
    block: GroupQueryBuilder<K>.() -> Unit
): List<JMMap> = GroupQueryBuilder(filterIsInstance<JMap>(), keySelector).apply(block).execute()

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
        val nums = rows.mapNotNull { selector(it)?.toDouble() }
        return if (nums.isEmpty()) null else nums.average()
    }

    /** Returns the minimum comparable value extracted by [selector], or `null` if none exist. */
    fun <T : Comparable<T>> minOf(selector: (JMap) -> T?): T? =
        rows.mapNotNull(selector).minOrNull()

    /** Returns the maximum comparable value extracted by [selector], or `null` if none exist. */
    fun <T : Comparable<T>> maxOf(selector: (JMap) -> T?): T? =
        rows.mapNotNull(selector).maxOrNull()

    /** Collects non-null values from each row using [selector]. */
    fun <T> collect(selector: (JMap) -> T?): List<T> =
        rows.mapNotNull(selector)
}

/**
 * Group-level aggregation builder executed in SQL-like order:
 * `joins -> where/anyOf/allOf -> distinctBy -> groupBy -> having -> orderBy -> offset -> limit -> select`.
 *
 * Numeric group keys are unified by mathematical value (`1`, `1L`, `1.0`, `JsonNumber("1.00")`),
 * preserving the first-seen key instance in [QueryGroup.key].
 */
class GroupQueryBuilder<K>(
    private val source: List<JMap>,
    private val keySelector: (JMap) -> K
) : RelationalScope() {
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

    internal fun execute(): List<JMMap> {
        var rows = applyJoins(source)
        rows = applyFilters(rows)
        distinctRowSelector?.let { sel -> rows = rows.distinctBy { canonicalizeKey(sel(it)) } }

        // Group using canonical keys so 1, 1L, 1.0, and JsonNumber("1.00") form one group
        val buckets = LinkedHashMap<Any?, Pair<K, MutableList<JMap>>>()
        for (row in rows) {
            val rawKey = keySelector(row)
            val canonical = canonicalizeKey(rawKey)
            val bucket = buckets.getOrPut(canonical) { rawKey to ArrayList() }
            bucket.second += row
        }

        var groups = buckets.values.map { (k, items) -> QueryGroup(k, items) }
        if (havingPredicates.isNotEmpty()) {
            groups = groups.filter { grp -> havingPredicates.all { pred -> pred(grp) } }
        }
        comparator?.let { groups = groups.sortedWith(it) }

        if (skipCount > 0) groups = groups.drop(skipCount)
        takeCount?.let { groups = groups.take(it) }

        val proj = projection ?: return groups.map { grp ->
            shape {
                "key" to grp.key.deepCopy()
                "count" to grp.count
                "items" to grp.rows.map { it.deepCopy() }
            }
        }
        return groups.map { grp ->
            GroupProjectionScope(grp).apply(proj).build()
        }
    }
}

/**
 * Projection scope for shaping each aggregated [QueryGroup] in [GroupQueryBuilder.select].
 */
class GroupProjectionScope<K>(val group: QueryGroup<K>) {
    private val out: JMMap = LinkedHashMap()

    /** Assigns a group key, aggregate metric, or computed [value] to this destination path. */
    infix fun String.to(value: Any?) {
        out.putAt(this, value.deepCopy())
    }

    /** Conditionally includes a field only if [value] is non-null. */
    infix fun String.toIfNotNull(value: Any?) {
        if (value != null) out.putAt(this, value.deepCopy())
    }

    internal fun build(): JMMap = out
}

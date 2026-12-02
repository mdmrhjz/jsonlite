package jsonlite

/**
 * Queries a list of JSON objects at [path] within this map, supporting hash joins (`innerJoin`, `leftJoin`),
 * composable AND/OR filters (`where`, `anyOf`, `allOf`), sorting, deduplication, pagination,
 * and field aliasing/projections.
 *
 * For untyped `Any?` receivers, use [withJson].
 */
fun Map<*, *>.query(path: String, block: QueryBuilder.() -> Unit): List<JMMap> =
    QueryBuilder(objs(path)).apply(block).execute()

/** Queries a list of JSON objects located at [path] within this list. */
fun List<*>.query(path: String, block: QueryBuilder.() -> Unit): List<JMMap> =
    QueryBuilder(objs(path)).apply(block).execute()

/**
 * Queries a root-level list of JSON objects (e.g., from [parseJsonAny]).
 */
fun List<*>.query(block: QueryBuilder.() -> Unit): List<JMMap> =
    QueryBuilder(filterIsInstance<JMap>()).apply(block).execute()

/**
 * Row-level query builder executed in SQL-like order:
 * `joins -> where/anyOf/allOf -> orderBy -> distinctBy -> offset -> limit -> select`.
 */
class QueryBuilder(private val source: List<JMap>) : RelationalScope() {
    private var distinctSelector: ((JMap) -> Any?)? = null
    private var comparator: Comparator<JMap>? = null
    private var skipCount: Int = 0
    private var takeCount: Int? = null
    private var projection: (ProjectionScope.() -> Unit)? = null

    /** Deduplicates matched items by [selector], keeping the first occurrence (after sorting if specified). */
    fun distinctBy(selector: (JMap) -> Any?) {
        distinctSelector = selector
    }

    /** Sorts matched items in ascending order by [selector] (`null` values sort last). */
    fun <T : Comparable<T>> orderBy(selector: (JMap) -> T?) {
        comparator = comparator.chainWith(ascendingNullsLast(selector))
    }

    /** Sorts matched items in descending order by [selector] (`null` values sort last). */
    fun <T : Comparable<T>> orderByDesc(selector: (JMap) -> T?) {
        comparator = comparator.chainWith(descendingNullsLast(selector))
    }

    /** Skips the first [count] items (applied after joins, filtering, sorting, and deduplication). */
    fun offset(count: Int) {
        require(count >= 0) { "offset must be non-negative: $count" }
        skipCount = count
    }

    /** Caps the returned items to [count]. */
    fun limit(count: Int) {
        require(count >= 0) { "limit must be non-negative: $count" }
        takeCount = count
    }

    /** Defines the output shape and field aliases for each matched JSON object. */
    fun select(block: ProjectionScope.() -> Unit) {
        projection = block
    }

    internal fun execute(): List<JMMap> {
        var rows = applyJoins(source)
        rows = applyFilters(rows)
        comparator?.let { rows = rows.sortedWith(it) }
        distinctSelector?.let { sel -> rows = rows.distinctBy { canonicalizeKey(sel(it)) } }
        if (skipCount > 0) rows = rows.drop(skipCount)
        takeCount?.let { rows = rows.take(it) }

        val proj = projection ?: return rows.map { it.deepCopy() }
        return rows.map { item -> ProjectionScope(item).apply(proj).build() }
    }
}

/**
 * Projection scope for shaping each matched row in [QueryBuilder.select].
 *
 * All assigned values are deep-copied so mutating output objects never leaks into source data.
 */
class ProjectionScope(val item: JMap) {
    private val out: JMMap = LinkedHashMap()

    /** Copies the value at [sourcePath] from [item] into this destination path. */
    infix fun String.alias(sourcePath: String) {
        out.putAt(this, item.pick(sourcePath).deepCopy())
    }

    /** Assigns a computed or literal [value] directly to this destination path. */
    infix fun String.to(value: Any?) {
        out.putAt(this, value.deepCopy())
    }

    /** Conditionally includes a field only if [value] is non-null. */
    infix fun String.toIfNotNull(value: Any?) {
        if (value != null) out.putAt(this, value.deepCopy())
    }

    internal fun build(): JMMap = out
}

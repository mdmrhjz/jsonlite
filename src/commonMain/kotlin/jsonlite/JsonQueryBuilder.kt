package jsonlite

/**
 * Queries a list of JSON objects at [path] within this map using the fused lazy engine,
 * supporting hash joins (`innerJoin`, `leftJoin`), composable AND/OR filters (`where`, `anyOf`,
 * `allOf`), sorting, deduplication, pagination, and field aliasing/projections.
 *
 * For untyped `Any?` receivers, use [withJson]. For lazy evaluation without eager list
 * materialization, use [stream].
 */
fun Map<*, *>.query(path: String, block: QueryBuilder.() -> Unit): List<JMMap> =
    stream(path, block).toList()

/** Queries a list of JSON objects located at [path] within this list. */
fun List<*>.query(path: String, block: QueryBuilder.() -> Unit): List<JMMap> =
    stream(path, block).toList()

/** Queries a root-level list of JSON objects (e.g., from [parseJsonAny]). */
fun List<*>.query(block: QueryBuilder.() -> Unit): List<JMMap> =
    stream(block).toList()

/**
 * Row-level query builder implementing [JsonScope] and executed lazily in SQL-like order:
 * `joins -> where/anyOf/allOf -> orderBy -> distinctBy -> offset -> limit -> select`.
 *
 * When no `orderBy` is configured, the entire pipeline streams one row at a time with zero
 * intermediate list or join-map allocations and short-circuits immediately on `limit`.
 */
class QueryBuilder internal constructor(
    private val sourceFactory: () -> Sequence<JMap>
) : RelationalScope() {
    /** Creates a [QueryBuilder] over an existing list of JSON objects. */
    constructor(source: List<JMap>) : this({ source.asSequence() })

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

    /** Compiles this query into a fused, lazy [JsonStream]. */
    internal fun buildStream(): JsonStream {
        val comp = comparator
        val dist = distinctSelector
        val skip = skipCount
        val take = takeCount
        val proj = projection

        fun baseSequence(): Sequence<JMap> {
            var seq = applyJoinsSequence(sourceFactory())
            seq = applyFiltersSequence(seq)

            if (comp != null) {
                val unsorted = seq
                seq = sequence {
                    val buffer = ArrayList<JMap>()
                    for (row in unsorted) buffer += row
                    buffer.sortWith(comp)
                    yieldAll(buffer)
                }
            }

            if (dist != null) {
                seq = distinctCanonicalSequence(seq, dist)
            }

            if (skip > 0) seq = seq.drop(skip)
            if (take != null) seq = seq.take(take)
            return seq
        }

        return JsonStream(
            rawFactory = {
                val base = baseSequence()
                if (proj == null) base
                else base.map { item -> ProjectionScope(item, isolate = false).apply(proj).build() }
            },
            isolatedFactory = {
                val base = baseSequence()
                if (proj == null) base.map { it.deepCopy() }
                else base.map { item -> ProjectionScope(item, isolate = true).apply(proj).build() }
            }
        )
    }

    internal fun execute(): List<JMMap> = buildStream().toList()
}

/**
 * Projection scope for shaping each matched row in [QueryBuilder.select].
 *
 * Implements [JsonScope] so untyped `Any?` accessors work directly inside `select { ... }`.
 * Values are deep-copied on materializing terminals and kept lightweight during intermediate streaming.
 */
class ProjectionScope internal constructor(
    val item: JMap,
    private val isolate: Boolean
) : JsonScope {
    /** Creates an isolating [ProjectionScope] for [item]. */
    constructor(item: JMap) : this(item, isolate = true)

    private val out: JMMap = LinkedHashMap()

    private fun prepare(value: Any?): Any? = when (value) {
        is JsonStream -> if (isolate) value.toList() else value.openSequence(isolate = false).toList()
        else -> if (isolate) value.deepCopy() else value
    }

    /** Copies the value at [sourcePath] from [item] into this destination path. */
    infix fun String.alias(sourcePath: String) {
        out.putAt(this, prepare(item.pick(sourcePath)))
    }

    /** Assigns a computed or literal [value] directly to this destination path. */
    infix fun String.to(value: Any?) {
        out.putAt(this, prepare(value))
    }

    /** Conditionally includes a field only if [value] is non-null. */
    infix fun String.toIfNotNull(value: Any?) {
        if (value != null) out.putAt(this, prepare(value))
    }

    internal fun build(): JMMap = out
}

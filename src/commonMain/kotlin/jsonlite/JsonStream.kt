package jsonlite

// -----------------------------------------------------------------------------
// Top-level lazy streaming entry points on Map and List
// -----------------------------------------------------------------------------

/** Opens a lazy, zero-copy [JsonStream] over the JSON objects located at [path] in this map. */
fun Map<*, *>.stream(path: String): JsonStream = streamFromPath(this, path)

/** Opens a lazy, fused [JsonStream] over [path] in this map configured with [QueryBuilder]. */
fun Map<*, *>.stream(path: String, block: QueryBuilder.() -> Unit): JsonStream =
    QueryBuilder { evalObjSequence(this, path) }.apply(block).buildStream()

/** Opens a lazy, zero-copy [JsonStream] over the JSON objects located at [path] in this list. */
fun List<*>.stream(path: String): JsonStream = streamFromPath(this, path)

/** Opens a lazy, fused [JsonStream] over [path] in this list configured with [QueryBuilder]. */
fun List<*>.stream(path: String, block: QueryBuilder.() -> Unit): JsonStream =
    QueryBuilder { evalObjSequence(this, path) }.apply(block).buildStream()

/**
 * Opens a lazy, zero-copy [JsonStream] over the JSON objects in this root-level list.
 *
 * Named `jsonStream` to avoid being shadowed on JVM by `java.util.Collection.stream()`.
 */
fun List<*>.jsonStream(): JsonStream = streamFromList(this)

/** Opens a lazy, fused [JsonStream] over this root-level list configured with [QueryBuilder]. */
fun List<*>.stream(block: QueryBuilder.() -> Unit): JsonStream =
    QueryBuilder { this.asSequence().filterIsInstance<JMap>() }.apply(block).buildStream()

/**
 * Lazily walks this map for every occurrence of [key] and streams all matched JSON objects
 * (unpacking lists stored under [key]) into a fused [JsonStream].
 */
fun Map<*, *>.streamAll(key: String): JsonStream = streamFromFindAll(this, key)

/** Lazily walks [key] anywhere in this map and fuses it with a [QueryBuilder] pipeline. */
fun Map<*, *>.streamAll(key: String, block: QueryBuilder.() -> Unit): JsonStream =
    QueryBuilder { evalFindAllObjectsSequence(this, key) }.apply(block).buildStream()

/**
 * Lazily walks this list for every occurrence of [key] and streams all matched JSON objects
 * (unpacking lists stored under [key]) into a fused [JsonStream].
 */
fun List<*>.streamAll(key: String): JsonStream = streamFromFindAll(this, key)

/** Lazily walks [key] anywhere in this list and fuses it with a [QueryBuilder] pipeline. */
fun List<*>.streamAll(key: String, block: QueryBuilder.() -> Unit): JsonStream =
    QueryBuilder { evalFindAllObjectsSequence(this, key) }.apply(block).buildStream()

// -----------------------------------------------------------------------------
// Fused Lazy Pipeline
// -----------------------------------------------------------------------------

/**
 * A lazy, reusable, fused pipeline of JSON objects ([JMap]) that defers tree walks, joins,
 * filtering, deduplication, pagination, projection, and deep-copy materialization until a
 * terminal operation is invoked.
 *
 * - Intermediate operations ([where], [query], [groupBy], [distinctBy], [offset], [limit],
 *   [select]) fuse onto the upstream sequence without allocating intermediate lists or copying
 *   row maps.
 * - Non-materializing terminals ([count], [any], [forEach], [toJsonString]) stream lightweight
 *   read-only views directly with zero `deepCopy()` overhead.
 * - Materializing terminals ([toList], [firstOrNull], [asSequence]) deep-copy or project only
 *   the final surviving rows so returned [JMMap] objects are completely isolated from the source.
 */
class JsonStream internal constructor(
    private val rawFactory: () -> Sequence<JMap>,
    private val isolatedFactory: () -> Sequence<JMMap>
) {
    /** Opens the underlying sequence. `isolate = false` yields lightweight views for zero-copy chaining. */
    internal fun openSequence(isolate: Boolean): Sequence<JMap> =
        if (isolate) isolatedFactory() else rawFactory()

    // -------------------------------------------------------------------------
    // Intermediate operations (lazy & fused)
    // -------------------------------------------------------------------------

    /** Fuses a full [QueryBuilder] stage (joins, filters, ordering, paging, projection) lazily onto this stream. */
    fun query(block: QueryBuilder.() -> Unit): JsonStream =
        QueryBuilder { rawFactory() }.apply(block).buildStream()

    /** Fuses a [GroupQueryBuilder] aggregation stage lazily onto this stream. */
    fun <K> groupBy(
        keySelector: (JMap) -> K,
        block: GroupQueryBuilder<K>.() -> Unit
    ): JsonStream = GroupQueryBuilder({ rawFactory() }, keySelector).apply(block).buildStream()

    /** Lazily filters rows in this stream with [JsonScope] automatically in scope. */
    fun where(predicate: JsonScope.(JMap) -> Boolean): JsonStream =
        fromRaw { rawFactory().filter { row -> JsonScope.Default.predicate(row) } }

    /** Lazily deduplicates rows by [selector] using canonical numeric equality. */
    fun distinctBy(selector: JsonScope.(JMap) -> Any?): JsonStream =
        fromRaw { distinctCanonicalSequence(rawFactory()) { row -> JsonScope.Default.selector(row) } }

    /** Lazily skips the first [count] rows without deep-copying skipped rows. */
    fun offset(count: Int): JsonStream {
        require(count >= 0) { "offset must be non-negative: $count" }
        if (count == 0) return this
        return fromRaw { rawFactory().drop(count) }
    }

    /** Lazily caps this stream to at most [count] rows, short-circuiting upstream immediately. */
    fun limit(count: Int): JsonStream {
        require(count >= 0) { "limit must be non-negative: $count" }
        return fromRaw { rawFactory().take(count) }
    }

    /** Lazily projects each row using [ProjectionScope], deferring copy/materialization until terminal execution. */
    fun select(block: ProjectionScope.() -> Unit): JsonStream = JsonStream(
        rawFactory = { rawFactory().map { row -> ProjectionScope(row, isolate = false).apply(block).build() } },
        isolatedFactory = { rawFactory().map { row -> ProjectionScope(row, isolate = true).apply(block).build() } }
    )

    // -------------------------------------------------------------------------
    // Terminal operations
    // -------------------------------------------------------------------------

    /** Executes the fused pipeline and materializes all surviving rows as isolated [JMMap]s. */
    fun toList(): List<JMMap> = isolatedFactory().toList()

    /** Exposes a lazy [Sequence] yielding isolated [JMMap]s on demand. */
    fun asSequence(): Sequence<JMMap> = isolatedFactory()

    /** Pulls only the first surviving row as an isolated [JMMap], short-circuiting immediately. */
    fun firstOrNull(): JMMap? = isolatedFactory().firstOrNull()

    /** Counts surviving rows without deep-copying any maps. */
    fun count(): Int = rawFactory().count()

    /** Returns `true` if at least one row survives, stopping at the very first match without copying. */
    fun any(): Boolean = rawFactory().iterator().hasNext()

    /** Returns `true` if any surviving row matches [predicate], stopping on the first match without copying. */
    fun any(predicate: JsonScope.(JMap) -> Boolean): Boolean =
        rawFactory().any { row -> JsonScope.Default.predicate(row) }

    /**
     * Iterates surviving rows lazily, passing lightweight read-only [JMap] views with [JsonScope]
     * in scope (zero `deepCopy()` overhead).
     */
    fun forEach(action: JsonScope.(JMap) -> Unit) {
        for (row in rawFactory()) {
            JsonScope.Default.action(row)
        }
    }

    /**
     * Streams surviving rows straight into JSON text without allocating an intermediate `List`
     * or calling `deepCopy()`.
     */
    fun toJsonString(pretty: Boolean = false, indent: String = "  "): String =
        (this as Any?).toJsonString(pretty, indent)
}

internal fun streamFromPath(root: Any?, path: String): JsonStream =
    fromRaw { evalObjSequence(root, path) }

internal fun streamFromList(list: List<*>): JsonStream =
    fromRaw { list.asSequence().filterIsInstance<JMap>() }

internal fun streamFromFindAll(root: Any?, key: String): JsonStream =
    fromRaw { evalFindAllObjectsSequence(root, key) }

private fun fromRaw(factory: () -> Sequence<JMap>): JsonStream = JsonStream(
    rawFactory = factory,
    isolatedFactory = { factory().map { it.deepCopy() } }
)

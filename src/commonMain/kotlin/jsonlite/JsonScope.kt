package jsonlite

/**
 * Opt-in scope providing path navigation, typed accessors, and SQL-like querying
 * on nullable `Any?` values without polluting global IDE autocompletion.
 *
 * Concrete extensions on `Map<*, *>` and `List<*>` are available top-level. Use [withJson]
 * (or implement [JsonScope]) when working directly with untyped `Any?` values such as
 * [parseJsonAny] results.
 *
 * Example:
 * ```kotlin
 * val root = parseJsonAny("""[{"user": {"name": "Ada"}}]""")
 * val name = withJson { root.str("[0].user.name") } // "Ada"
 * ```
 */
interface JsonScope {
    // -------------------------------------------------------------------------
    // Path navigation & typed accessors
    // -------------------------------------------------------------------------

    /**
     * Safely navigates this value using dot, quoted, escaped, and bracket notation.
     *
     * Supports nested keys (`a.b`), quoted/escaped keys (`hosts."192.168.1.1".port`,
     * `hosts['192.168.1.1'].port`), negative indices (`[-1]`), wildcards (`[*]`),
     * inclusive slices (`[0..2]`), and multi-index selections (`[0, 2]`).
     *
     * @param path Path expression to evaluate against this receiver.
     * @return The resolved value, or `null` if the receiver is `null` or any segment is missing or invalid.
     */
    fun Any?.pick(path: String): Any? = evalPick(this, path)

    /**
     * Returns the [String] at [path], or `null` if missing, `null`, or not a string.
     *
     * @param path Path expression to evaluate.
     */
    fun Any?.str(path: String): String? = pick(path) as? String

    /**
     * Returns the exact [Int] at [path], or `null` if missing, non-integral, or outside
     * `Int.MIN_VALUE..Int.MAX_VALUE` (never wraps or saturates).
     *
     * @param path Path expression to evaluate.
     */
    fun Any?.int(path: String): Int? = evalInt(pick(path))

    /**
     * Returns the exact [Long] at [path], or `null` if missing, non-integral, or outside
     * `Long.MIN_VALUE..Long.MAX_VALUE` (never wraps or saturates).
     *
     * @param path Path expression to evaluate.
     */
    fun Any?.long(path: String): Long? = evalLong(pick(path))

    /**
     * Returns the finite [Double] at [path], or `null` if missing, non-numeric, or non-finite.
     *
     * @param path Path expression to evaluate.
     */
    fun Any?.dbl(path: String): Double? = evalDbl(pick(path))

    /**
     * Returns a lossless [JsonNumber] at [path], or `null` if missing or not a finite number.
     *
     * @param path Path expression to evaluate.
     */
    fun Any?.num(path: String): JsonNumber? = evalNum(pick(path))

    /**
     * Returns the [Boolean] at [path], or `null` if missing, `null`, or not a boolean.
     *
     * @param path Path expression to evaluate.
     */
    fun Any?.bool(path: String): Boolean? = pick(path) as? Boolean

    /**
     * Returns all JSON object maps contained in the list at [path], ignoring non-map elements.
     *
     * @param path Path expression pointing to a JSON array.
     * @return List of [JMap] entries, or an empty list if [path] is missing or not a list.
     */
    fun Any?.objs(path: String): List<JMap> = evalObjs(this, path)

    /**
     * Recursively collects all values associated with [key] anywhere in this structure
     * in pre-order depth-first order.
     *
     * @param key Exact object key name to search for.
     * @return All matched values (including explicit `null` values), or an empty list if none are found.
     * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
     */
    fun Any?.findAll(key: String): List<Any?> = evalFindAll(this, key)

    // -------------------------------------------------------------------------
    // Query & aggregation
    // -------------------------------------------------------------------------

    /**
     * Queries a list of JSON objects at [path], supporting hash joins (`innerJoin`, `leftJoin`),
     * composable AND/OR filters (`where`, `anyOf`, `allOf`), sorting, deduplication, pagination,
     * and field projections.
     *
     * @param path Path expression pointing to a JSON array of objects.
     * @param block Configuration block for the [QueryBuilder].
     * @return List of deep-copied or projected [JMMap] results.
     */
    fun Any?.query(path: String, block: QueryBuilder.() -> Unit): List<JMMap> =
        QueryBuilder(objs(path)).apply(block).execute()

    /**
     * Groups and aggregates a list of JSON objects at [path] by [keySelector], supporting
     * joins, pre-group filters (`where`), post-group filters (`having`), sorting, pagination,
     * and group projections.
     *
     * @param K Type of the grouping key.
     * @param path Path expression pointing to a JSON array of objects.
     * @param keySelector Extracts the grouping key from each row (numeric keys unify by value).
     * @param block Configuration block for the [GroupQueryBuilder].
     * @return List of aggregated [JMMap] group results.
     */
    fun <K> Any?.groupBy(
        path: String,
        keySelector: (JMap) -> K,
        block: GroupQueryBuilder<K>.() -> Unit
    ): List<JMMap> = GroupQueryBuilder(objs(path), keySelector).apply(block).execute()

    /** Default singleton [JsonScope] instance used by [withJson]. */
    companion object Default : JsonScope
}

/**
 * Executes [block] with [JsonScope] as the receiver, bringing `Any?` JSON path navigation,
 * typed accessors, and query extensions into scope.
 *
 * @param R Return type of [block].
 * @param block Lambda executed with [JsonScope.Default] as receiver.
 * @return The result produced by [block].
 */
inline fun <R> withJson(block: JsonScope.() -> R): R = JsonScope.Default.block()

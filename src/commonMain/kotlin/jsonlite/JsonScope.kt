package jsonlite

/**
 * Scope providing seamless path navigation, typed accessors, lazy tree walking, and fused
 * SQL-like streaming/querying on nullable `Any?` values without polluting global IDE autocomplete.
 *
 * Every `jsonlite` DSL receiver ([ShapeBuilder], [FilterScope], [RelationalScope], [QueryBuilder],
 * [GroupQueryBuilder], [ProjectionScope], [GroupProjectionScope]) implements [JsonScope], so you
 * never need to nest [withJson] inside a DSL block. Use [withJson] only when navigating untyped
 * `Any?` values outside any DSL.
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
     * @param path Path expression to evaluate against this receiver.
     * @return The resolved value, or `null` if the receiver is `null` or any segment is missing or invalid.
     */
    fun Any?.pick(path: String): Any? = evalPick(this, path)

    /** Returns the [String] at [path], or `null` if missing, `null`, or not a string. */
    fun Any?.str(path: String): String? = pick(path) as? String

    /**
     * Returns the exact [Int] at [path], or `null` if missing, non-integral, or outside
     * `Int.MIN_VALUE..Int.MAX_VALUE` (never wraps or saturates).
     */
    fun Any?.int(path: String): Int? = evalInt(pick(path))

    /**
     * Returns the exact [Long] at [path], or `null` if missing, non-integral, or outside
     * `Long.MIN_VALUE..Long.MAX_VALUE` (never wraps or saturates).
     */
    fun Any?.long(path: String): Long? = evalLong(pick(path))

    /** Returns the finite [Double] at [path], or `null` if missing, non-numeric, or non-finite. */
    fun Any?.dbl(path: String): Double? = evalDbl(pick(path))

    /** Returns a lossless [JsonNumber] at [path], or `null` if missing or not a finite number. */
    fun Any?.num(path: String): JsonNumber? = evalNum(pick(path))

    /** Returns the [Boolean] at [path], or `null` if missing, `null`, or not a boolean. */
    fun Any?.bool(path: String): Boolean? = pick(path) as? Boolean

    /**
     * Returns all JSON object maps contained in the list at [path], ignoring non-map elements.
     *
     * @param path Path expression pointing to a JSON array.
     */
    fun Any?.objs(path: String): List<JMap> = evalObjs(this, path)

    // -------------------------------------------------------------------------
    // Lazy tree walking & recursive search
    // -------------------------------------------------------------------------

    /**
     * Lazily walks every node in this JSON tree in iterative pre-order DFS.
     *
     * Each yielded [JsonNode] computes its formatted [JsonNode.path] on demand, incurring zero
     * path-allocation overhead for skipped nodes.
     *
     * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
     */
    fun Any?.walk(): Sequence<JsonNode> = evalWalkSequence(this)

    /**
     * Lazily yields all values associated with [key] anywhere in this structure in pre-order DFS,
     * stopping immediately once the caller stops pulling.
     *
     * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
     */
    fun Any?.findAllSeq(key: String): Sequence<Any?> = evalFindAllSequence(this, key)

    /**
     * Eagerly collects all values associated with [key] anywhere in this structure in pre-order DFS.
     *
     * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
     */
    fun Any?.findAll(key: String): List<Any?> = evalFindAllSequence(this, key).toList()

    // -------------------------------------------------------------------------
    // Fused lazy streaming & SQL-like querying
    // -------------------------------------------------------------------------

    /** Opens a lazy, zero-copy [JsonStream] over the JSON objects at [path]. */
    fun Any?.stream(path: String): JsonStream = streamFromPath(this, path)

    /** Opens a lazy, fused [JsonStream] over [path] configured with [QueryBuilder]. */
    fun Any?.stream(path: String, block: QueryBuilder.() -> Unit): JsonStream =
        QueryBuilder { evalObjSequence(this, path) }.apply(block).buildStream()

    /**
     * Lazily walks the tree for every occurrence of [key] and streams all matched JSON objects
     * (unpacking JSON arrays stored under [key]) into a fused [JsonStream].
     */
    fun Any?.streamAll(key: String): JsonStream = streamFromFindAll(this, key)

    /** Lazily walks [key] anywhere in this tree and fuses it with a [QueryBuilder] pipeline. */
    fun Any?.streamAll(key: String, block: QueryBuilder.() -> Unit): JsonStream =
        QueryBuilder { evalFindAllObjectsSequence(this, key) }.apply(block).buildStream()

    /**
     * Queries a list of JSON objects at [path] using the fused lazy engine and materializes
     * isolated [JMMap] results.
     */
    fun Any?.query(path: String, block: QueryBuilder.() -> Unit): List<JMMap> =
        stream(path, block).toList()

    /**
     * Opens a lazy, fused [JsonStream] grouping and aggregating JSON objects at [path] by [keySelector].
     */
    fun <K> Any?.groupStream(
        path: String,
        keySelector: (JMap) -> K,
        block: GroupQueryBuilder<K>.() -> Unit
    ): JsonStream = GroupQueryBuilder({ evalObjSequence(this, path) }, keySelector).apply(block).buildStream()

    /**
     * Groups and aggregates a list of JSON objects at [path] by [keySelector], materializing
     * isolated [JMMap] group results.
     */
    fun <K> Any?.groupBy(
        path: String,
        keySelector: (JMap) -> K,
        block: GroupQueryBuilder<K>.() -> Unit
    ): List<JMMap> = groupStream(path, keySelector, block).toList()

    /** Default singleton [JsonScope] instance used by [withJson] and fused stream callbacks. */
    companion object Default : JsonScope
}

/**
 * Executes [block] with [JsonScope] as the receiver, bringing `Any?` JSON path navigation,
 * typed accessors, tree walking, and query extensions into scope.
 */
inline fun <R> withJson(block: JsonScope.() -> R): R = JsonScope.Default.block()

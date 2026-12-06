package jsonlite

/**
 * Opt-in scope providing path navigation, typed accessors, and lazy tree walking on nullable
 * `Any?` values (such as [Json.parseAny] results and root-level arrays) without polluting global
 * IDE autocompletion.
 *
 * JSON-object extensions on [JMap] are available directly at top level; [ShapeBuilder] and join
 * key extractors inherit [JsonScope] automatically so you rarely need to write [withJson] inside
 * `jsonlite` blocks.
 *
 * Example:
 * ```kotlin
 * val root = Json.parseAny("""[{"user": {"name": "Ada"}}]""")
 * val name = withJson { root.str("[0].user.name") } // "Ada"
 * ```
 */
interface JsonScope {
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

    /**
     * Returns a lossless [JsonNumber] at [path], or `null` if missing or not a finite number.
     *
     * Prefer [Double] or [JsonNumber] over [Float] in hand-built maps for consistent cross-platform formatting.
     */
    fun Any?.num(path: String): JsonNumber? = evalNum(pick(path))

    /** Returns the [Boolean] at [path], or `null` if missing, `null`, or not a boolean. */
    fun Any?.bool(path: String): Boolean? = pick(path) as? Boolean

    /** Returns the JSON array at [path] as a [List], or `null` if missing, `null`, or not a list. */
    fun Any?.list(path: String): List<Any?>? = pick(path) as? List<*>

    /**
     * Returns the JSON object at [path] as a [JMap], or `null` if [path] is empty, missing, `null`,
     * or not an object map.
     */
    fun Any?.obj(path: String): JMap? = evalObj(this, path)

    /**
     * Returns a lightweight read-only [List] view of all JSON object maps in the list at [path],
     * ignoring non-map elements. Chain `.asSequence()` for zero-allocation lazy pipelines.
     */
    fun Any?.objs(path: String): List<JMap> = evalObjs(this, path)

    /**
     * Lazily walks every node in this JSON tree in iterative pre-order DFS.
     *
     * Iterates live over the underlying containers without snapshotting; materialize via `.toList()`
     * before mutating the structure.
     *
     * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
     */
    fun Any?.walk(): Sequence<JsonNode> = evalWalkSequence(this)

    /**
     * Lazily yields all values associated with [key] anywhere in this structure in pre-order DFS.
     *
     * Iterates live over the underlying containers without snapshotting; use [findAll] or `.toList()`
     * before mutating the structure.
     *
     * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
     */
    fun Any?.findAllSeq(key: String): Sequence<Any?> = evalFindAllSequence(this, key)

    /**
     * Eagerly collects all values associated with [key] anywhere in this structure in pre-order DFS.
     *
     * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
     */
    fun Any?.findAll(key: String): List<Any?> = evalFindAllSequence(this, key).toList()

    /** Default singleton [JsonScope] instance used by [withJson] and join key extractors. */
    companion object Default : JsonScope
}

/**
 * Executes [block] with [JsonScope] as the receiver, bringing `Any?` JSON path navigation,
 * typed accessors, and lazy tree walking into scope.
 */
inline fun <R> withJson(block: JsonScope.() -> R): R = JsonScope.Default.block()

package jsonlite

/**
 * Opt-in read-only scope providing path navigation, typed accessors, collection views, and lazy
 * tree walking on nullable `Any?` values (such as [Json.parseAny] or [Json.parseArray] results)
 * without polluting global IDE autocompletion.
 *
 * JSON-object extensions on [JMap] are available directly at top level; [ShapeBuilder], join key
 * extractors, and [diff] `matchBy` lambdas inherit [JsonScope] automatically.
 *
 * Example:
 * ```kotlin
 * val root = Json.parseArray("""[{"user": {"name": "Ada"}}]""")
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

    /**
     * Returns `true` if [path] resolves to an existing map entry or in-bounds list slot in this
     * value, even when the stored value is explicit JSON `null`.
     *
     * Distinguishes a missing property from an explicit `null`; returns `false` if the receiver
     * is `null` or [path] is empty or syntactically invalid.
     */
    fun Any?.containsPath(path: String): Boolean = evalContainsPath(this, path)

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
     * Returns a live read-only [List] view of all JSON object maps in the list at [path],
     * skipping non-map elements. Defaults to `""` (this root list).
     */
    fun Any?.objs(path: String = ""): List<JMap> = evalObjs(this, path)

    /** Returns a live read-only [List] view of all [String] elements at [path] (defaults to `""`). */
    fun Any?.strList(path: String = ""): List<String> = evalStrList(this, path)

    /** Returns a live read-only [List] view of all exact [Int] elements at [path] (defaults to `""`). */
    fun Any?.intList(path: String = ""): List<Int> = evalIntList(this, path)

    /** Returns a live read-only [List] view of all exact [Long] elements at [path] (defaults to `""`). */
    fun Any?.longList(path: String = ""): List<Long> = evalLongList(this, path)

    /** Returns a live read-only [List] view of all finite [Double] elements at [path] (defaults to `""`). */
    fun Any?.dblList(path: String = ""): List<Double> = evalDblList(this, path)

    /** Returns a live read-only [List] view of all lossless [JsonNumber] elements at [path] (defaults to `""`). */
    fun Any?.numList(path: String = ""): List<JsonNumber> = evalNumList(this, path)

    /** Returns a live read-only [List] view of all [Boolean] elements at [path] (defaults to `""`). */
    fun Any?.boolList(path: String = ""): List<Boolean> = evalBoolList(this, path)

    /** Returns a live read-only [Map] view of all [String] entries at [path] (defaults to `""`). */
    fun Any?.strMap(path: String = ""): Map<String, String> = evalStrMap(this, path)

    /** Returns a live read-only [Map] view of all exact [Int] entries at [path] (defaults to `""`). */
    fun Any?.intMap(path: String = ""): Map<String, Int> = evalIntMap(this, path)

    /** Returns a live read-only [Map] view of all exact [Long] entries at [path] (defaults to `""`). */
    fun Any?.longMap(path: String = ""): Map<String, Long> = evalLongMap(this, path)

    /** Returns a live read-only [Map] view of all finite [Double] entries at [path] (defaults to `""`). */
    fun Any?.dblMap(path: String = ""): Map<String, Double> = evalDblMap(this, path)

    /** Returns a live read-only [Map] view of all lossless [JsonNumber] entries at [path] (defaults to `""`). */
    fun Any?.numMap(path: String = ""): Map<String, JsonNumber> = evalNumMap(this, path)

    /** Returns a live read-only [Map] view of all [Boolean] entries at [path] (defaults to `""`). */
    fun Any?.boolMap(path: String = ""): Map<String, Boolean> = evalBoolMap(this, path)

    /** Returns a live read-only [Map] view of all JSON array entries at [path] (defaults to `""`). */
    fun Any?.listMap(path: String = ""): Map<String, List<Any?>> = evalListMap(this, path)

    /** Returns a live read-only [Map] view of all nested [JMap] entries at [path] (defaults to `""`). */
    fun Any?.objMap(path: String = ""): Map<String, JMap> = evalObjMap(this, path)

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

    /** Default singleton [JsonScope] instance used by [withJson], join extractors, and [diff] `matchBy`. */
    companion object Default : JsonScope
}

/**
 * Executes [block] with [JsonScope] as the receiver, bringing `Any?` JSON path navigation,
 * typed accessors, collection views, and lazy tree walking into scope.
 */
inline fun <R> withJson(block: JsonScope.() -> R): R = JsonScope.Default.block()

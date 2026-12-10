package jsonlite

/**
 * Builds a mutable JSON object using a concise path-based DSL.
 *
 * [ShapeBuilder] implements [JsonScope], so untyped `Any?` accessors (`pick`, `str`, `int`,
 * `list`, `objs`, `walk`, etc.) work directly inside `shape { ... }` without wrapping in [withJson].
 *
 * Example:
 * ```kotlin
 * val user = shape {
 *     "id" to 1
 *     "profile.name" to rawAny.str("user.name")
 *     "roles[0]" to "admin"
 *     "hosts[\"192.168.1.1\"].port" to 8080
 * }
 * ```
 *
 * **Note on `to` shadowing:** [ShapeBuilder.to] shadows `kotlin.to` (`Pair`) inside `shape { ... }`.
 * Writing `listOf("a" to 1)` invokes [ShapeBuilder.to], which writes `"a": 1` onto the root object
 * and yields `List<Unit>`. Use `Pair("a", 1)` explicitly if you need a [Pair] inside a `shape` block.
 *
 * @param deepCopy When `true`, every assigned value is deeply copied via [Json.copy] so reshaping
 * existing documents never aliases nested lists or maps. Defaults to `false` for zero overhead
 * when constructing fresh objects.
 */
fun shape(deepCopy: Boolean = false, block: ShapeBuilder.() -> Unit): JMMap =
    ShapeBuilder(deepCopy).apply(block).build()

/**
 * Receiver scope for [shape] that delegates path assignments to [putAt] and inherits [JsonScope].
 */
class ShapeBuilder(private val deepCopy: Boolean = false) : JsonScope {
    private val root: JMMap = LinkedHashMap()

    /** Assigns [value] at the path represented by this string. */
    infix fun String.to(value: Any?) {
        root.putAt(this, if (deepCopy) deepCopyBounded(value, MAX_TRAVERSAL_DEPTH) else value)
    }

    /** Conditionally assigns [value] at this path only if [value] is non-null. */
    infix fun String.toIfNotNull(value: Any?) {
        if (value != null) {
            root.putAt(this, if (deepCopy) deepCopyBounded(value, MAX_TRAVERSAL_DEPTH) else value)
        }
    }

    /** Assigns [value] at this pre-compiled [JsonPath] without re-lexing the path string. */
    infix fun JsonPath.to(value: Any?) {
        root.putAt(this, if (deepCopy) deepCopyBounded(value, MAX_TRAVERSAL_DEPTH) else value)
    }

    /** Conditionally assigns [value] at this pre-compiled [JsonPath] only if [value] is non-null. */
    infix fun JsonPath.toIfNotNull(value: Any?) {
        if (value != null) {
            root.putAt(this, if (deepCopy) deepCopyBounded(value, MAX_TRAVERSAL_DEPTH) else value)
        }
    }

    /** Returns the constructed mutable map. */
    fun build(): JMMap = root
}

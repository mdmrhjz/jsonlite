package jsonlite

/**
 * Builds a mutable JSON object using a concise path-based DSL.
 *
 * [ShapeBuilder] implements [JsonScope], so untyped `Any?` accessors (`pick`, `str`, `int`,
 * `query`, `stream`, `walk`, etc.) work directly inside `shape { ... }` without wrapping in [withJson].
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
 */
fun shape(block: ShapeBuilder.() -> Unit): JMMap =
    ShapeBuilder().apply(block).build()

/**
 * Receiver scope for [shape] that delegates path assignments to [putAt] and inherits [JsonScope].
 *
 * Assigning a [JsonStream] materializes its fused pipeline cleanly into an isolated `List<JMMap>`.
 */
class ShapeBuilder : JsonScope {
    private val root: JMMap = LinkedHashMap()

    /** Assigns [value] at the path represented by this string. */
    infix fun String.to(value: Any?) {
        val resolved = if (value is JsonStream) value.toList() else value
        root.putAt(this, resolved)
    }

    /** Conditionally assigns [value] at this path only if [value] is non-null. */
    infix fun String.toIfNotNull(value: Any?) {
        if (value != null) {
            val resolved = if (value is JsonStream) value.toList() else value
            root.putAt(this, resolved)
        }
    }

    /** Returns the constructed mutable map. */
    fun build(): JMMap = root
}

package jsonlite

/**
 * Builds a mutable JSON object using a concise path-based DSL.
 *
 * Example:
 * ```kotlin
 * val user = shape {
 *     "id" to 1
 *     "profile.name" to "Ada"
 *     "roles[0]" to "admin"
 * }
 * ```
 */
fun shape(block: ShapeBuilder.() -> Unit): JMMap =
    ShapeBuilder().apply(block).build()

/**
 * Receiver scope for [shape] that delegates path assignments to [putAt],
 * supporting both nested keys (`"a.b"`) and list indices (`"items[0].name"`).
 */
class ShapeBuilder {
    private val root: JMMap = LinkedHashMap()

    /** Assigns [value] at the dot/index path represented by this string. */
    infix fun String.to(value: Any?) {
        root.putAt(this, value)
    }

    /** Returns the constructed mutable map. */
    fun build(): JMMap = root
}

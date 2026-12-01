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
 *     "hosts[\"192.168.1.1\"].port" to 8080
 * }
 * ```
 */
fun shape(block: ShapeBuilder.() -> Unit): JMMap =
    ShapeBuilder().apply(block).build()

/**
 * Receiver scope for [shape] that delegates path assignments to [putAt],
 * supporting nested keys, quoted/escaped keys, and list indices.
 */
class ShapeBuilder {
    private val root: JMMap = LinkedHashMap()

    /** Assigns [value] at the path represented by this string. */
    infix fun String.to(value: Any?) {
        root.putAt(this, value)
    }

    /** Returns the constructed mutable map. */
    fun build(): JMMap = root
}

package jsonlite

/**
 * Builds a mutable JSON object ([JMMap]) using path-based assignments.
 *
 * Nested objects and arrays are created automatically from path segments (for example,
 * `"tls.minVersion"` or `"routes[0].timeoutMs"`). Entries can be added with [JsonObjectBuilder.put]
 * and [JsonObjectBuilder.putIfNotNull], or with the infix shorthands [JsonObjectBuilder.set] and
 * [JsonObjectBuilder.setIfNotNull], using either `String` paths or compiled [JsonPath] instances.
 *
 * [JsonObjectBuilder] implements [JsonScope], allowing direct use of `Any?` readers (`str`, `int`,
 * `list`, `objList`, etc.) inside [block].
 *
 * ```kotlin
 * val user = buildJsonObject {
 *     "id" set 1
 *     "profile.name" set "Ada"
 *     "roles[0]" set "admin"
 *     "optionalTag" setIfNotNull tag
 *     put("active", true)
 * }
 * ```
 *
 * This is a top-level shorthand for [Json.buildObject].
 *
 * @param deepCopy When `true`, deeply copies every assigned value via [Json.copy] so nested
 * containers never share state with existing documents. Defaults to `false`.
 * @return A newly constructed mutable JSON object preserving insertion order.
 */
inline fun buildJsonObject(
    deepCopy: Boolean = false,
    block: JsonObjectBuilder.() -> Unit
): JMMap = Json.buildObject(deepCopy, block)

/**
 * Mutable builder for constructing a JSON object ([JMMap]) via path assignments.
 *
 * Typically used through [buildJsonObject] or [Json.buildObject]. All write operations delegate
 * to [putAt], validating each path before modifying the object. Implements [JsonScope] so untyped
 * JSON values can be queried directly inside the builder.
 *
 * @param deepCopy When `true`, deeply copies every assigned value via [Json.copy]. Defaults to `false`.
 */
class JsonObjectBuilder(private val deepCopy: Boolean = false) : JsonScope {
    private val root: JMMap = LinkedHashMap()

    /** Assigns [value] at [path], creating missing intermediate objects and arrays as needed. */
    fun put(path: String, value: Any?) {
        root.putAt(path, prepareValue(value))
    }

    /** Assigns [value] at the compiled [path], creating missing intermediate objects and arrays as needed. */
    fun put(path: JsonPath, value: Any?) {
        root.putAt(path, prepareValue(value))
    }

    /** Assigns [value] at [path] only when [value] is non-null. */
    fun putIfNotNull(path: String, value: Any?) {
        if (value != null) put(path, value)
    }

    /** Assigns [value] at the compiled [path] only when [value] is non-null. */
    fun putIfNotNull(path: JsonPath, value: Any?) {
        if (value != null) put(path, value)
    }

    /** Infix shorthand for [put]: assigns [value] at this path. */
    infix fun String.set(value: Any?) {
        put(this, value)
    }

    /** Infix shorthand for [put]: assigns [value] at this compiled [JsonPath]. */
    infix fun JsonPath.set(value: Any?) {
        put(this, value)
    }

    /** Infix shorthand for [putIfNotNull]: assigns [value] at this path when [value] is non-null. */
    infix fun String.setIfNotNull(value: Any?) {
        putIfNotNull(this, value)
    }

    /** Infix shorthand for [putIfNotNull]: assigns [value] at this compiled [JsonPath] when [value] is non-null. */
    infix fun JsonPath.setIfNotNull(value: Any?) {
        putIfNotNull(this, value)
    }

    /** Returns the constructed mutable JSON object. */
    fun build(): JMMap = root

    private fun prepareValue(value: Any?): Any? =
        if (deepCopy) deepCopyBounded(value, MAX_TRAVERSAL_DEPTH) else value
}

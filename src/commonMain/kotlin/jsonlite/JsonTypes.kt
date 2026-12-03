package jsonlite

/** Read-only representation of a JSON object. */
typealias JMap = Map<String, Any?>

/** Mutable representation of a JSON object. */
typealias JMMap = MutableMap<String, Any?>

/**
 * Shared nesting-depth ceiling across parsing, serialization, copying, diffing,
 * merging, recursive search, and key normalization so any accepted document stays
 * usable everywhere without risking stack overflow or O(N^2) cycle checks.
 */
internal const val MAX_TRAVERSAL_DEPTH = 4096

/**
 * Controls how [parseJsonObject] and [parseJsonAny] represent parsed JSON numbers.
 */
enum class NumberMode {
    /**
     * Parses integers as `Int` -> `Long` -> [JsonNumber] (no precision loss on huge integers),
     * and decimals as `Double` (falling back to [JsonNumber] on overflow or underflow).
     * Negative zero (`-0`) is preserved as [JsonNumber].
     */
    STANDARD,

    /**
     * Parses integers as `Int` -> `Long` -> [JsonNumber], and parses all decimal or
     * scientific-notation numbers as exact [JsonNumber] values (recommended for financial data).
     */
    EXACT
}

/**
 * Configuration options for [parseJsonObject] and [parseJsonAny].
 *
 * @property maxDepth Maximum allowed container nesting depth (capped internally at [MAX_TRAVERSAL_DEPTH]).
 * @property numberMode Precision mode used when parsing JSON numbers.
 * @property strictSurrogates When `true`, rejects unpaired UTF-16 surrogate escapes (`\uD800`..`\uDFFF`);
 * when `false`, replaces unpaired surrogates with U+FFFD (`\uFFFD`).
 */
data class JsonParseOptions(
    val maxDepth: Int = 512,
    val numberMode: NumberMode = NumberMode.STANDARD,
    val strictSurrogates: Boolean = true
)

/**
 * Thrown when a JSON string violates RFC 8259 syntax or exceeds the nesting limit.
 *
 * @property position Zero-based character index where parsing failed.
 */
class JsonParseException(
    message: String,
    val position: Int
) : IllegalArgumentException("$message (at index $position)")

/**
 * Clean namespace for universal JSON operations on arbitrary `Any?` values (root arrays,
 * primitives, mixed structures) without polluting global IDE autocompletion with `Any?` extensions.
 *
 * Common JSON-object operations remain available directly as extensions on [JMap], [JMMap],
 * and `List<JMap>` (such as `doc.toJsonString()`, `doc.deepCopy()`, `doc.pick(...)`).
 */
object Json {
    /** Parses a JSON string whose top-level value must be a JSON object (`{ ... }`). */
    fun parseObject(json: String, options: JsonParseOptions = JsonParseOptions()): JMMap =
        parseJsonObject(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseObject(json: String, maxDepth: Int): JMMap =
        parseJsonObject(json, maxDepth)

    /** Parses any valid RFC 8259 JSON value (object, array, string, number, boolean, or `null`). */
    fun parseAny(json: String, options: JsonParseOptions = JsonParseOptions()): Any? =
        parseJsonAny(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseAny(json: String, maxDepth: Int): Any? =
        parseJsonAny(json, maxDepth)

    /**
     * Serializes any JSON-compatible value (maps, lists, sequences, arrays, primitives,
     * [JsonNumber], or `null`) into a JSON string using an iterative, cycle-safe traversal.
     *
     * @param value Value to serialize.
     * @param pretty When `true`, formats output with newlines and indentation.
     * @param indent Indentation unit used per nesting level when [pretty] is `true`.
     * @throws IllegalArgumentException if a non-finite [Double]/[Float], circular reference,
     * or excessive nesting depth is encountered.
     */
    fun stringify(value: Any?, pretty: Boolean = false, indent: String = "  "): String =
        serializeJson(value, pretty, indent)

    /**
     * Returns an isolated deep mutable copy of any JSON-compatible value (maps, lists, sets,
     * sequences, object arrays, and primitive arrays) using an iterative, cycle-safe traversal.
     *
     * @throws IllegalArgumentException if a circular reference or excessive nesting depth is detected.
     */
    fun copy(value: Any?): Any? = deepCopyBounded(value, MAX_TRAVERSAL_DEPTH)

    /**
     * Deep structural JSON equality that compares numbers by mathematical value
     * (`1`, `1L`, `1.0`, `JsonNumber("1.00")`) while keeping types like `1` vs `"1"` distinct.
     *
     * Runs iteratively with cycle and depth guards.
     */
    fun equals(left: Any?, right: Any?): Boolean = jsonValuesEqual(left, right)

    /**
     * Converts [value] into a canonical hashable key where numerically equal values
     * (`1`, `1L`, `1.0`, `JsonNumber("1.00")`) share identical `equals` and `hashCode`
     * across JVM, Native, and JS, while strings (`"1"`) remain distinct.
     *
     * Useful when grouping or deduplicating untyped mixed-numeric values with standard Kotlin
     * `groupBy { Json.key(it["id"]) }` or `distinctBy { Json.key(it["id"]) }`.
     */
    fun key(value: Any?): Any? = canonicalizeKey(value)
}

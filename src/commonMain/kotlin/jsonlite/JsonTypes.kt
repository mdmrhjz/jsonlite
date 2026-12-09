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
 * Controls how [Json.parseObject], [Json.parseArray], and [Json.parseAny] represent parsed JSON numbers.
 */
enum class NumberMode {
    /**
     * Parses integers as `Int` -> `Long` -> [JsonNumber] (no precision loss on huge integers),
     * and ordinary decimals as IEEE 754 `Double` (rounding beyond ~15–17 significant digits, and
     * falling back to [JsonNumber] only on `Double` overflow or underflow).
     *
     * Negative integer zero (`-0`) is preserved as `JsonNumber("-0")`, while `-0.0` / `-0e0`
     * parse as `Double(-0.0)`; both keep their sign on output and compare equal under [Json.equals].
     * Use [EXACT] for currency or decimals exceeding ~15 significant digits.
     */
    STANDARD,

    /**
     * Parses integers as `Int` -> `Long` -> [JsonNumber], and parses all decimal or
     * scientific-notation numbers as exact [JsonNumber] values (recommended for financial data).
     */
    EXACT
}

/**
 * Configuration options for [Json.parseObject], [Json.parseArray], and [Json.parseAny].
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
 * Canonical hashable key wrapper returned by [Json.key].
 *
 * Numerically equal JSON values (`1`, `1L`, `1.0`, `JsonNumber("1.00")`) and structurally equal
 * containers share identical [equals] and [hashCode] across JVM, Native, and JS, while strings
 * (`"1"`) remain distinct. The original input is preserved in [value].
 *
 * @property value Original value passed to [Json.key].
 */
class JsonKey internal constructor(
    val value: Any?,
    internal val canonical: Any?
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is JsonKey && canonical == other.canonical)

    override fun hashCode(): Int = canonical?.hashCode() ?: 0

    override fun toString(): String = value.toString()
}

/**
 * Namespace for universal JSON operations on arbitrary `Any?` values (objects, root arrays,
 * scalars, and mixed structures) without polluting global IDE autocompletion with `Any?` extensions.
 *
 * Common JSON-object and object-list operations are also available directly as extensions on
 * [JMap], [JMMap], `List<JMap>`, `MutableList<JMMap>`, and `Sequence<JMap>`.
 */
object Json {
    /**
     * Parses a JSON string whose top-level value must be a JSON object (`{ ... }`).
     *
     * Accepts an optional leading UTF-8 BOM (`\uFEFF`) and runs iteratively on the heap.
     *
     * @throws JsonParseException if the input is malformed, exceeds `maxDepth`, or is not an object.
     */
    fun parseObject(json: String, options: JsonParseOptions = JsonParseOptions()): JMMap =
        parseJsonObjectImpl(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseObject(json: String, maxDepth: Int): JMMap =
        parseJsonObjectImpl(json, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses a JSON string whose top-level value must be a JSON array (`[ ... ]`).
     *
     * Accepts an optional leading UTF-8 BOM (`\uFEFF`) and runs iteratively on the heap.
     *
     * @throws JsonParseException if the input is malformed, exceeds `maxDepth`, or is not an array.
     */
    fun parseArray(json: String, options: JsonParseOptions = JsonParseOptions()): MutableList<Any?> =
        parseJsonArrayImpl(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseArray(json: String, maxDepth: Int): MutableList<Any?> =
        parseJsonArrayImpl(json, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses any valid RFC 8259 JSON value (object, array, string, number, boolean, or `null`).
     *
     * Accepts an optional leading UTF-8 BOM (`\uFEFF`) and runs iteratively on the heap.
     *
     * @throws JsonParseException if the input is malformed or exceeds `maxDepth`.
     */
    fun parseAny(json: String, options: JsonParseOptions = JsonParseOptions()): Any? =
        parseJsonAnyImpl(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseAny(json: String, maxDepth: Int): Any? =
        parseJsonAnyImpl(json, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Serializes any JSON-compatible value (maps, lists, sets, sequences, arrays, primitives,
     * [JsonNumber], or `null`) into a JSON string using an iterative, cycle-safe traversal.
     *
     * Unknown object types fall back to their [toString] representation as JSON strings.
     * Prefer [Double] or [JsonNumber] over [Float] for consistent text across JVM, Native, and JS.
     *
     * @throws IllegalArgumentException if a non-finite [Double]/[Float], circular reference,
     * or excessive nesting depth is encountered.
     */
    fun stringify(value: Any?, pretty: Boolean = false, indent: String = "  "): String =
        serializeJson(value, pretty, indent)

    /**
     * Streams any JSON-compatible value directly into [out] without allocating an intermediate
     * JSON [String], using a hybrid shallow/iterative, cycle-safe traversal.
     *
     * When targeting a [StringBuilder] for large payloads, pass an initial capacity when
     * constructing the builder to avoid buffer reallocations.
     *
     * @throws IllegalArgumentException if a non-finite [Double]/[Float], circular reference,
     * or excessive nesting depth is encountered.
     */
    fun writeTo(
        value: Any?,
        out: Appendable,
        pretty: Boolean = false,
        indent: String = "  "
    ) {
        writeJson(value, out, pretty, indent)
    }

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
     * Follows the JSON [Map]/[List] container model (non-`List` containers such as `Set` or
     * arrays compare via standard `==`, whereas [stringify], [writeTo], and [copy] also accept
     * them as serialization/isolation inputs).
     *
     * Prefer [Double] or [JsonNumber] over [Float]: [Float] values widen to [Double] on JVM/Native
     * (so binary32 `1.1f != 1.1`), whereas Kotlin/JS erases [Float] to a 64-bit JS number.
     */
    fun equals(left: Any?, right: Any?): Boolean = jsonValuesEqual(left, right)

    /**
     * Wraps [value] in a canonical hashable [JsonKey] where numerically equal values
     * (`1`, `1L`, `1.0`, `JsonNumber("1.00")`) share identical `equals` and `hashCode`
     * across JVM, Native, and JS, while strings (`"1"`) remain distinct.
     *
     * Follows the JSON [Map]/[List] container model aligned with [Json.equals].
     * Useful when grouping or deduplicating untyped mixed-numeric values with standard Kotlin:
     * `rows.groupBy { Json.key(it["id"]) }` (recover the original value via `key.value`).
     */
    fun key(value: Any?): JsonKey =
        if (value is JsonKey) value else JsonKey(value, canonicalizeKey(value))

    /**
     * Computes a structural diff between any two JSON values (objects, root arrays, or scalars).
     *
     * - Root array diffs emit real root-list paths (e.g., `"[0].port"`, `"[2]"`).
     * - Incompatible or changed root scalars emit a single [DiffKind.CHANGED] op at `path = ""`.
     *
     * @param listMode List comparison strategy ([ListDiffMode.INDEX] by default, or [ListDiffMode.LCS]).
     * @param matchBy Optional identity extractor for objects inside lists when using [ListDiffMode.LCS].
     */
    fun diff(
        left: Any?,
        right: Any?,
        listMode: ListDiffMode = ListDiffMode.INDEX,
        matchBy: (JsonScope.(JMap) -> Any?)? = null
    ): List<JsonDiff> = diffAny(left, right, listMode, matchBy)

    /**
     * Applies [diffs] to [target] atomically and returns a fresh patched copy without mutating [target].
     *
     * Works on JSON objects, root arrays, and root-level replacements (`path == ""`).
     */
    fun applyDiff(target: Any?, diffs: List<JsonDiff>): Any? = applyDiffAny(target, diffs)

    /** Returns [value] as a [String], or `null` if not a string. */
    fun str(value: Any?): String? = value as? String

    /**
     * Converts [value] to an exact [Int] without wrapping or saturating (supports integral
     * decimals/exponents like `5.00` or `1e2`), or returns `null`.
     */
    fun int(value: Any?): Int? = evalInt(value)

    /**
     * Converts [value] to an exact [Long] without wrapping or saturating (supports integral
     * decimals/exponents within `Long.MIN_VALUE..Long.MAX_VALUE`), or returns `null`.
     */
    fun long(value: Any?): Long? = evalLong(value)

    /** Converts [value] to a finite [Double], or returns `null` if non-numeric or non-finite. */
    fun dbl(value: Any?): Double? = evalDbl(value)

    /** Converts [value] to a lossless [JsonNumber], or returns `null` if non-numeric or non-finite. */
    fun num(value: Any?): JsonNumber? = evalNum(value)

    /** Returns [value] as a [Boolean], or `null` if not a boolean. */
    fun bool(value: Any?): Boolean? = value as? Boolean
}

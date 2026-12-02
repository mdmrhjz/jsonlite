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

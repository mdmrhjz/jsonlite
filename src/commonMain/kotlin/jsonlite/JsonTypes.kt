package jsonlite

/** Read-only representation of a JSON object. */
typealias JMap = Map<String, Any?>

/** Mutable representation of a JSON object. */
typealias JMMap = MutableMap<String, Any?>

/**
 * Lossless representation of a JSON number's exact lexical token.
 *
 * Used automatically when an integer exceeds `Long.MAX_VALUE`, when a decimal overflows
 * `Double`, or for all decimal/exponent numbers under [NumberMode.EXACT].
 *
 * @property raw Valid RFC 8259 JSON number text (e.g., `"19.95"` or `"999999999999999999999999999999"`).
 * @throws IllegalArgumentException if [raw] is not a valid RFC 8259 JSON number.
 */
data class JsonNumber(val raw: String) {
    init {
        require(isValidJsonNumber(raw)) { "Invalid JSON number literal: '$raw'" }
    }

    /** Parses [raw] as an [Int], or returns `null` if decimal or out of range. */
    fun toIntOrNull(): Int? = raw.toIntOrNull()

    /** Parses [raw] as a [Long], or returns `null` if decimal or out of range. */
    fun toLongOrNull(): Long? = raw.toLongOrNull()

    /** Parses [raw] as a finite [Double], or returns `null` on overflow. */
    fun toDoubleOrNull(): Double? = raw.toDoubleOrNull()?.takeIf { it.isFinite() }

    override fun toString(): String = raw
}

/**
 * Controls how [parseJsonObject] and [parseJsonAny] represent parsed JSON numbers.
 */
enum class NumberMode {
    /**
     * Parses integers as `Int` -> `Long` -> [JsonNumber] (no precision loss on huge integers),
     * and decimals as `Double` (falling back to [JsonNumber] if `Double` overflows).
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
 * @property maxDepth Maximum allowed container nesting depth to prevent stack overflow.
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
 * Validates that [s] conforms strictly to RFC 8259 number grammar.
 */
internal fun isValidJsonNumber(s: String): Boolean {
    if (s.isEmpty()) return false
    var i = 0
    val n = s.length

    if (s[i] == '-') {
        i++
        if (i == n) return false
    }

    when (s[i]) {
        '0' -> {
            i++
            if (i < n && s[i] in '0'..'9') return false
        }
        in '1'..'9' -> {
            while (i < n && s[i] in '0'..'9') i++
        }
        else -> return false
    }

    if (i < n && s[i] == '.') {
        i++
        val fracStart = i
        while (i < n && s[i] in '0'..'9') i++
        if (i == fracStart) return false
    }

    if (i < n && (s[i] == 'e' || s[i] == 'E')) {
        i++
        if (i < n && (s[i] == '+' || s[i] == '-')) i++
        val expStart = i
        while (i < n && s[i] in '0'..'9') i++
        if (i == expStart) return false
    }

    return i == n
}

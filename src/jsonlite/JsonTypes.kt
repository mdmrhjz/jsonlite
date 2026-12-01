package jsonlite

/** Read-only representation of a JSON object. */
typealias JMap = Map<String, Any?>

/** Mutable representation of a JSON object. */
typealias JMMap = MutableMap<String, Any?>

/**
 * Thrown when a JSON string violates RFC 8259 syntax or exceeds the nesting limit.
 *
 * @property position Zero-based character index where parsing failed.
 */
class JsonParseException(
    message: String,
    val position: Int
) : IllegalArgumentException("$message (at index $position)")

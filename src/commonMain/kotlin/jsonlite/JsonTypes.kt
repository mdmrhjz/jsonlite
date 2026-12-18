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
 * @property allowDuplicateKeys When `true` (default), later duplicate keys in the same JSON object
 * overwrite earlier ones (last-wins); when `false`, throws [JsonParseException] on duplicate keys
 * within the same object (including escaped equivalents like `"a"` and `"\u0061"` or keys mapped to `null`).
 */
data class JsonParseOptions(
    val maxDepth: Int = 512,
    val numberMode: NumberMode = NumberMode.STANDARD,
    val strictSurrogates: Boolean = true,
    val allowDuplicateKeys: Boolean = true
) {
    companion object {
        /** Default parsing options (`maxDepth = 512`, [NumberMode.STANDARD], strict surrogates, last-wins keys). */
        val DEFAULT: JsonParseOptions = JsonParseOptions()
    }
}

/**
 * Thrown when a JSON input violates RFC 8259 syntax, contains invalid UTF-8 bytes, or exceeds the nesting limit.
 *
 * @property position Zero-based character index (for [String] inputs) or relative byte offset
 * (for [ByteArray] inputs) where parsing failed.
 */
class JsonParseException(
    message: String,
    val position: Int
) : IllegalArgumentException("$message (at index $position)") {
    internal val rawMessage: String = message
}

/**
 * Configuration options for JSON serialization ([Json.stringify], [Json.stringifyToBytes],
 * [Json.writeTo], [Json.writeBytesTo], `toJsonString`, `toJsonBytes`, `writeJsonTo`,
 * `writeJsonBytesTo`, and NDJSON `*Lines*` writers).
 *
 * @property pretty When `true`, formats output with newlines and indentation. Ignored by NDJSON
 * `*Lines*` writers, which always emit compact single-line records.
 * @property indent Indentation unit used per nesting level when [pretty] is `true`.
 * @property sortKeys When `true`, emits object keys in deterministic lexicographical order
 * at every nesting depth (zero overhead when `false`).
 * @property strictTypes When `true`, throws [JsonSerializeException] on unsupported value types
 * (such as custom or `data` classes), non-`String` map keys, or `null` map keys instead of
 * falling back to [toString] or skipping `null` keys.
 */
data class JsonSerializeOptions(
    val pretty: Boolean = false,
    val indent: String = "  ",
    val sortKeys: Boolean = false,
    val strictTypes: Boolean = false
) {
    companion object {
        /** Default compact serialization options (`pretty = false`, `sortKeys = false`, `strictTypes = false`). */
        val DEFAULT: JsonSerializeOptions = JsonSerializeOptions()

        /** Pretty-printed serialization options with 2-space indentation. */
        val PRETTY: JsonSerializeOptions = JsonSerializeOptions(pretty = true)
    }
}

/**
 * Thrown when a value cannot be serialized as valid RFC 8259 JSON (such as a non-finite
 * [Double]/[Float], a circular reference, a structure exceeding [MAX_TRAVERSAL_DEPTH], or an
 * unsupported value or key type when [JsonSerializeOptions.strictTypes] is `true`).
 */
class JsonSerializeException(message: String) : IllegalArgumentException(message)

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
 * Entry point for parsing, building, serializing, streaming, copying, comparing, and diffing JSON.
 *
 * Provides universal operations on arbitrary `Any?` values (objects, root arrays, scalars, and
 * mixed structures). Object- and list-focused operations are also available directly as extensions
 * on [JMap], [JMMap], `List<JMap>`, `MutableList<JMMap>`, and `Sequence<JMap>`.
 */
object Json {
    /**
     * Parses a JSON string whose top-level value must be a JSON object (`{ ... }`).
     *
     * Accepts an optional leading UTF-8 BOM (`\uFEFF`) and handles deep nesting safely.
     *
     * @throws JsonParseException if the input is malformed, exceeds `maxDepth`, or is not an object.
     */
    fun parseObject(json: String, options: JsonParseOptions = JsonParseOptions.DEFAULT): JMMap =
        parseJsonObjectImpl(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseObject(json: String, maxDepth: Int): JMMap =
        parseJsonObjectImpl(json, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses a UTF-8 [ByteArray] whose top-level value must be a JSON object (`{ ... }`) directly
     * without decoding the entire payload into an intermediate [String].
     *
     * Accepts an optional leading 3-byte UTF-8 BOM (`EF BB BF`) and validates all multi-byte UTF-8
     * sequences strictly per RFC 3629.
     *
     * @throws JsonParseException if the input is malformed, contains invalid UTF-8, exceeds `maxDepth`,
     * or is not an object (`position` is a zero-based byte offset).
     */
    fun parseObject(bytes: ByteArray, options: JsonParseOptions = JsonParseOptions.DEFAULT): JMMap =
        parseJsonObjectUtf8Impl(bytes, 0, bytes.size, options)

    /** Convenience overload specifying only [maxDepth] for UTF-8 [ByteArray] inputs. */
    fun parseObject(bytes: ByteArray, maxDepth: Int): JMMap =
        parseJsonObjectUtf8Impl(bytes, 0, bytes.size, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses a UTF-8 [ByteArray] slice `[offset, offset + length)` whose top-level value must be
     * a JSON object (`{ ... }`), ideal for pooled network or I/O buffers without slicing first.
     *
     * @throws IndexOutOfBoundsException if [offset] or [length] are out of range for [bytes].
     * @throws JsonParseException if the slice is malformed, contains invalid UTF-8, exceeds `maxDepth`,
     * or is not an object (`position` is a byte offset relative to [offset]).
     */
    fun parseObject(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): JMMap = parseJsonObjectUtf8Impl(bytes, offset, length, options)

    /**
     * Parses a JSON string as a top-level JSON object, returning `null` if the input is malformed,
     * exceeds `maxDepth`, or is not an object.
     */
    fun parseObjectOrNull(json: String, options: JsonParseOptions = JsonParseOptions.DEFAULT): JMMap? =
        try {
            parseJsonObjectImpl(json, options)
        } catch (_: JsonParseException) {
            null
        }

    /**
     * Parses a UTF-8 [ByteArray] as a top-level JSON object, returning `null` if the input is
     * malformed, contains invalid UTF-8, exceeds `maxDepth`, or is not an object.
     */
    fun parseObjectOrNull(bytes: ByteArray, options: JsonParseOptions = JsonParseOptions.DEFAULT): JMMap? =
        try {
            parseJsonObjectUtf8Impl(bytes, 0, bytes.size, options)
        } catch (_: JsonParseException) {
            null
        }

    /**
     * Parses a UTF-8 [ByteArray] slice `[offset, offset + length)` as a top-level JSON object,
     * returning `null` on [JsonParseException].
     *
     * @throws IndexOutOfBoundsException if [offset] or [length] are out of range for [bytes].
     */
    fun parseObjectOrNull(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): JMMap? = try {
        parseJsonObjectUtf8Impl(bytes, offset, length, options)
    } catch (_: JsonParseException) {
        null
    }

    /**
     * Parses a JSON string whose top-level value must be a JSON array (`[ ... ]`).
     *
     * Accepts an optional leading UTF-8 BOM (`\uFEFF`) and handles deep nesting safely.
     *
     * @throws JsonParseException if the input is malformed, exceeds `maxDepth`, or is not an array.
     */
    fun parseArray(json: String, options: JsonParseOptions = JsonParseOptions.DEFAULT): MutableList<Any?> =
        parseJsonArrayImpl(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseArray(json: String, maxDepth: Int): MutableList<Any?> =
        parseJsonArrayImpl(json, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses a UTF-8 [ByteArray] whose top-level value must be a JSON array (`[ ... ]`) directly
     * without decoding the entire payload into an intermediate [String].
     *
     * @throws JsonParseException if the input is malformed, contains invalid UTF-8, exceeds `maxDepth`,
     * or is not an array (`position` is a zero-based byte offset).
     */
    fun parseArray(bytes: ByteArray, options: JsonParseOptions = JsonParseOptions.DEFAULT): MutableList<Any?> =
        parseJsonArrayUtf8Impl(bytes, 0, bytes.size, options)

    /** Convenience overload specifying only [maxDepth] for UTF-8 [ByteArray] inputs. */
    fun parseArray(bytes: ByteArray, maxDepth: Int): MutableList<Any?> =
        parseJsonArrayUtf8Impl(bytes, 0, bytes.size, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses a UTF-8 [ByteArray] slice `[offset, offset + length)` whose top-level value must be
     * a JSON array (`[ ... ]`), ideal for pooled network or I/O buffers without slicing first.
     *
     * @throws IndexOutOfBoundsException if [offset] or [length] are out of range for [bytes].
     * @throws JsonParseException if the slice is malformed, contains invalid UTF-8, exceeds `maxDepth`,
     * or is not an array (`position` is a byte offset relative to [offset]).
     */
    fun parseArray(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): MutableList<Any?> = parseJsonArrayUtf8Impl(bytes, offset, length, options)

    /**
     * Parses a JSON string as a top-level JSON array, returning `null` if the input is malformed,
     * exceeds `maxDepth`, or is not an array.
     */
    fun parseArrayOrNull(json: String, options: JsonParseOptions = JsonParseOptions.DEFAULT): MutableList<Any?>? =
        try {
            parseJsonArrayImpl(json, options)
        } catch (_: JsonParseException) {
            null
        }

    /**
     * Parses a UTF-8 [ByteArray] as a top-level JSON array, returning `null` if the input is
     * malformed, contains invalid UTF-8, exceeds `maxDepth`, or is not an array.
     */
    fun parseArrayOrNull(bytes: ByteArray, options: JsonParseOptions = JsonParseOptions.DEFAULT): MutableList<Any?>? =
        try {
            parseJsonArrayUtf8Impl(bytes, 0, bytes.size, options)
        } catch (_: JsonParseException) {
            null
        }

    /**
     * Parses a UTF-8 [ByteArray] slice `[offset, offset + length)` as a top-level JSON array,
     * returning `null` on [JsonParseException].
     *
     * @throws IndexOutOfBoundsException if [offset] or [length] are out of range for [bytes].
     */
    fun parseArrayOrNull(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): MutableList<Any?>? = try {
        parseJsonArrayUtf8Impl(bytes, offset, length, options)
    } catch (_: JsonParseException) {
        null
    }

    /**
     * Parses any valid RFC 8259 JSON value (object, array, string, number, boolean, or `null`).
     *
     * Accepts an optional leading UTF-8 BOM (`\uFEFF`) and handles deep nesting safely.
     *
     * @throws JsonParseException if the input is malformed or exceeds `maxDepth`.
     */
    fun parseAny(json: String, options: JsonParseOptions = JsonParseOptions.DEFAULT): Any? =
        parseJsonAnyImpl(json, options)

    /** Convenience overload specifying only [maxDepth]. */
    fun parseAny(json: String, maxDepth: Int): Any? =
        parseJsonAnyImpl(json, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses any valid RFC 8259 JSON value directly from a UTF-8 [ByteArray] without decoding
     * the entire payload into an intermediate [String].
     *
     * @throws JsonParseException if the input is malformed, contains invalid UTF-8, or exceeds `maxDepth`
     * (`position` is a zero-based byte offset).
     */
    fun parseAny(bytes: ByteArray, options: JsonParseOptions = JsonParseOptions.DEFAULT): Any? =
        parseJsonAnyUtf8Impl(bytes, 0, bytes.size, options)

    /** Convenience overload specifying only [maxDepth] for UTF-8 [ByteArray] inputs. */
    fun parseAny(bytes: ByteArray, maxDepth: Int): Any? =
        parseJsonAnyUtf8Impl(bytes, 0, bytes.size, JsonParseOptions(maxDepth = maxDepth))

    /**
     * Parses any valid RFC 8259 JSON value directly from a UTF-8 [ByteArray] slice
     * `[offset, offset + length)`.
     *
     * @throws IndexOutOfBoundsException if [offset] or [length] are out of range for [bytes].
     * @throws JsonParseException if the slice is malformed, contains invalid UTF-8, or exceeds `maxDepth`
     * (`position` is a byte offset relative to [offset]).
     */
    fun parseAny(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Any? = parseJsonAnyUtf8Impl(bytes, offset, length, options)

    /**
     * Lazily parses a sequence of NDJSON / JSON Lines records, skipping blank lines.
     *
     * Each non-blank line is parsed lazily via [parseAny] as the returned [Sequence] is consumed,
     * enabling streaming log/telemetry processing and early short-circuiting with `.take(n)`.
     * Errors include the 1-based line number (counting blank lines) while preserving `position`
     * as the zero-based character offset within that line.
     *
     * @throws JsonParseException when a consumed non-blank line is malformed or exceeds `maxDepth`.
     */
    fun parseLines(
        lines: Sequence<String>,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<Any?> = Sequence { LineSeqNdjsonIterator(lines.iterator(), options, objectsOnly = false) }

    /** Lazily parses newline-delimited JSON (NDJSON / JSON Lines) text, skipping blank lines. */
    fun parseLines(
        ndjson: String,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<Any?> =
        if (ndjson.isEmpty()) emptySequence() else Sequence { StringNdjsonIterator(ndjson, options, objectsOnly = false) }

    /**
     * Lazily parses UTF-8 NDJSON / JSON Lines bytes directly without decoding the entire payload
     * into an intermediate [String], skipping blank lines.
     *
     * Handles `'\n'`, `'\r\n'`, and `'\r'` line endings and an optional leading UTF-8 BOM on line 1.
     * Errors include the 1-based line number (counting blank lines) while preserving `position` as
     * the zero-based byte offset within that line.
     *
     * @throws JsonParseException when a consumed non-blank line is malformed, contains invalid UTF-8,
     * or exceeds `maxDepth`.
     */
    fun parseLines(
        bytes: ByteArray,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<Any?> = parseLines(bytes, 0, bytes.size, options)

    /**
     * Lazily parses a UTF-8 NDJSON / JSON Lines [ByteArray] slice `[offset, offset + length)`
     * directly without copying or decoding the full payload, skipping blank lines.
     *
     * @throws IndexOutOfBoundsException eagerly if [offset] or [length] are out of range for [bytes].
     * @throws JsonParseException when a consumed non-blank line is malformed, contains invalid UTF-8,
     * or exceeds `maxDepth`.
     */
    fun parseLines(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<Any?> {
        checkByteSliceBounds(bytes, offset, length)
        if (length == 0) return emptySequence()
        val end = offset + length
        return Sequence { Utf8NdjsonIterator(bytes, offset, end, options, objectsOnly = false) }
    }

    /**
     * Lazily parses a sequence of NDJSON / JSON Lines records where every non-blank line must be
     * a JSON object (`{ ... }`), skipping blank lines.
     *
     * Errors include the 1-based line number (counting blank lines) while preserving `position`
     * as the zero-based character offset within that line.
     *
     * @throws JsonParseException when a consumed non-blank line is malformed, exceeds `maxDepth`,
     * or is not a JSON object.
     */
    fun parseObjectLines(
        lines: Sequence<String>,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<JMMap> = Sequence { LineSeqNdjsonIterator(lines.iterator(), options, objectsOnly = true) }

    /**
     * Lazily parses newline-delimited JSON object (NDJSON / JSON Lines) text, skipping blank lines.
     */
    fun parseObjectLines(
        ndjson: String,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<JMMap> =
        if (ndjson.isEmpty()) emptySequence() else Sequence { StringNdjsonIterator(ndjson, options, objectsOnly = true) }

    /**
     * Lazily parses UTF-8 NDJSON / JSON Lines bytes where every non-blank line must be a JSON
     * object (`{ ... }`), directly without decoding the entire payload into a [String].
     *
     * @throws JsonParseException when a consumed non-blank line is malformed, contains invalid UTF-8,
     * exceeds `maxDepth`, or is not a JSON object.
     */
    fun parseObjectLines(
        bytes: ByteArray,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<JMMap> = parseObjectLines(bytes, 0, bytes.size, options)

    /**
     * Lazily parses a UTF-8 NDJSON / JSON Lines [ByteArray] slice `[offset, offset + length)`
     * where every non-blank line must be a JSON object (`{ ... }`), skipping blank lines.
     *
     * @throws IndexOutOfBoundsException eagerly if [offset] or [length] are out of range for [bytes].
     * @throws JsonParseException when a consumed non-blank line is malformed, contains invalid UTF-8,
     * exceeds `maxDepth`, or is not a JSON object.
     */
    fun parseObjectLines(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        options: JsonParseOptions = JsonParseOptions.DEFAULT
    ): Sequence<JMMap> {
        checkByteSliceBounds(bytes, offset, length)
        if (length == 0) return emptySequence()
        val end = offset + length
        return Sequence { Utf8NdjsonIterator(bytes, offset, end, options, objectsOnly = true) }
    }

    /**
     * Serializes any JSON-compatible value (maps, lists, sets, sequences, arrays, primitives,
     * [JsonNumber], or `null`) into a JSON string with stack-safe and cycle-safe traversal.
     *
     * By default (`strictTypes = false`), unknown object types fall back to their [toString]
     * representation as JSON strings and `null` map keys are skipped. Set
     * `JsonSerializeOptions(strictTypes = true)` to throw [JsonSerializeException] instead.
     * Prefer [Double] or [JsonNumber] over [Float] for consistent text across JVM, Native, and JS.
     *
     * @param options Formatting, key-ordering, and type-strictness options.
     * @throws JsonSerializeException if a non-finite [Double]/[Float], circular reference,
     * [MAX_TRAVERSAL_DEPTH] overflow, or unsupported value/key in strict mode is encountered.
     */
    fun stringify(
        value: Any?,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ): String = serializeJson(value, options)

    /**
     * Serializes any JSON-compatible value directly into UTF-8 JSON bytes.
     *
     * Produces output byte-for-byte identical to `Json.stringify(value, options).encodeToByteArray()`.
     *
     * @param options Formatting, key-ordering, and type-strictness options.
     * @throws JsonSerializeException if a non-finite [Double]/[Float], circular reference,
     * [MAX_TRAVERSAL_DEPTH] overflow, or unsupported value/key in strict mode is encountered.
     */
    fun stringifyToBytes(
        value: Any?,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ): ByteArray = serializeJsonToUtf8Bytes(value, options)

    /**
     * Streams any JSON-compatible value directly into [out] as UTF-8 chunks (up to 4 KB per callback)
     * using a single reused scratch buffer, without buffering the full payload in memory.
     *
     * **Buffer ownership:** The [ByteArray] passed to [out] is reused across flushes; consume or copy
     * `bytes[offset until offset + length]` synchronously and do not retain a reference to `bytes`.
     * Chunks are emitted incrementally; a mid-stream [JsonSerializeException] may leave partial output
     * emitted (use [stringifyToBytes] for atomic output).
     *
     * @param options Formatting, key-ordering, and type-strictness options.
     * @param out Sink callback receiving `(bytes, offset, length)` UTF-8 chunks.
     * @throws JsonSerializeException if a non-finite [Double]/[Float], circular reference,
     * [MAX_TRAVERSAL_DEPTH] overflow, or unsupported value/key in strict mode is encountered.
     */
    fun writeBytesTo(
        value: Any?,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
        out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
    ) {
        writeJsonToUtf8Sink(value, options, out)
    }

    /**
     * Streams any JSON-compatible value directly into [out] without buffering a full JSON [String].
     *
     * When targeting a [StringBuilder] for large payloads, pass an initial capacity when
     * constructing the builder to avoid buffer reallocations. Output is flushed incrementally; a
     * mid-stream [JsonSerializeException] may leave partial output written (use [stringify] for atomic output).
     *
     * @param options Formatting, key-ordering, and type-strictness options.
     * @throws JsonSerializeException if a non-finite [Double]/[Float], circular reference,
     * [MAX_TRAVERSAL_DEPTH] overflow, or unsupported value/key in strict mode is encountered.
     */
    fun writeTo(
        value: Any?,
        out: Appendable,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ) {
        writeJson(value, out, options)
    }

    /**
     * Serializes a sequence of arbitrary JSON values as compact NDJSON / JSON Lines separated by
     * `'\n'` (without a trailing newline).
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent`
     * are ignored while `options.sortKeys` and `options.strictTypes` are honored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun stringifyLines(
        values: Sequence<Any?>,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ): String = serializeJsonLines(values.iterator(), options)

    /**
     * Serializes an iterable of arbitrary JSON values as compact NDJSON / JSON Lines separated by
     * `'\n'` (without a trailing newline).
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent`
     * are ignored while `options.sortKeys` and `options.strictTypes` are honored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun stringifyLines(
        values: Iterable<Any?>,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ): String = serializeJsonLines(values.iterator(), options)

    /**
     * Streams a sequence of arbitrary JSON values directly into [out] as compact NDJSON / JSON Lines
     * separated by `'\n'` (without a trailing newline), reusing a single internal buffer across all records.
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun writeLinesTo(
        values: Sequence<Any?>,
        out: Appendable,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ) {
        writeJsonLines(values.iterator(), out, options)
    }

    /**
     * Streams an iterable of arbitrary JSON values directly into [out] as compact NDJSON / JSON Lines
     * separated by `'\n'` (without a trailing newline), reusing a single internal buffer across all records.
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun writeLinesTo(
        values: Iterable<Any?>,
        out: Appendable,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ) {
        writeJsonLines(values.iterator(), out, options)
    }

    /**
     * Serializes a sequence of arbitrary JSON values directly into UTF-8 NDJSON / JSON Lines bytes
     * separated by `'\n'` (without a trailing newline) without building an intermediate [String].
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun stringifyLinesToBytes(
        values: Sequence<Any?>,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ): ByteArray = serializeJsonLinesToUtf8Bytes(values.iterator(), options)

    /**
     * Serializes an iterable of arbitrary JSON values directly into UTF-8 NDJSON / JSON Lines bytes
     * separated by `'\n'` (without a trailing newline) without building an intermediate [String].
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun stringifyLinesToBytes(
        values: Iterable<Any?>,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
    ): ByteArray = serializeJsonLinesToUtf8Bytes(values.iterator(), options)

    /**
     * Streams a sequence of arbitrary JSON values directly into [out] as compact UTF-8 NDJSON /
     * JSON Lines separated by `'\n'` (without a trailing newline) using a single reused 4 KB buffer.
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun writeLinesBytesTo(
        values: Sequence<Any?>,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
        out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
    ) {
        writeJsonLinesToUtf8Sink(values.iterator(), options, out)
    }

    /**
     * Streams an iterable of arbitrary JSON values directly into [out] as compact UTF-8 NDJSON /
     * JSON Lines separated by `'\n'` (without a trailing newline) using a single reused 4 KB buffer.
     *
     * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
     *
     * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
     */
    fun writeLinesBytesTo(
        values: Iterable<Any?>,
        options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT,
        out: (bytes: ByteArray, offset: Int, length: Int) -> Unit
    ) {
        writeJsonLinesToUtf8Sink(values.iterator(), options, out)
    }

    /**
     * Builds a mutable JSON object ([JMMap]) using path-based assignments.
     *
     * Nested objects and arrays are created automatically from path segments. Entries can be added
     * with `put` / `putIfNotNull` or the infix shorthands `set` / `setIfNotNull`, using either
     * `String` paths or compiled [JsonPath] instances. [JsonObjectBuilder] also implements
     * [JsonScope] for querying untyped JSON values directly inside [block].
     *
     * ```kotlin
     * val config = Json.buildObject {
     *     "service" set "gateway"
     *     "tls.minVersion" set "1.3"
     *     putIfNotNull("region", region)
     * }
     * ```
     *
     * Also available as top-level [buildJsonObject].
     *
     * @param deepCopy When `true`, deeply copies every assigned value via [Json.copy] so nested
     * containers never share state with existing documents. Defaults to `false`.
     * @return A newly constructed mutable JSON object preserving insertion order.
     */
    inline fun buildObject(
        deepCopy: Boolean = false,
        block: JsonObjectBuilder.() -> Unit
    ): JMMap {
        val builder = JsonObjectBuilder(deepCopy)
        builder.block()
        return builder.build()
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

private fun checkByteSliceBounds(bytes: ByteArray, offset: Int, length: Int) {
    if (offset < 0 || length < 0 || offset > bytes.size - length) {
        throw IndexOutOfBoundsException(
            "Invalid ByteArray slice: offset=$offset, length=$length for size=${bytes.size}"
        )
    }
}

private class LineSeqNdjsonIterator<T>(
    private val lineIter: Iterator<String>,
    private val options: JsonParseOptions,
    private val objectsOnly: Boolean
) : Iterator<T> {
    private var lineNumber = 0
    private var hasBuffered = false
    private var bufferedValue: Any? = null
    private var done = false

    private fun advance(): Boolean {
        if (done) return false
        while (lineIter.hasNext()) {
            val line = lineIter.next()
            lineNumber++
            if (isBlankJsonLine(line, 0, line.length, allowLeadingBom = lineNumber == 1)) continue
            bufferedValue = try {
                if (objectsOnly) parseJsonObjectImpl(line, options) else parseJsonAnyImpl(line, options)
            } catch (e: JsonParseException) {
                throw JsonParseException("Line $lineNumber: ${e.rawMessage}", e.position)
            }
            hasBuffered = true
            return true
        }
        done = true
        return false
    }

    override fun hasNext(): Boolean = hasBuffered || advance()

    @Suppress("UNCHECKED_CAST")
    override fun next(): T {
        if (!hasBuffered && !advance()) throw NoSuchElementException()
        hasBuffered = false
        val value = bufferedValue
        bufferedValue = null
        return value as T
    }
}

private class StringNdjsonIterator<T>(
    private val ndjson: String,
    private val options: JsonParseOptions,
    private val objectsOnly: Boolean
) : Iterator<T> {
    private val len = ndjson.length
    private var pos = 0
    private var lineNumber = 0
    private var hasBuffered = false
    private var bufferedValue: Any? = null
    private var done = false

    private fun advance(): Boolean {
        if (done) return false
        while (pos < len) {
            val lineStart = pos
            while (pos < len) {
                val ch = ndjson[pos]
                if (ch == '\n' || ch == '\r') break
                pos++
            }
            val lineEnd = pos
            if (pos < len) {
                val delim = ndjson[pos++]
                if (delim == '\r' && pos < len && ndjson[pos] == '\n') {
                    pos++
                }
            }
            lineNumber++
            if (isBlankJsonLine(ndjson, lineStart, lineEnd, allowLeadingBom = lineNumber == 1)) continue
            val line = if (lineStart == 0 && lineEnd == len) ndjson else ndjson.substring(lineStart, lineEnd)
            bufferedValue = try {
                if (objectsOnly) parseJsonObjectImpl(line, options) else parseJsonAnyImpl(line, options)
            } catch (e: JsonParseException) {
                throw JsonParseException("Line $lineNumber: ${e.rawMessage}", e.position)
            }
            hasBuffered = true
            return true
        }
        done = true
        return false
    }

    override fun hasNext(): Boolean = hasBuffered || advance()

    @Suppress("UNCHECKED_CAST")
    override fun next(): T {
        if (!hasBuffered && !advance()) throw NoSuchElementException()
        hasBuffered = false
        val value = bufferedValue
        bufferedValue = null
        return value as T
    }
}

private class Utf8NdjsonIterator<T>(
    private val bytes: ByteArray,
    offset: Int,
    private val end: Int,
    private val options: JsonParseOptions,
    private val objectsOnly: Boolean
) : Iterator<T> {
    private var pos = offset
    private var lineNumber = 0
    private var hasBuffered = false
    private var bufferedValue: Any? = null
    private var done = false

    private fun advance(): Boolean {
        if (done) return false
        while (pos < end) {
            val lineStart = pos
            while (pos < end) {
                val b = bytes[pos].toInt()
                if (b == 0x0A || b == 0x0D) break
                pos++
            }
            val lineEnd = pos
            if (pos < end) {
                val delim = bytes[pos++].toInt()
                if (delim == 0x0D && pos < end && bytes[pos].toInt() == 0x0A) {
                    pos++
                }
            }
            lineNumber++
            if (isBlankUtf8Line(bytes, lineStart, lineEnd, allowLeadingBom = lineNumber == 1)) continue
            bufferedValue = try {
                if (objectsOnly) {
                    parseJsonObjectUtf8Impl(bytes, lineStart, lineEnd - lineStart, options)
                } else {
                    parseJsonAnyUtf8Impl(bytes, lineStart, lineEnd - lineStart, options)
                }
            } catch (e: JsonParseException) {
                throw JsonParseException("Line $lineNumber: ${e.rawMessage}", e.position)
            }
            hasBuffered = true
            return true
        }
        done = true
        return false
    }

    override fun hasNext(): Boolean = hasBuffered || advance()

    @Suppress("UNCHECKED_CAST")
    override fun next(): T {
        if (!hasBuffered && !advance()) throw NoSuchElementException()
        hasBuffered = false
        val value = bufferedValue
        bufferedValue = null
        return value as T
    }
}

private fun isBlankJsonLine(
    line: String,
    start: Int,
    end: Int,
    allowLeadingBom: Boolean
): Boolean {
    var i = if (allowLeadingBom && start < end && line[start] == '\uFEFF') start + 1 else start
    while (i < end) {
        val ch = line[i]
        if (ch != ' ' && ch != '\t' && ch != '\r' && ch != '\n') return false
        i++
    }
    return true
}

private fun isBlankUtf8Line(
    bytes: ByteArray,
    start: Int,
    end: Int,
    allowLeadingBom: Boolean
): Boolean {
    var i = if (
        allowLeadingBom &&
        start + 3 <= end &&
        bytes[start] == 0xEF.toByte() &&
        bytes[start + 1] == 0xBB.toByte() &&
        bytes[start + 2] == 0xBF.toByte()
    ) {
        start + 3
    } else {
        start
    }
    while (i < end) {
        val b = bytes[i].toInt()
        if (b != 0x20 && b != 0x09 && b != 0x0D && b != 0x0A) return false
        i++
    }
    return true
}

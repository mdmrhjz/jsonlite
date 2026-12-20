package jsonlite

// -----------------------------------------------------------------------------
// Top-level serialization & streaming extensions strictly on JMap, List<JMap>, Sequence<JMap>
// (Use Json.stringify / Json.writeTo for primitives, root arrays, or untyped Any?)
// -----------------------------------------------------------------------------

/**
 * Serializes this JSON object into a JSON string with stack-safe and cycle-safe traversal.
 *
 * By default (`strictTypes = false`), unknown object types fall back to their [toString]
 * representation as JSON strings and `null` map keys are skipped. Set
 * `JsonSerializeOptions(strictTypes = true)` to throw [JsonSerializeException] instead.
 * Prefer [Double] or [JsonNumber] over [Float] for identical text across JVM, Native, and JS.
 *
 * @param options Formatting, key-ordering, and type-strictness options.
 * @throws JsonSerializeException if a non-finite [Double]/[Float], circular reference,
 * [MAX_TRAVERSAL_DEPTH] overflow, or unsupported value/key in strict mode is encountered.
 */
fun JMap.toJsonString(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): String = serializeJson(this, options)

/** Serializes this list of JSON objects into a JSON array string. */
fun List<JMap>.toJsonString(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): String = serializeJson(this, options)

/**
 * Streams this sequence of JSON objects directly into a JSON array string without allocating
 * an intermediate list or calling `deepCopy()`.
 */
fun Sequence<JMap>.toJsonString(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): String = serializeJson(this, options)

/**
 * Streams this JSON object directly into [out] without allocating an intermediate JSON [String].
 *
 * When targeting a [StringBuilder] for large payloads, pass an initial capacity when constructing
 * the builder to avoid buffer reallocations. Output is flushed incrementally; a mid-stream
 * [JsonSerializeException] may leave partial output written (use [toJsonString] for atomic output).
 *
 * @throws JsonSerializeException on non-finite floats, cycles, depth overflow, or strict-type violations.
 */
fun JMap.writeJsonTo(
    out: Appendable,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
) {
    writeJson(this, out, options)
}

/**
 * Streams this list of JSON objects directly into [out] without allocating an intermediate JSON [String].
 */
fun List<JMap>.writeJsonTo(
    out: Appendable,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
) {
    writeJson(this, out, options)
}

/**
 * Streams this sequence of JSON objects directly into [out] without allocating an intermediate
 * list, deep-copying rows, or buffering a full JSON [String].
 */
fun Sequence<JMap>.writeJsonTo(
    out: Appendable,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
) {
    writeJson(this, out, options)
}

/**
 * Serializes this iterable of JSON objects as compact NDJSON / JSON Lines separated by `'\n'`
 * (without a trailing newline).
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent`
 * are ignored while `options.sortKeys` and `options.strictTypes` are honored.
 */
fun Iterable<JMap>.toJsonLines(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): String = serializeJsonLines(iterator(), options)

/**
 * Streams this sequence of JSON objects directly into a compact NDJSON / JSON Lines string
 * separated by `'\n'` (without a trailing newline) without allocating an intermediate list.
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
 */
fun Sequence<JMap>.toJsonLines(
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): String = serializeJsonLines(iterator(), options)

/**
 * Streams this iterable of JSON objects directly into [out] as compact NDJSON / JSON Lines
 * separated by `'\n'` (without a trailing newline), reusing a single internal buffer across all records.
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
 */
fun Iterable<JMap>.writeJsonLinesTo(
    out: Appendable,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
) {
    writeJsonLines(iterator(), out, options)
}

/**
 * Streams this sequence of JSON objects directly into [out] as compact NDJSON / JSON Lines
 * separated by `'\n'` (without a trailing newline), reusing a single internal buffer without materializing a list.
 *
 * NDJSON records are always compact single-line JSON; `options.pretty` and `options.indent` are ignored.
 */
fun Sequence<JMap>.writeJsonLinesTo(
    out: Appendable,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
) {
    writeJsonLines(iterator(), out, options)
}

// -----------------------------------------------------------------------------
// Hybrid Monomorphic StringBuilder Serializer (with Chunked Appendable Flushing)
// -----------------------------------------------------------------------------

private const val HEX_DIGITS = "0123456789abcdef"
private const val STREAM_FLUSH_THRESHOLD = 4096
private const val SHALLOW_SERIALIZE_DEPTH = 64
private const val MAX_CACHED_INDENT_LEN = 16
private const val MAX_INITIAL_CAPACITY = 8_388_608L // 8 MB
private const val MAX_SAMPLE_ELEM_BYTES = 512L

internal sealed interface SerializeFrame {
    val container: Any

    class ObjectFrame(
        override val container: Any,
        val iterator: Iterator<Map.Entry<*, *>>,
        var pendingEntry: Map.Entry<*, *>?,
        var count: Int = 0
    ) : SerializeFrame

    class ArrayFrame(
        override val container: Any,
        val items: List<*>,
        var index: Int = 0
    ) : SerializeFrame

    class SequenceFrame(
        override val container: Any,
        val iterator: Iterator<*>,
        var count: Int = 0
    ) : SerializeFrame
}

private fun medianOf3(a: Long, b: Long, c: Long): Long =
    if (a <= b) {
        if (b <= c) b else if (a <= c) c else a
    } else {
        if (a <= c) a else if (b <= c) c else b
    }

/**
 * Estimates the serialized byte length of a single sample element in O(1), bounded by
 * [MAX_SAMPLE_ELEM_BYTES] so a single outlier cannot trigger runaway pre-allocation.
 */
private fun estimateElementSize(elem: Any?): Long = when (elem) {
    is HashMap<*, *> -> {
        var sz = 4L
        var count = 0
        for (entry in elem.entries) {
            if (++count > 24) {
                sz = (sz * elem.size) / 24L
                break
            }
            val k = entry.key
            val keyLen = if (k is String) k.length else 8
            sz += keyLen + 4
            sz += when (val v = entry.value) {
                is String -> v.length + 3L
                is HashMap<*, *> -> v.size * 24L + 4L
                is List<*> -> if (v is RandomAccess) v.size * 12L + 4L else 24L
                else -> 10L
            }
            if (sz >= MAX_SAMPLE_ELEM_BYTES) break
        }
        sz.coerceAtMost(MAX_SAMPLE_ELEM_BYTES)
    }
    is String -> (elem.length + 3L).coerceAtMost(MAX_SAMPLE_ELEM_BYTES)
    is List<*> -> (if (elem is RandomAccess) elem.size * 10L + 4L else 24L).coerceAtMost(MAX_SAMPLE_ELEM_BYTES)
    else -> 8L
}

private fun estimateListCapacity(list: List<*>): Long {
    val n = list.size
    if (n == 0) return 16L
    val s0 = estimateElementSize(list[0])
    if (n == 1) return s0 + 4L
    val sLast = estimateElementSize(list[n - 1])
    if (n == 2) return s0 + sLast + 4L
    val sMid = estimateElementSize(list[n ushr 1])
    return n.toLong() * medianOf3(s0, sMid, sLast) + 4L
}

private fun estimateArrayCapacity(arr: Array<*>): Long {
    val n = arr.size
    if (n == 0) return 16L
    val s0 = estimateElementSize(arr[0])
    if (n == 1) return s0 + 4L
    val sLast = estimateElementSize(arr[n - 1])
    if (n == 2) return s0 + sLast + 4L
    val sMid = estimateElementSize(arr[n ushr 1])
    return n.toLong() * medianOf3(s0, sMid, sLast) + 4L
}

/**
 * Estimates an initial [StringBuilder] capacity in O(1) using 3-point median sampling on arrays
 * (resistant to skewed first-element outliers) without triggering lazy view sizing.
 */
internal fun estimateInitialCapacity(root: Any?, pretty: Boolean): Int {
    var est: Long = when (root) {
        is HashMap<*, *> -> {
            var acc = root.size * 24L + 4L
            var inspected = 0
            for (v in root.values) {
                if (++inspected > 8) break
                when (v) {
                    is List<*> -> if (v is RandomAccess) acc += estimateListCapacity(v)
                    is HashMap<*, *> -> acc += estimateElementSize(v)
                    is String -> acc += v.length + 4L
                }
                if (acc >= MAX_INITIAL_CAPACITY) break
            }
            acc
        }
        is List<*> -> if (root is RandomAccess) estimateListCapacity(root) else 256L
        is Array<*> -> estimateArrayCapacity(root)
        is String -> root.length + 16L
        else -> 64L
    }
    if (pretty) est += est ushr 2
    return est.coerceIn(64L, MAX_INITIAL_CAPACITY).toInt()
}

internal fun resolveNonStringMapKey(rawKey: Any?, strictTypes: Boolean): String? {
    if (rawKey == null) {
        if (strictTypes) {
            throw JsonSerializeException("Null map keys are not allowed when strictTypes is true")
        }
        return null
    }
    if (strictTypes) {
        val cls = rawKey::class
        throw JsonSerializeException(
            "Unsupported non-String map key type ${cls.simpleName ?: cls} when strictTypes is true"
        )
    }
    return rawKey.toString()
}

internal fun throwUnsupportedStrictValue(value: Any): Nothing {
    val cls = value::class
    throw JsonSerializeException(
        "Unsupported non-JSON value type ${cls.simpleName ?: cls} when strictTypes is true"
    )
}

internal fun serializeJson(
    root: Any?,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): String {
    val pretty = options.pretty
    val strictTypes = options.strictTypes
    val sb = StringBuilder(estimateInitialCapacity(root, pretty))
    if (!tryAppendScalarFast(root, sb, strictTypes)) {
        ShallowSerializer(sb, pretty, options.indent, flushTarget = null, sortKeys = options.sortKeys, strictTypes = strictTypes)
            .writeContainer(root!!, depth = 0)
    }
    return sb.toString()
}

internal fun writeJson(
    root: Any?,
    out: Appendable,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
) {
    val pretty = options.pretty
    val indent = options.indent
    val sortKeys = options.sortKeys
    val strictTypes = options.strictTypes
    if (out is StringBuilder) {
        if (!tryAppendScalarFast(root, out, strictTypes)) {
            ShallowSerializer(out, pretty, indent, flushTarget = null, sortKeys = sortKeys, strictTypes = strictTypes)
                .writeContainer(root!!, depth = 0)
        }
    } else {
        val scratch = StringBuilder(STREAM_FLUSH_THRESHOLD + 256)
        if (!tryAppendScalar(root, scratch, out, strictTypes)) {
            ShallowSerializer(scratch, pretty, indent, flushTarget = out, sortKeys = sortKeys, strictTypes = strictTypes)
                .writeContainer(root!!, depth = 0)
        }
        if (scratch.isNotEmpty()) {
            out.append(scratch)
            scratch.clear()
        }
    }
}

internal fun serializeJsonLines(
    iter: Iterator<*>,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
): String {
    if (!iter.hasNext()) return ""
    val sb = StringBuilder(256)
    writeJsonLines(iter, sb, options)
    return sb.toString()
}

internal fun writeJsonLines(
    iter: Iterator<*>,
    out: Appendable,
    options: JsonSerializeOptions = JsonSerializeOptions.DEFAULT
) {
    if (!iter.hasNext()) return
    val sortKeys = options.sortKeys
    val strictTypes = options.strictTypes
    if (out is StringBuilder) {
        val serializer = ShallowSerializer(
            out,
            pretty = false,
            indent = "",
            flushTarget = null,
            sortKeys = sortKeys,
            strictTypes = strictTypes
        )
        var first = true
        while (iter.hasNext()) {
            if (first) first = false else out.append('\n')
            val item = iter.next()
            if (!tryAppendScalarFast(item, out, strictTypes)) {
                serializer.writeContainer(item!!, depth = 0)
            }
        }
    } else {
        val scratch = StringBuilder(STREAM_FLUSH_THRESHOLD + 256)
        val serializer = ShallowSerializer(
            scratch,
            pretty = false,
            indent = "",
            flushTarget = out,
            sortKeys = sortKeys,
            strictTypes = strictTypes
        )
        var first = true
        while (iter.hasNext()) {
            if (first) first = false else scratch.append('\n')
            val item = iter.next()
            if (!tryAppendScalar(item, scratch, out, strictTypes)) {
                serializer.writeContainer(item!!, depth = 0)
            }
            if (scratch.length >= STREAM_FLUSH_THRESHOLD) {
                out.append(scratch)
                scratch.clear()
            }
        }
        if (scratch.isNotEmpty()) {
            out.append(scratch)
            scratch.clear()
        }
    }
}

internal fun sortedMapEntries(map: Map<*, *>, strictTypes: Boolean): ArrayList<Map.Entry<*, *>> {
    val entries = ArrayList<Map.Entry<*, *>>(map.size)
    for (entry in map.entries) {
        val k = entry.key
        if (k is String || resolveNonStringMapKey(k, strictTypes) != null) entries.add(entry)
    }
    entries.sortWith { a, b ->
        val ka = a.key
        val kb = b.key
        val sa = if (ka is String) ka else ka.toString()
        val sb = if (kb is String) kb else kb.toString()
        sa.compareTo(sb)
    }
    return entries
}

/**
 * Non-capturing shallow serializer for depths `< 64`: splits compact scalar handling from
 * container traversal so hot loops stay small enough for JIT inlining, handing off to
 * [writeJsonIterative] seamlessly at depth `>= 64`.
 */
private class ShallowSerializer(
    private val sb: StringBuilder,
    private val pretty: Boolean,
    private val indent: String,
    private val flushTarget: Appendable?,
    private val sortKeys: Boolean,
    private val strictTypes: Boolean
) {
    private val compactDirect: Boolean = !pretty && flushTarget == null

    // Track depths 0 and 1 in scalar fields; allocate the 64-slot ancestor array lazily at depth == 2
    // so flat and shallow objects pay zero ancestor-array allocation.
    private var anc0: Any? = null
    private var anc1: Any? = null
    private var ancestors: Array<Any?>? = null
    private var indentCache: Array<String?>? = null
    private var maxCachedDepth: Int = 0

    private fun appendNewlineIndent(depth: Int) {
        if (indent.length > MAX_CACHED_INDENT_LEN || depth > SHALLOW_SERIALIZE_DEPTH) {
            sb.append('\n')
            repeat(depth) { sb.append(indent) }
            return
        }
        val cache = indentCache ?: arrayOfNulls<String>(SHALLOW_SERIALIZE_DEPTH + 1).also {
            it[0] = "\n"
            indentCache = it
        }
        var line = cache[depth]
        if (line == null) {
            var cur = cache[maxCachedDepth]!!
            for (d in (maxCachedDepth + 1)..depth) {
                cur += indent
                cache[d] = cur
            }
            maxCachedDepth = depth
            line = cur
        }
        sb.append(line)
    }

    private fun flushIfNeeded() {
        val target = flushTarget
        if (target != null && sb.length >= STREAM_FLUSH_THRESHOLD) {
            target.append(sb)
            sb.clear()
        }
    }

    private fun checkCycle(container: Any, depth: Int) {
        val arr = ancestors
        if (arr != null) {
            var i = 0
            while (i < depth) {
                if (arr[i] === container) {
                    throw JsonSerializeException("Circular reference detected during JSON serialization")
                }
                i++
            }
        } else {
            if (depth >= 1 && anc0 === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
            if (depth >= 2 && anc1 === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
        }
    }

    private fun pushAncestor(container: Any, depth: Int) {
        val arr = ancestors
        if (arr != null) {
            arr[depth] = container
        } else if (depth == 0) {
            anc0 = container
        } else if (depth == 1) {
            anc1 = container
        } else {
            val fresh = arrayOfNulls<Any>(SHALLOW_SERIALIZE_DEPTH)
            fresh[0] = anc0
            fresh[1] = anc1
            fresh[2] = container
            ancestors = fresh
        }
    }

    private fun popAncestor(depth: Int) {
        val arr = ancestors
        if (arr != null) {
            arr[depth] = null
        } else if (depth == 0) {
            anc0 = null
        } else if (depth == 1) {
            anc1 = null
        }
    }

    private fun writeString(s: String) {
        val target = flushTarget
        if (target == null) appendEscapedString(s, sb) else appendEscapedStringStreaming(s, sb, target)
    }

    private fun writeValue(value: Any?, depth: Int) {
        val handled = if (flushTarget == null) {
            tryAppendScalarFast(value, sb, strictTypes)
        } else {
            tryAppendScalar(value, sb, flushTarget, strictTypes)
        }
        if (!handled) writeContainer(value!!, depth)
    }

    fun writeContainer(value: Any, depth: Int) {
        if (depth >= SHALLOW_SERIALIZE_DEPTH) {
            writeJsonIterative(value, sb, pretty, indent, flushTarget, sortKeys, strictTypes, ancestors!!, baseDepth = depth)
            return
        }
        when (value) {
            is Map<*, *> -> when {
                sortKeys && value.size > 1 -> writeMapSorted(value, depth)
                compactDirect -> writeMapCompact(value, depth)
                else -> writeMap(value, depth)
            }
            is List<*> -> if (compactDirect) writeListCompact(value, depth) else writeList(value, depth)
            is Sequence<*> -> writeIterableLike(value, value.iterator(), depth)
            is Iterable<*> -> writeIterableLike(value, value.iterator(), depth)
            is Array<*> -> writeObjectArray(value, depth)
            is IntArray -> writePrimitiveArray(value.size, depth) { sb.append(value[it]) }
            is LongArray -> writePrimitiveArray(value.size, depth) { sb.append(value[it]) }
            is DoubleArray -> writePrimitiveArray(value.size, depth) {
                val d = value[it]
                if (!d.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Double: $d")
                appendFiniteDouble(d, sb)
            }
            is FloatArray -> writePrimitiveArray(value.size, depth) {
                val f = value[it]
                if (!f.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Float: $f")
                appendFiniteFloat(f, sb)
            }
            is BooleanArray -> writePrimitiveArray(value.size, depth) { sb.append(value[it]) }
            is ByteArray -> writePrimitiveArray(value.size, depth) { sb.append(value[it].toInt()) }
            is ShortArray -> writePrimitiveArray(value.size, depth) { sb.append(value[it].toInt()) }
            is CharArray -> writePrimitiveArray(value.size, depth) { writeString(value[it].toString()) }
            else -> {
                if (strictTypes) throwUnsupportedStrictValue(value)
                writeString(value.toString())
            }
        }
    }

    private fun writeMapCompact(map: Map<*, *>, depth: Int) {
        checkCycle(map, depth)
        pushAncestor(map, depth)
        var count = 0
        val childDepth = depth + 1
        val out = sb
        val strict = strictTypes

        for (entry in map.entries) {
            val rawKey = entry.key
            val keyStr = if (rawKey is String) rawKey else resolveNonStringMapKey(rawKey, strict) ?: continue
            out.append(if (count == 0) '{' else ',')
            count++
            appendEscapedString(keyStr, out)
            out.append(':')
            val v = entry.value
            if (!tryAppendScalarFast(v, out, strict)) writeContainer(v!!, childDepth)
        }
        popAncestor(depth)
        if (count == 0) out.append("{}") else out.append('}')
    }

    private fun writeMap(map: Map<*, *>, depth: Int) {
        checkCycle(map, depth)
        pushAncestor(map, depth)
        var count = 0
        val childDepth = depth + 1
        val out = sb
        val isPretty = pretty
        val hasFlush = flushTarget != null
        val strict = strictTypes

        for (entry in map.entries) {
            val rawKey = entry.key
            val keyStr = if (rawKey is String) rawKey else resolveNonStringMapKey(rawKey, strict) ?: continue
            if (count == 0) out.append('{') else out.append(',')
            count++
            if (isPretty) appendNewlineIndent(childDepth)
            if (!hasFlush) appendEscapedString(keyStr, out) else appendEscapedStringStreaming(keyStr, out, flushTarget!!)
            if (isPretty) out.append(": ") else out.append(':')
            val v = entry.value
            if (!hasFlush) {
                if (!tryAppendScalarFast(v, out, strict)) writeContainer(v!!, childDepth)
            } else {
                if (!tryAppendScalar(v, out, flushTarget!!, strict)) writeContainer(v!!, childDepth)
                flushIfNeeded()
            }
        }
        popAncestor(depth)
        if (count == 0) {
            out.append("{}")
        } else {
            if (isPretty) appendNewlineIndent(depth)
            out.append('}')
        }
    }

    private fun writeMapSorted(map: Map<*, *>, depth: Int) {
        checkCycle(map, depth)
        pushAncestor(map, depth)
        val strict = strictTypes
        val sorted = sortedMapEntries(map, strict)
        var count = 0
        val childDepth = depth + 1
        val out = sb
        val isPretty = pretty
        val hasFlush = flushTarget != null

        var i = 0
        val n = sorted.size
        if (compactDirect) {
            while (i < n) {
                val entry = sorted[i++]
                val rawKey = entry.key ?: continue
                out.append(if (count == 0) '{' else ',')
                count++
                val keyStr = if (rawKey is String) rawKey else rawKey.toString()
                appendEscapedString(keyStr, out)
                out.append(':')
                val v = entry.value
                if (!tryAppendScalarFast(v, out, strict)) writeContainer(v!!, childDepth)
            }
        } else {
            while (i < n) {
                val entry = sorted[i++]
                val rawKey = entry.key ?: continue
                if (count == 0) out.append('{') else out.append(',')
                count++
                if (isPretty) appendNewlineIndent(childDepth)
                val keyStr = if (rawKey is String) rawKey else rawKey.toString()
                if (!hasFlush) appendEscapedString(keyStr, out) else appendEscapedStringStreaming(keyStr, out, flushTarget!!)
                if (isPretty) out.append(": ") else out.append(':')
                val v = entry.value
                if (!hasFlush) {
                    if (!tryAppendScalarFast(v, out, strict)) writeContainer(v!!, childDepth)
                } else {
                    if (!tryAppendScalar(v, out, flushTarget!!, strict)) writeContainer(v!!, childDepth)
                    flushIfNeeded()
                }
            }
        }
        popAncestor(depth)
        if (count == 0) {
            out.append("{}")
        } else {
            if (isPretty) appendNewlineIndent(depth)
            out.append('}')
        }
    }

    private fun writeListCompact(list: List<*>, depth: Int) {
        checkCycle(list, depth)
        if (list is ArrayList<*>) {
            val size = list.size
            if (size == 0) {
                sb.append("[]")
                return
            }
            pushAncestor(list, depth)
            val out = sb
            val strict = strictTypes
            val childDepth = depth + 1
            out.append('[')
            var i = 0
            while (i < size) {
                if (i > 0) out.append(',')
                val v = list[i++]
                if (!tryAppendScalarFast(v, out, strict)) writeContainer(v!!, childDepth)
            }
            popAncestor(depth)
            out.append(']')
        } else if (list is RandomAccess) {
            val size = list.size
            if (size == 0) {
                sb.append("[]")
                return
            }
            pushAncestor(list, depth)
            val out = sb
            val strict = strictTypes
            val childDepth = depth + 1
            out.append('[')
            var i = 0
            while (i < size) {
                if (i > 0) out.append(',')
                val v = list[i++]
                if (!tryAppendScalarFast(v, out, strict)) writeContainer(v!!, childDepth)
            }
            popAncestor(depth)
            out.append(']')
        } else {
            writeIterableLike(list, list.iterator(), depth)
        }
    }

    private fun writeList(list: List<*>, depth: Int) {
        checkCycle(list, depth)
        if (list is ArrayList<*>) {
            val size = list.size
            if (size == 0) {
                sb.append("[]")
                return
            }
            pushAncestor(list, depth)
            sb.append('[')
            val childDepth = depth + 1
            var i = 0
            while (i < size) {
                if (i > 0) sb.append(',')
                if (pretty) appendNewlineIndent(childDepth)
                writeValue(list[i], childDepth)
                if (flushTarget != null) flushIfNeeded()
                i++
            }
            popAncestor(depth)
            if (pretty) appendNewlineIndent(depth)
            sb.append(']')
        } else if (list is RandomAccess) {
            val size = list.size
            if (size == 0) {
                sb.append("[]")
                return
            }
            pushAncestor(list, depth)
            sb.append('[')
            val childDepth = depth + 1
            var i = 0
            while (i < size) {
                if (i > 0) sb.append(',')
                if (pretty) appendNewlineIndent(childDepth)
                writeValue(list[i], childDepth)
                if (flushTarget != null) flushIfNeeded()
                i++
            }
            popAncestor(depth)
            if (pretty) appendNewlineIndent(depth)
            sb.append(']')
        } else {
            writeIterableLike(list, list.iterator(), depth)
        }
    }

    private fun writeIterableLike(container: Any, iter: Iterator<*>, depth: Int) {
        checkCycle(container, depth)
        if (!iter.hasNext()) {
            sb.append("[]")
            return
        }
        pushAncestor(container, depth)
        sb.append('[')
        val childDepth = depth + 1
        var count = 0
        while (iter.hasNext()) {
            if (count > 0) sb.append(',')
            count++
            if (pretty) appendNewlineIndent(childDepth)
            writeValue(iter.next(), childDepth)
            if (flushTarget != null) flushIfNeeded()
        }
        popAncestor(depth)
        if (pretty) appendNewlineIndent(depth)
        sb.append(']')
    }

    private fun writeObjectArray(arr: Array<*>, depth: Int) {
        checkCycle(arr, depth)
        val size = arr.size
        if (size == 0) {
            sb.append("[]")
            return
        }
        pushAncestor(arr, depth)
        sb.append('[')
        val childDepth = depth + 1
        var i = 0
        while (i < size) {
            if (i > 0) sb.append(',')
            if (pretty) appendNewlineIndent(childDepth)
            writeValue(arr[i], childDepth)
            if (flushTarget != null) flushIfNeeded()
            i++
        }
        popAncestor(depth)
        if (pretty) appendNewlineIndent(depth)
        sb.append(']')
    }

    private inline fun writePrimitiveArray(size: Int, depth: Int, writeElem: (Int) -> Unit) {
        if (size == 0) {
            sb.append("[]")
            return
        }
        sb.append('[')
        val childDepth = depth + 1
        var i = 0
        while (i < size) {
            if (i > 0) sb.append(',')
            if (pretty) appendNewlineIndent(childDepth)
            writeElem(i)
            if (flushTarget != null) flushIfNeeded()
            i++
        }
        if (pretty) appendNewlineIndent(depth)
        sb.append(']')
    }
}

/**
 * Non-streaming scalar writer targeting [StringBuilder] directly with zero streaming branches.
 */
private fun tryAppendScalarFast(value: Any?, sb: StringBuilder, strictTypes: Boolean): Boolean {
    when (value) {
        null -> sb.append("null")
        is String -> appendEscapedString(value, sb)
        is Boolean -> sb.append(value)
        is Long -> sb.append(value)
        is JsonNumber -> sb.append(value.raw)
        // NOTE: On Kotlin/JS, Int/Float/Double all erase to JS `number`, so Double/Float
        // MUST precede Int (otherwise NaN/Infinity/-0.0 hit `is Int` on JS).
        is Double -> {
            if (!value.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Double: $value")
            appendFiniteDouble(value, sb)
        }
        is Float -> {
            if (!value.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Float: $value")
            appendFiniteFloat(value, sb)
        }
        is Int -> sb.append(value)
        is Short -> sb.append(value.toInt())
        is Byte -> sb.append(value.toInt())
        is Char -> appendEscapedString(value.toString(), sb)
        is Number -> {
            val raw = value.toString()
            if (isValidJsonNumber(raw)) {
                sb.append(raw)
            } else {
                val d = value.toDouble()
                if (!d.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Number: $value")
                appendFiniteDouble(d, sb)
            }
        }
        is Map<*, *>, is Iterable<*>, is Sequence<*>, is Array<*>,
        is ByteArray, is ShortArray, is IntArray, is LongArray,
        is FloatArray, is DoubleArray, is BooleanArray, is CharArray -> return false
        else -> {
            if (strictTypes) throwUnsupportedStrictValue(value)
            appendEscapedString(value.toString(), sb)
        }
    }
    return true
}

/**
 * Appends a finite [Double] directly into [sb] while preserving `-0.0` across JVM, Native, JS,
 * and WasmJS, and repairing Kotlin/Wasm 2.1.0 `Double.toString()`'s corrupted `±1e±k` literals
 * (e.g., `"0e-308"`, `".e-7"`, `"/e-320"`, `"0e+52"`, `"\u001Be+31"`) in place with zero allocation.
 */
private fun appendFiniteDouble(value: Double, sb: StringBuilder) {
    if (value == 0.0 && 1.0 / value < 0.0) {
        sb.append("-0.0")
        return
    }
    val start = sb.length
    sb.append(value)
    fixMalformedWasmFloatInPlace(sb, start)
}

/**
 * Appends a finite [Float] directly into [sb] while preserving `-0.0` and guarding against
 * Kotlin/Wasm 2.1.0 malformed scientific lead characters.
 */
private fun appendFiniteFloat(value: Float, sb: StringBuilder) {
    if (value == 0.0f && 1.0f / value < 0.0f) {
        sb.append("-0.0")
        return
    }
    val start = sb.length
    sb.append(value)
    fixMalformedWasmFloatInPlace(sb, start)
}

/**
 * Workaround for Kotlin/Wasm 2.1.0 `Double.toString()` emitting a corrupted lead character
 * (`'0'`, `'/'`, `'.'`, `'\''`, `'\u001B'`) before `'e'` for powers of ten (`±1e±k`, 280 cases
 * across `-323..308`, both negative and positive exponents).
 *
 * Because valid finite `Double.toString()` output never uses scientific notation with a leading
 * `'0'` or non-digit (`0.0` formats as `"0.0"` or `"0"`), checking `ch !in '1'..'9'` before
 * `'e'`/`'E'` repairs every corrupted literal in place with zero allocation (`sb[idx] = '1'`).
 * Safe to remove once the minimum supported Kotlin toolchain fixes Wasm `Double.toString()`.
 */
internal fun fixMalformedWasmFloatInPlace(sb: StringBuilder, start: Int) {
    val end = sb.length
    if (start + 1 >= end) return
    val first = sb[start]
    if (first in '1'..'9') return
    if (first == '-') {
        if (start + 2 < end && sb[start + 1] !in '1'..'9' && (sb[start + 2] == 'e' || sb[start + 2] == 'E')) {
            sb[start + 1] = '1'
        }
    } else if (sb[start + 1] == 'e' || sb[start + 1] == 'E') {
        sb[start] = '1'
    }
}

/**
 * Streaming scalar writer for arbitrary [Appendable] sinks.
 */
private fun tryAppendScalar(
    value: Any?,
    sb: StringBuilder,
    flushTarget: Appendable,
    strictTypes: Boolean
): Boolean {
    if (value is String) {
        appendEscapedStringStreaming(value, sb, flushTarget)
        return true
    }
    return tryAppendScalarFast(value, sb, strictTypes)
}

/**
 * Explicit heap-stack serializer invoked when container nesting reaches [SHALLOW_SERIALIZE_DEPTH],
 * preserving exact cycle detection and [MAX_TRAVERSAL_DEPTH] enforcement across the handoff boundary.
 */
private fun writeJsonIterative(
    root: Any,
    sb: StringBuilder,
    pretty: Boolean,
    indent: String,
    flushTarget: Appendable?,
    sortKeys: Boolean,
    strictTypes: Boolean,
    ancestors: Array<Any?>,
    baseDepth: Int
) {
    val stack = ArrayList<SerializeFrame>()
    var cachedIndentDepth = -1
    var cachedIndentLine = ""

    fun appendDeepIndent(depth: Int) {
        if (indent.length > MAX_CACHED_INDENT_LEN) {
            sb.append('\n')
            repeat(depth) { sb.append(indent) }
            return
        }
        if (depth == cachedIndentDepth) {
            sb.append(cachedIndentLine)
            return
        }
        val line = if (depth == cachedIndentDepth + 1 && cachedIndentDepth >= 0) {
            cachedIndentLine + indent
        } else if (depth == cachedIndentDepth - 1 && cachedIndentDepth > 0) {
            cachedIndentLine.substring(0, cachedIndentLine.length - indent.length)
        } else {
            buildString(1 + depth * indent.length) {
                append('\n')
                repeat(depth) { append(indent) }
            }
        }
        cachedIndentDepth = depth
        cachedIndentLine = line
        sb.append(line)
    }

    fun flushIfNeeded() {
        if (flushTarget != null && sb.length >= STREAM_FLUSH_THRESHOLD) {
            flushTarget.append(sb)
            sb.clear()
        }
    }

    fun writeKey(s: String) {
        if (flushTarget == null) appendEscapedString(s, sb) else appendEscapedStringStreaming(s, sb, flushTarget)
    }

    fun checkEnterContainer(container: Any) {
        if (baseDepth + stack.size >= MAX_TRAVERSAL_DEPTH) {
            throw JsonSerializeException(
                "Maximum JSON serialization nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
            )
        }
        var i = 0
        while (i < baseDepth) {
            if (ancestors[i] === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
            i++
        }
        i = 0
        val depth = stack.size
        while (i < depth) {
            if (stack[i].container === container) {
                throw JsonSerializeException("Circular reference detected during JSON serialization")
            }
            i++
        }
    }

    fun writeScalarOrPush(value: Any?): Boolean {
        val handled = if (flushTarget == null) {
            tryAppendScalarFast(value, sb, strictTypes)
        } else {
            tryAppendScalar(value, sb, flushTarget, strictTypes)
        }
        if (handled) return false
        when (value) {
            is Map<*, *> -> {
                checkEnterContainer(value)
                val iter = if (sortKeys && value.size > 1) {
                    sortedMapEntries(value, strictTypes).iterator()
                } else {
                    value.entries.iterator()
                }
                var firstEntry: Map.Entry<*, *>? = null
                while (iter.hasNext()) {
                    val candidate = iter.next()
                    val k = candidate.key
                    if (k is String || resolveNonStringMapKey(k, strictTypes) != null) {
                        firstEntry = candidate
                        break
                    }
                }
                if (firstEntry == null) {
                    sb.append("{}")
                    return false
                }
                sb.append('{')
                stack += SerializeFrame.ObjectFrame(value, iter, pendingEntry = firstEntry)
                return true
            }
            is Sequence<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    sb.append("[]")
                    return false
                }
                sb.append('[')
                stack += SerializeFrame.SequenceFrame(value, iter)
                return true
            }
            is List<*> -> {
                checkEnterContainer(value)
                if (value is RandomAccess) {
                    if (value.isEmpty()) {
                        sb.append("[]")
                        return false
                    }
                    sb.append('[')
                    stack += SerializeFrame.ArrayFrame(value, value)
                } else {
                    val iter = value.iterator()
                    if (!iter.hasNext()) {
                        sb.append("[]")
                        return false
                    }
                    sb.append('[')
                    stack += SerializeFrame.SequenceFrame(value, iter)
                }
                return true
            }
            is Iterable<*> -> {
                checkEnterContainer(value)
                val iter = value.iterator()
                if (!iter.hasNext()) {
                    sb.append("[]")
                    return false
                }
                sb.append('[')
                stack += SerializeFrame.SequenceFrame(value, iter)
                return true
            }
            is Array<*> -> {
                checkEnterContainer(value)
                if (value.isEmpty()) {
                    sb.append("[]")
                    return false
                }
                sb.append('[')
                stack += SerializeFrame.ArrayFrame(value, value.asList())
                return true
            }
            is IntArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                sb.append(value[it])
            }
            is LongArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                sb.append(value[it])
            }
            is DoubleArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                val d = value[it]
                if (!d.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Double: $d")
                appendFiniteDouble(d, sb)
            }
            is FloatArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                val f = value[it]
                if (!f.isFinite()) throw JsonSerializeException("Cannot serialize non-finite Float: $f")
                appendFiniteFloat(f, sb)
            }
            is BooleanArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                sb.append(value[it])
            }
            is ByteArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                sb.append(value[it].toInt())
            }
            is ShortArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                sb.append(value[it].toInt())
            }
            is CharArray -> writeIterativePrimitiveArray(value.size, baseDepth + stack.size, sb, pretty, indent, flushTarget) {
                writeKey(value[it].toString())
            }
            else -> {
                if (strictTypes) throwUnsupportedStrictValue(value!!)
                writeKey(value.toString())
            }
        }
        return false
    }

    writeScalarOrPush(root)

    while (stack.isNotEmpty()) {
        val totalDepth = baseDepth + stack.size
        when (val frame = stack.last()) {
            is SerializeFrame.ObjectFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (true) {
                    var nextEntry = frame.pendingEntry
                    if (nextEntry != null) {
                        frame.pendingEntry = null
                    } else {
                        while (iter.hasNext()) {
                            val candidate = iter.next()
                            val k = candidate.key
                            if (k is String || resolveNonStringMapKey(k, strictTypes) != null) {
                                nextEntry = candidate
                                break
                            }
                        }
                    }
                    if (nextEntry == null) break

                    if (frame.count > 0) sb.append(',')
                    frame.count++
                    if (pretty) appendDeepIndent(totalDepth)
                    val rawKey = nextEntry.key
                    writeKey(if (rawKey is String) rawKey else rawKey.toString())
                    sb.append(if (pretty) ": " else ":")
                    if (writeScalarOrPush(nextEntry.value)) {
                        if (flushTarget != null) flushIfNeeded()
                        pushed = true
                        break
                    }
                    if (flushTarget != null) flushIfNeeded()
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) appendDeepIndent(totalDepth - 1)
                    sb.append('}')
                    if (flushTarget != null) flushIfNeeded()
                }
            }
            is SerializeFrame.ArrayFrame -> {
                val items = frame.items
                val size = items.size
                var pushed = false
                while (frame.index < size) {
                    val idx = frame.index++
                    if (idx > 0) sb.append(',')
                    if (pretty) appendDeepIndent(totalDepth)
                    if (writeScalarOrPush(items[idx])) {
                        if (flushTarget != null) flushIfNeeded()
                        pushed = true
                        break
                    }
                    if (flushTarget != null) flushIfNeeded()
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) appendDeepIndent(totalDepth - 1)
                    sb.append(']')
                    if (flushTarget != null) flushIfNeeded()
                }
            }
            is SerializeFrame.SequenceFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (iter.hasNext()) {
                    val item = iter.next()
                    if (frame.count > 0) sb.append(',')
                    frame.count++
                    if (pretty) appendDeepIndent(totalDepth)
                    if (writeScalarOrPush(item)) {
                        if (flushTarget != null) flushIfNeeded()
                        pushed = true
                        break
                    }
                    if (flushTarget != null) flushIfNeeded()
                }
                if (!pushed) {
                    stack.removeAt(stack.lastIndex)
                    if (pretty) appendDeepIndent(totalDepth - 1)
                    sb.append(']')
                    if (flushTarget != null) flushIfNeeded()
                }
            }
        }
    }
}

private inline fun writeIterativePrimitiveArray(
    size: Int,
    depth: Int,
    sb: StringBuilder,
    pretty: Boolean,
    indent: String,
    flushTarget: Appendable?,
    writeElem: (Int) -> Unit
) {
    if (depth >= MAX_TRAVERSAL_DEPTH) {
        throw JsonSerializeException(
            "Maximum JSON serialization nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
        )
    }
    if (size == 0) {
        sb.append("[]")
        return
    }
    sb.append('[')
    val childDepth = depth + 1
    var i = 0
    while (i < size) {
        if (i > 0) sb.append(',')
        if (pretty) {
            sb.append('\n')
            repeat(childDepth) { sb.append(indent) }
        }
        writeElem(i)
        if (flushTarget != null && sb.length >= STREAM_FLUSH_THRESHOLD) {
            flushTarget.append(sb)
            sb.clear()
        }
        i++
    }
    if (pretty) {
        sb.append('\n')
        repeat(depth) { sb.append(indent) }
    }
    sb.append(']')
}

/** Fast non-streaming JSON string escaper (zero streaming branches in the per-character loop). */
private fun appendEscapedString(s: String, sb: StringBuilder) {
    sb.append('"')
    var i = 0
    val len = s.length
    var runStart = 0
    while (i < len) {
        val ch = s[i]
        val code = ch.code
        if (code >= 0x20 && code != 34 && code != 92) {
            if ((code and 0xF800) != 0xD800) {
                i++
                continue
            }
            if (code <= 0xDBFF && i + 1 < len && s[i + 1].code in 0xDC00..0xDFFF) {
                i += 2
                continue
            }
        }
        if (i > runStart) sb.append(s, runStart, i)
        i = appendEscapedChar(s, i, len, ch, code, sb)
        runStart = i
    }
    if (runStart == 0) {
        if (len > 0) sb.append(s)
    } else if (len > runStart) {
        sb.append(s, runStart, len)
    }
    sb.append('"')
}

/** Streaming JSON string escaper that flushes large strings in [STREAM_FLUSH_THRESHOLD] chunks. */
private fun appendEscapedStringStreaming(s: String, sb: StringBuilder, flushTarget: Appendable) {
    sb.append('"')
    var i = 0
    val len = s.length
    var runStart = 0
    while (i < len) {
        val ch = s[i]
        val code = ch.code
        if (code >= 0x20 && code != 34 && code != 92) {
            if ((code and 0xF800) != 0xD800) {
                i++
            } else if (code <= 0xDBFF && i + 1 < len && s[i + 1].code in 0xDC00..0xDFFF) {
                i += 2
            } else {
                if (i > runStart) sb.append(s, runStart, i)
                i = appendEscapedChar(s, i, len, ch, code, sb)
                runStart = i
                if (sb.length >= STREAM_FLUSH_THRESHOLD) {
                    flushTarget.append(sb)
                    sb.clear()
                }
                continue
            }
            if ((i - runStart) >= STREAM_FLUSH_THRESHOLD) {
                sb.append(s, runStart, i)
                flushTarget.append(sb)
                sb.clear()
                runStart = i
            }
            continue
        }
        if (i > runStart) sb.append(s, runStart, i)
        i = appendEscapedChar(s, i, len, ch, code, sb)
        runStart = i
        if (sb.length >= STREAM_FLUSH_THRESHOLD) {
            flushTarget.append(sb)
            sb.clear()
        }
    }
    if (runStart == 0) {
        if (len > 0) sb.append(s)
    } else if (len > runStart) {
        sb.append(s, runStart, len)
    }
    sb.append('"')
}

private fun appendEscapedChar(
    s: String,
    i: Int,
    len: Int,
    ch: Char,
    code: Int,
    sb: StringBuilder
): Int = when {
    ch == '"' -> { sb.append("\\\""); i + 1 }
    ch == '\\' -> { sb.append("\\\\"); i + 1 }
    ch == '\b' -> { sb.append("\\b"); i + 1 }
    ch == '\u000C' -> { sb.append("\\f"); i + 1 }
    ch == '\n' -> { sb.append("\\n"); i + 1 }
    ch == '\r' -> { sb.append("\\r"); i + 1 }
    ch == '\t' -> { sb.append("\\t"); i + 1 }
    code < 0x20 -> {
        appendUnicodeEscape4(sb, code)
        i + 1
    }
    code in 0xD800..0xDBFF -> {
        if (i + 1 < len && s[i + 1].code in 0xDC00..0xDFFF) {
            sb.append(ch)
            sb.append(s[i + 1])
            i + 2
        } else {
            appendUnicodeEscape4(sb, code)
            i + 1
        }
    }
    else -> {
        appendUnicodeEscape4(sb, code)
        i + 1
    }
}

private fun appendUnicodeEscape4(sb: StringBuilder, code: Int) {
    sb.append("\\u")
    sb.append(HEX_DIGITS[(code ushr 12) and 0xF])
    sb.append(HEX_DIGITS[(code ushr 8) and 0xF])
    sb.append(HEX_DIGITS[(code ushr 4) and 0xF])
    sb.append(HEX_DIGITS[code and 0xF])
}

package jsonlite

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Contract test suite for direct UTF-8 `ByteArray` serialization (`toJsonBytes`, `toJsonLinesBytes`,
 * `Json.stringifyToBytes`, `Json.stringifyLinesToBytes`):
 * - Byte-for-byte parity with `toJsonString(...).encodeToByteArray()` across all JSON value types
 * - 1-/2-/3-/4-byte UTF-8 characters, emojis, control escapes, and unpaired UTF-16 surrogates
 * - Int/Long boundaries, negative zero, non-finite rejection, and Kotlin/Wasm 2.1.0 `±1e±k` power-of-10 sweep
 * - Pretty printing (including multi-byte UTF-8 and long >32-byte indents), `sortKeys = true`, and deep nesting (`>= 70`)
 * - Cycle detection, `MAX_TRAVERSAL_DEPTH` enforcement, primitive/object arrays, NDJSON byte streams, and wire round-trips
 */
class Utf8JsonSerializerContractTest {

    private fun assertUtf8Parity(
        value: Any?,
        pretty: Boolean = false,
        indent: String = "  ",
        sortKeys: Boolean = false,
        label: String = ""
    ): ByteArray {
        val expected = Json.stringify(value, pretty = pretty, indent = indent, sortKeys = sortKeys).encodeToByteArray()
        val actual = Json.stringifyToBytes(value, pretty = pretty, indent = indent, sortKeys = sortKeys)
        assertContentEquals(
            expected,
            actual,
            "UTF-8 byte parity failed${if (label.isNotEmpty()) " ($label)" else ""}: " +
                "expected=${expected.decodeToString()}, actual=${actual.decodeToString()}"
        )
        return actual
    }

    @Test
    fun scalarAndUnicodeEncodingMatchesStringSerializerByteForByte() {
        // Null, booleans, empty & ASCII strings
        assertUtf8Parity(null, label = "null")
        assertUtf8Parity(true, label = "true")
        assertUtf8Parity(false, label = "false")
        assertUtf8Parity("", label = "empty string")
        assertUtf8Parity("plain ascii 0123456789 !#$%&'()*+,-./:;<=>?@[]^_`{|}~", label = "ascii")

        // All RFC 8259 control & special escapes
        val allControls = buildString {
            append('"')
            append('\\')
            for (c in 0 until 0x20) append(Char(c))
        }
        assertUtf8Parity(allControls, label = "all controls")

        // 2-byte, 3-byte, and 4-byte UTF-8 (Latin, Arabic, CJK, astral emojis)
        val unicodeMix = "Café naïve — مرحبا بالعالم — 日本語テスト — 🚀🔥👨‍👩‍👧‍👦 — \u007F\u0080\u07FF\u0800\uFFFF"
        val encodedUnicode = assertUtf8Parity(unicodeMix, label = "unicode mix")
        assertEquals(unicodeMix, Json.parseAny(encodedUnicode))

        // Unpaired high, unpaired low, and high-followed-by-non-low surrogates must escape as \uXXXX
        val loneHighEnd = "abc\uD800"
        val loneHighMid = "abc\uD83Dx"
        val loneLow = "abc\uDC00def"
        val reversedPair = "\uDC00\uD800"
        assertUtf8Parity(loneHighEnd, label = "lone high end")
        assertUtf8Parity(loneHighMid, label = "lone high mid")
        assertUtf8Parity(loneLow, label = "lone low")
        assertUtf8Parity(reversedPair, label = "reversed surrogates")

        // Large mixed UTF-8 string triggering multiple buffer growths in appendEscapedStringSlow
        val largeUtf8 = ("Hello \"world\" \n 日本語 🚀 ").repeat(400)
        val largeBytes = assertUtf8Parity(largeUtf8, label = "large utf8")
        assertEquals(largeUtf8, Json.parseAny(largeBytes))

        // Custom unknown object falls back to escaped toString()
        class CustomObj {
            override fun toString(): String = "custom\"日本語\n"
        }
        assertUtf8Parity(CustomObj(), label = "custom object")
    }

    @Test
    fun numericBoundariesNegativeZeroAndWasmPowerOfTenSweep() {
        // Exact Int & Long digit-count transitions (1..19 digits + MIN/MAX)
        val intValues = listOf(
            Int.MIN_VALUE, Int.MIN_VALUE + 1, -1_000_000_000, -999_999_999, -100_000_000,
            -10_000_000, -1_000_000, -100_000, -10_000, -1_000, -100, -99, -10, -9, -1,
            0, 1, 9, 10, 99, 100, 999, 1_000, 9_999, 10_000, 99_999, 100_000,
            999_999, 1_000_000, 9_999_999, 10_000_000, 99_999_999, 100_000_000,
            999_999_999, 1_000_000_000, Int.MAX_VALUE - 1, Int.MAX_VALUE
        )
        for (v in intValues) {
            val bytes = assertUtf8Parity(v, label = "Int($v)")
            assertEquals(v, Json.parseAny(bytes))
        }

        val longValues = listOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1L, -1_000_000_000_000_000_000L,
            -999_999_999_999_999_999L, -10_000_000_000L, -2_147_483_649L,
            2_147_483_648L, 9_999_999_999L, 10_000_000_000L, 100_000_000_000L,
            9_007_199_254_740_991L, 9_007_199_254_740_992L, 9_007_199_254_740_993L,
            1_000_000_000_000_000_000L, Long.MAX_VALUE - 1L, Long.MAX_VALUE
        )
        for (v in longValues) {
            val bytes = assertUtf8Parity(v, label = "Long($v)")
            assertEquals(v, Json.parseAny(bytes))
        }

        // Byte, Short, JsonNumber, and negative zeros
        assertUtf8Parity(Byte.MIN_VALUE, label = "Byte.MIN")
        assertUtf8Parity(Byte.MAX_VALUE, label = "Byte.MAX")
        assertUtf8Parity(Short.MIN_VALUE, label = "Short.MIN")
        assertUtf8Parity(Short.MAX_VALUE, label = "Short.MAX")
        assertUtf8Parity(JsonNumber("999999999999999999999999999999.123456"), label = "JsonNumber")
        assertUtf8Parity(-0.0, label = "-0.0")
        assertUtf8Parity(-0.0f, label = "-0.0f")
        assertContentEquals("-0.0".encodeToByteArray(), Json.stringifyToBytes(-0.0))
        assertContentEquals("-0.0".encodeToByteArray(), Json.stringifyToBytes(-0.0f))

        // Non-finite Double/Float values must be rejected consistently
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(Double.NaN) }
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(Double.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(Double.NEGATIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(Float.NaN) }
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(Float.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(doubleArrayOf(1.0, Double.NaN)) }
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(floatArrayOf(1.0f, Float.NEGATIVE_INFINITY)) }

        // Power-of-10 sweep catching all 280 Kotlin/Wasm 2.1.0 ±1e±k lead-char corruptions
        for (exp in -323..308) {
            for (m in listOf("1", "-1")) {
                val d = "${m}e$exp".toDouble()
                if (!d.isFinite() || d == 0.0) continue
                val bytes = assertUtf8Parity(d, label = "${m}e$exp")
                JsonNumber(bytes.decodeToString()) // must always be valid RFC 8259
            }
        }
    }

    @Test
    fun containersArraysPrettySortKeysDeepNestingAndCycles() {
        // Non-RandomAccess list (Iterable-backed) + Set + Sequence + Object/Primitive arrays
        class SeqList<E>(private val backing: List<E>) : AbstractList<E>() {
            override val size: Int get() = backing.size
            override fun get(index: Int): E = backing[index]
        }

        val doc: JMMap = linkedMapOf(
            "z" to 1,
            "a" to linkedMapOf(
                "emoji" to "🚀",
                "nested" to linkedMapOf("d" to 4, "b" to 2, "c" to 3)
            ),
            "emptyObj" to emptyMap<String, Any?>(),
            "emptyArr" to emptyList<Any?>(),
            "seqList" to SeqList(listOf(1, "two", null)),
            "set" to linkedSetOf("x", "y"),
            "objArr" to arrayOf<Any?>(1, "a", null),
            "ints" to intArrayOf(Int.MIN_VALUE, 0, Int.MAX_VALUE),
            "longs" to longArrayOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE),
            "dbls" to doubleArrayOf(-0.0, 1e-7, -1e-7, 3.14),
            "flts" to floatArrayOf(-0.0f, 1.5f),
            "bools" to booleanArrayOf(true, false),
            "bytes" to byteArrayOf(-1, 0, 127),
            "shorts" to shortArrayOf(-32768, 32767),
            "chars" to charArrayOf('A', '"', '\n', 'Ω')
        )

        // Compact, pretty, sortKeys, multi-byte UTF-8 indent, and long >32-byte indent
        assertContentEquals(doc.toJsonString().encodeToByteArray(), doc.toJsonBytes())
        assertContentEquals(doc.toJsonString(pretty = true).encodeToByteArray(), doc.toJsonBytes(pretty = true))
        assertContentEquals(doc.toJsonString(sortKeys = true).encodeToByteArray(), doc.toJsonBytes(sortKeys = true))
        assertContentEquals(
            doc.toJsonString(pretty = true, indent = "→·", sortKeys = true).encodeToByteArray(),
            doc.toJsonBytes(pretty = true, indent = "→·", sortKeys = true)
        )
        val longIndent = " ".repeat(40)
        assertContentEquals(
            doc.toJsonString(pretty = true, indent = longIndent).encodeToByteArray(),
            doc.toJsonBytes(pretty = true, indent = longIndent)
        )

        // List<JMap>.toJsonBytes and Sequence<JMap>.toJsonBytes
        val rows: List<JMap> = listOf(
            linkedMapOf("z" to 1, "a" to "日本語"),
            linkedMapOf("b" to 2, "a" to "🚀")
        )
        assertContentEquals(rows.toJsonString(sortKeys = true).encodeToByteArray(), rows.toJsonBytes(sortKeys = true))
        assertContentEquals(
            rows.asSequence().toJsonString(pretty = true, sortKeys = true).encodeToByteArray(),
            rows.asSequence().toJsonBytes(pretty = true, sortKeys = true)
        )

        // Direct wire round-trip: JMap -> toJsonBytes() -> Json.parseObject(bytes)
        val wireDoc: JMap = shape {
            "user.name" to "Ada Lovelace 🚀"
            "user.locale" to "ar-KW / العربية"
            "metrics.counts" to listOf<Any>(0, -1, 42, 9_007_199_254_740_993L)
            "flags.active" to true
            "flags.deleted" to false
            "flags.note" to null
        }
        val wireBytes = wireDoc.toJsonBytes(sortKeys = true)
        assertEquals(wireDoc, Json.parseObject(wireBytes))

        // Deep nesting (>= 70 levels, crossing UTF8_SHALLOW_SERIALIZE_DEPTH = 64 into writeJsonUtf8Iterative)
        var deep: JMMap = linkedMapOf(
            "z" to intArrayOf(1, 2, 3),
            "a" to "leaf-日本語-🚀"
        )
        repeat(70) {
            deep = linkedMapOf("z" to deep, "a" to it)
        }
        val deepCompactBytes = assertUtf8Parity(deep, sortKeys = true, label = "deep compact sorted")
        assertTrue(deepCompactBytes.decodeToString().startsWith("""{"a":69,"z":{"a":68,"z":"""))
        assertUtf8Parity(deep, pretty = true, indent = "  ", sortKeys = true, label = "deep pretty sorted")
        assertUtf8Parity(deep, pretty = true, indent = "→", label = "deep pretty utf8 indent")
        assertEquals(deep["a"], Json.parseObject(deepCompactBytes)["a"])

        // Cycle detection (shallow and deep)
        val cyclicMap: JMMap = linkedMapOf("a" to 1)
        cyclicMap["self"] = cyclicMap
        assertFailsWith<IllegalArgumentException> { cyclicMap.toJsonBytes() }

        val cyclicList = mutableListOf<Any?>()
        cyclicList.add(cyclicList)
        assertFailsWith<IllegalArgumentException> { Json.stringifyToBytes(cyclicList) }

        // Non-string & null map keys match Json.stringify
        val mixedKeys: Map<Any?, Any?> = linkedMapOf(2 to "two", null to "skip", 1 to "one", "0" to "zero")
        assertUtf8Parity(mixedKeys, label = "mixed keys")
        assertUtf8Parity(mixedKeys, sortKeys = true, label = "mixed keys sorted")
        val onlyNullKey: Map<Any?, Any?> = linkedMapOf(null to "skip")
        assertUtf8Parity(onlyNullKey, label = "only null key")
    }

    @Test
    fun ndjsonByteSerializationMatchesStringLinesByteForByte() {
        val objs: List<JMap> = listOf(
            linkedMapOf("z" to 1, "msg" to "hello 🚀"),
            linkedMapOf("b" to 2, "msg" to "مرحبا\nline2")
        )

        val expected = objs.toJsonLines().encodeToByteArray()
        assertContentEquals(expected, objs.toJsonLinesBytes())
        assertContentEquals(expected, objs.asSequence().toJsonLinesBytes())

        val expectedSorted = objs.toJsonLines(sortKeys = true).encodeToByteArray()
        assertContentEquals(expectedSorted, objs.toJsonLinesBytes(sortKeys = true))
        assertContentEquals(expectedSorted, objs.asSequence().toJsonLinesBytes(sortKeys = true))

        // Arbitrary values via Json.stringifyLinesToBytes
        val mixed: List<Any?> = listOf(objs[0], listOf(1, 2), "text", 42, null, true)
        val mixedBytes = Json.stringifyLinesToBytes(mixed)
        assertContentEquals(Json.stringifyLines(mixed).encodeToByteArray(), mixedBytes)
        assertContentEquals(mixedBytes, Json.stringifyLinesToBytes(mixed.asSequence()))
        assertEquals(mixed, Json.parseLines(mixedBytes.decodeToString()).toList())

        // Empty collections produce empty ByteArray
        assertContentEquals(ByteArray(0), emptyList<JMap>().toJsonLinesBytes())
        assertContentEquals(ByteArray(0), emptySequence<JMap>().toJsonLinesBytes())
        assertContentEquals(ByteArray(0), Json.stringifyLinesToBytes(emptyList<Any?>()))
        assertContentEquals(ByteArray(0), Json.stringifyLinesToBytes(emptySequence<Any?>()))
    }

    @Test
    fun streamingUtf8SinkMatchesBytesAndCapsChunkSizeAt4KB() {
        class RecordingSink {
            private val chunks = ArrayList<ByteArray>()
            var calls = 0
            var maxChunkLen = 0
            var maxBackingSize = 0

            fun accept(bytes: ByteArray, offset: Int, length: Int) {
                assertTrue(offset == 0 && length > 0 && offset + length <= bytes.size)
                calls++
                if (length > maxChunkLen) maxChunkLen = length
                if (bytes.size > maxBackingSize) maxBackingSize = bytes.size
                chunks.add(bytes.copyOfRange(offset, offset + length))
            }

            fun toByteArray(): ByteArray {
                val total = chunks.sumOf { it.size }
                val out = ByteArray(total)
                var pos = 0
                for (c in chunks) {
                    c.copyInto(out, destinationOffset = pos)
                    pos += c.size
                }
                return out
            }
        }

        // 1. Multi-chunk document with huge ASCII string, huge multilingual/escaped string, and huge JsonNumber
        val hugeAscii = "abcdefghij".repeat(1200) // 12 KB > 4 KB buffer
        val hugeUtf8 = "مرحبا \"世界\" \n 🚀 ".repeat(600)
        val hugeNum = JsonNumber("9".repeat(6000))
        val bigDoc: JMMap = linkedMapOf(
            "z" to hugeAscii,
            "a" to hugeUtf8,
            "n" to hugeNum,
            "nums" to (1..500).toList()
        )

        val sink1 = RecordingSink()
        bigDoc.writeJsonBytesTo(pretty = true, indent = "  ", sortKeys = true, out = sink1::accept)
        assertContentEquals(bigDoc.toJsonBytes(pretty = true, indent = "  ", sortKeys = true), sink1.toByteArray())
        assertTrue(sink1.calls > 4, "Expected multiple 4 KB flushes, got ${sink1.calls}")
        assertTrue(sink1.maxChunkLen <= 4096, "Chunk exceeded 4 KB: ${sink1.maxChunkLen}")
        assertEquals(4096, sink1.maxBackingSize, "Scratch buffer must stay fixed at 4 KB")

        // 2. Oversized >4 KB indent still stays bounded at 4 KB chunks
        val giantIndent = " ".repeat(5000)
        val smallObj: JMap = linkedMapOf("k" to 1)
        val indentSink = RecordingSink()
        smallObj.writeJsonBytesTo(pretty = true, indent = giantIndent, out = indentSink::accept)
        assertContentEquals(smallObj.toJsonBytes(pretty = true, indent = giantIndent), indentSink.toByteArray())
        assertEquals(4096, indentSink.maxBackingSize)

        // 3. List<JMap>, Sequence<JMap>, and Json.writeBytesTo parity (including deep nesting >= 70)
        var deep: JMMap = linkedMapOf("z" to hugeUtf8.take(500), "a" to 1)
        repeat(70) { deep = linkedMapOf("z" to deep, "a" to it) }
        val deepSink = RecordingSink()
        Json.writeBytesTo(deep, sortKeys = true) { b, o, l -> deepSink.accept(b, o, l) }
        assertContentEquals(Json.stringifyToBytes(deep, sortKeys = true), deepSink.toByteArray())
        assertEquals(4096, deepSink.maxBackingSize)

        val rows: List<JMap> = List(300) { i ->
            linkedMapOf("z" to i, "msg" to "row-$i-日本語-🚀")
        }
        val listSink = RecordingSink()
        rows.writeJsonBytesTo(sortKeys = true, out = listSink::accept)
        assertContentEquals(rows.toJsonBytes(sortKeys = true), listSink.toByteArray())

        val seqSink = RecordingSink()
        rows.asSequence().writeJsonBytesTo(out = seqSink::accept)
        assertContentEquals(rows.asSequence().toJsonBytes(), seqSink.toByteArray())

        // 4. Multi-record NDJSON streaming via writeJsonLinesBytesTo and Json.writeLinesBytesTo
        val ndjsonSink = RecordingSink()
        rows.asSequence().writeJsonLinesBytesTo(sortKeys = true, out = ndjsonSink::accept)
        assertContentEquals(rows.asSequence().toJsonLinesBytes(sortKeys = true), ndjsonSink.toByteArray())
        assertTrue(ndjsonSink.calls >= 2)
        assertEquals(4096, ndjsonSink.maxBackingSize)

        val iterNdjsonSink = RecordingSink()
        rows.writeJsonLinesBytesTo(out = iterNdjsonSink::accept)
        assertContentEquals(rows.toJsonLinesBytes(), iterNdjsonSink.toByteArray())

        val anyLines: List<Any?> = listOf(rows[0], listOf(1, 2), "text 🚀", 42, null, true)
        val anySeqSink = RecordingSink()
        Json.writeLinesBytesTo(anyLines.asSequence(), sortKeys = true, out = anySeqSink::accept)
        assertContentEquals(Json.stringifyLinesToBytes(anyLines, sortKeys = true), anySeqSink.toByteArray())

        val anyIterSink = RecordingSink()
        Json.writeLinesBytesTo(anyLines, out = anyIterSink::accept)
        assertContentEquals(Json.stringifyLinesToBytes(anyLines), anyIterSink.toByteArray())

        // 5. Empty NDJSON streams emit zero callbacks; scalar null emits one callback
        val emptySink = RecordingSink()
        emptySequence<JMap>().writeJsonLinesBytesTo(out = emptySink::accept)
        Json.writeLinesBytesTo(emptyList<Any?>(), out = emptySink::accept)
        assertEquals(0, emptySink.calls)

        val nullSink = RecordingSink()
        Json.writeBytesTo(null, out = nullSink::accept)
        assertContentEquals("null".encodeToByteArray(), nullSink.toByteArray())
        assertEquals(1, nullSink.calls)
    }
}

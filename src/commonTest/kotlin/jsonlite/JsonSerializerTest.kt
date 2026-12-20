package jsonlite

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Contract test suite for `String`, `Appendable`, direct UTF-8 `ByteArray`, and 4 KB chunk-sink serialization:
 * - Compact, pretty-printed (including UTF-8 and >32-byte indents), and deterministic `sortKeys = true`
 * - Direct UTF-8 byte parity with `toJsonString(...).encodeToByteArray()`, lone surrogates, and Wasm `±1e±k`
 * - Streaming `writeJsonTo` (`Appendable`) and fixed 4 KB `writeJsonBytesTo` / `writeJsonLinesBytesTo` sinks
 * - NDJSON line writers (`toJsonLines`, `writeJsonLinesTo`, `toJsonLinesBytes`, `writeJsonLinesBytesTo`)
 * - Cycle detection, deep nesting (`>= 64`), and primitive/object arrays
 */
class JsonSerializerTest {

    private data class SampleUser(val id: Int)

    private fun assertUtf8Parity(
        value: Any?,
        pretty: Boolean = false,
        indent: String = "  ",
        sortKeys: Boolean = false,
        strictTypes: Boolean = false,
        label: String = ""
    ): ByteArray {
        val options = JsonSerializeOptions(
            pretty = pretty,
            indent = indent,
            sortKeys = sortKeys,
            strictTypes = strictTypes
        )
        val expected = Json.stringify(value, options).encodeToByteArray()
        val actual = Json.stringifyToBytes(value, options)
        assertContentEquals(
            expected,
            actual,
            "UTF-8 byte parity failed${if (label.isNotEmpty()) " ($label)" else ""}: " +
                "expected=${expected.decodeToString()}, actual=${actual.decodeToString()}"
        )
        return actual
    }

    @Test
    fun serializerShapesAndNumbers() {
        assertEquals("""{"1":"a"}""", Json.stringify(mapOf(1 to "a")))
        assertEquals("[1,2]", Json.stringify(setOf(1, 2)))
        assertEquals("{}", emptyMap<String, Any?>().toJsonString())
        assertEquals("[]", Json.stringify(emptyList<Any?>()))
        assertEquals("[]", emptyList<JMap>().toJsonString())
        assertEquals("[]", emptySequence<JMap>().toJsonString())
        assertEquals("\"X\"", Json.stringify(object { override fun toString() = "X" }))
        assertEquals("-9223372036854775808", Json.stringify(Long.MIN_VALUE))
        assertEquals(1.1f.toString(), Json.stringify(1.1f))
        assertEquals(1.1f, (Json.parseAny(Json.stringify(1.1f)) as Number).toFloat())

        val doc = linkedMapOf<String, Any?>(
            "a" to listOf(1, 2), "b" to emptyMap<String, Any?>(), "c" to emptyList<Any?>()
        )
        assertEquals(
            "{\n  \"a\": [\n    1,\n    2\n  ],\n  \"b\": {},\n  \"c\": []\n}",
            doc.toJsonString(JsonSerializeOptions.PRETTY)
        )

        for (d in listOf(0.1, 1e21, 1e-7, Double.MAX_VALUE, Double.MIN_VALUE, 123456.789)) {
            assertEquals(d, Json.parseAny(Json.stringify(d)), "Double $d must round-trip bit-exactly")
        }
    }

    @Test
    fun everyControlCharacterAndSpecialCharacterRoundTrips() {
        for (c in 0..0x1f) {
            val s = Char(c).toString()
            val json = Json.stringify(s)
            assertTrue(json.all { it.code >= 0x20 }, "raw control char 0x${c.toString(16)} leaked into output")
            assertEquals(s, Json.parseAny(json), "control char 0x${c.toString(16)}")
        }
        for (s in listOf("\"", "\\", "/", "\u007f", "\u2028", "\u2029", "\uD83D\uDE00", "é", "漢")) {
            assertEquals(s, Json.parseAny(Json.stringify(s)))
        }
    }

    @Test
    fun loneSurrogatesNeverProduceRawInvalidOutput() {
        for (lone in loneSurrogateSamples()) {
            val out = try {
                Json.stringify(lone)
            } catch (e: Exception) {
                continue // rejecting is acceptable
            }
            var i = 0
            while (i < out.length) {
                val c = out[i]
                if (c.isHighSurrogate() && i + 1 < out.length && out[i + 1].isLowSurrogate()) {
                    i += 2
                    continue
                }
                assertFalse(c.isSurrogate(), "unpaired surrogate U+${c.code.toString(16)} written raw into JSON text")
                i++
            }
        }
    }

    @Test
    fun serializerAndDeepCopyRejectCyclesWithAnExceptionNotAStackOverflow() {
        if (!TestConfig.RUN_STACK_STRESS) return
        val m = LinkedHashMap<String, Any?>()
        m["self"] = m
        assertFailsWith<JsonSerializeException> { m.toJsonString() }
        assertFailsWith<JsonSerializeException> { m.toJsonBytes() }
        expectException("deepCopy cyclic map") { m.deepCopy() }

        val l = ArrayList<Any?>()
        l.add(l)
        assertFailsWith<JsonSerializeException> { Json.stringify(l) }
        assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(l) }
        expectException("deepCopy cyclic list") { mapOf("l" to l).deepCopy() }
    }

    @Test
    fun veryDeepStructuresNeverCrashWithAnError() {
        if (!TestConfig.RUN_STACK_STRESS) return
        var deep: Any? = 1
        repeat(100_000) { deep = arrayListOf(deep) }
        val d = deep
        neverErrors("serialize 100k-deep structure") { Json.stringify(d) }
        neverErrors("deepCopy 100k-deep structure") { Json.copy(d) }
    }

    @Test
    fun parsedDocumentsCanAlwaysBeSerializedAndCopied() {
        fun nested(n: Int) = "{\"a\":".repeat(n) + "1" + "}".repeat(n)
        for (n in listOf(100, 512, 1000, 2047, 2048, 2049, 2500)) {
            val parsed = try {
                Json.parseAny(nested(n), maxDepth = n)
            } catch (e: JsonParseException) {
                continue // the library may cap maxDepth; whatever it accepts must stay usable
            }
            val json = Json.stringify(parsed)
            assertEquals(nested(n), json, "serialize at depth $n")
            assertEquals(json, Json.stringify(Json.copy(parsed)), "deepCopy at depth $n")
        }
    }

    @Test
    fun streamingWriteToAndNoCopyIterableSerialization() {
        val doc = Json.parseObject("""{"a":[1,2],"b":{"c":"hi"}}""")
        val out1 = StringBuilder()
        doc.writeJsonTo(out1)
        assertEquals(doc.toJsonString(), out1.toString())

        val outPretty = StringBuilder()
        doc.writeJsonTo(outPretty, JsonSerializeOptions.PRETTY)
        assertEquals(doc.toJsonString(JsonSerializeOptions.PRETTY), outPretty.toString())

        // Custom Appendable (not StringBuilder) exercises Appendable-only code paths
        val custom = CountingAppendable()
        val mixed = linkedMapOf<String, Any?>(
            "i" to 42,
            "l" to 9000000000L,
            "b" to true,
            "s" to "a\"b\nc",
            "set" to linkedSetOf(1, 2, 3),
            "chars" to charArrayOf('X', '\n')
        )
        Json.writeTo(mixed, custom)
        assertEquals(Json.stringify(mixed), custom.sb.toString())

        val rowsOut = StringBuilder()
        listOf<JMap>(mapOf("id" to 1), mapOf("id" to 2)).writeJsonTo(rowsOut)
        assertEquals("""[{"id":1},{"id":2}]""", rowsOut.toString())

        // Multi-chunk flush test (> 12 KB payload + long string into CountingAppendable)
        val bigPayload = linkedMapOf<String, Any?>(
            "longText" to ("abc\"def\\ghi\n".repeat(1_000)),
            "rows" to (1..300).map { i -> mapOf("id" to i, "label" to "row-$i") }
        )
        val bigCustom = CountingAppendable()
        bigPayload.writeJsonTo(bigCustom)
        assertEquals(bigPayload.toJsonString(), bigCustom.sb.toString())

        // Deep container chain (depth 300 >= 64, pretty = true) flushes incrementally during descent
        var flushCount = 0
        val deepOut = StringBuilder()
        val deepSink = object : Appendable {
            override fun append(value: Char): Appendable { deepOut.append(value); return this }
            override fun append(value: CharSequence?): Appendable {
                if (value != null && value.length >= 4096) flushCount++
                deepOut.append(value)
                return this
            }
            override fun append(value: CharSequence?, startIndex: Int, endIndex: Int): Appendable {
                deepOut.append(value, startIndex, endIndex)
                return this
            }
        }
        val deepPretty = deepMap(300, 1)
        deepPretty.writeJsonTo(deepSink, JsonSerializeOptions.PRETTY)
        assertEquals(deepPretty.toJsonString(JsonSerializeOptions.PRETTY), deepOut.toString())
        assertTrue(flushCount > 10, "Expected incremental 4 KB flushes during deep container descent, got $flushCount")
    }

    @Test
    fun sortKeysProducesDeterministicOrderAcrossShallowDeepPrettyAndStreaming() {
        val unsorted: JMMap = linkedMapOf(
            "z" to 1,
            "a" to linkedMapOf("d" to 4, "b" to 2, "c" to 3),
            "m" to listOf(linkedMapOf("y" to true, "x" to false))
        )

        // Default sortKeys = false preserves insertion order
        assertEquals(
            """{"z":1,"a":{"d":4,"b":2,"c":3},"m":[{"y":true,"x":false}]}""",
            unsorted.toJsonString()
        )

        // sortKeys = true sorts recursively at every level
        val expectedSorted = """{"a":{"b":2,"c":3,"d":4},"m":[{"x":false,"y":true}],"z":1}"""
        assertEquals(expectedSorted, unsorted.toJsonString(JsonSerializeOptions(sortKeys = true)))
        assertEquals(expectedSorted, Json.stringify(unsorted, JsonSerializeOptions(sortKeys = true)))
        assertEquals("[$expectedSorted]", listOf(unsorted).toJsonString(JsonSerializeOptions(sortKeys = true)))
        assertEquals("[$expectedSorted]", sequenceOf(unsorted).toJsonString(JsonSerializeOptions(sortKeys = true)))

        // Streaming into both StringBuilder and custom Appendable
        val sb = StringBuilder()
        unsorted.writeJsonTo(sb, JsonSerializeOptions(sortKeys = true))
        assertEquals(expectedSorted, sb.toString())

        val sink = CountingAppendable()
        Json.writeTo(unsorted, sink, JsonSerializeOptions(sortKeys = true))
        assertEquals(expectedSorted, sink.toString())

        // Pretty printing with sortKeys = true
        val prettyExpected = "{\n  \"a\": {\n    \"b\": 2,\n    \"c\": 3,\n    \"d\": 4\n  },\n  \"m\": [\n    {\n      \"x\": false,\n      \"y\": true\n    }\n  ],\n  \"z\": 1\n}"
        assertEquals(prettyExpected, unsorted.toJsonString(JsonSerializeOptions(pretty = true, sortKeys = true)))

        // Deep nesting (>= 70 levels, crossing SHALLOW_SERIALIZE_DEPTH = 64 into writeJsonIterative)
        var deep: JMMap = linkedMapOf("z" to 2, "a" to 1)
        repeat(70) {
            deep = linkedMapOf("z" to deep, "a" to 0)
        }
        val deepSorted = deep.toJsonString(JsonSerializeOptions(sortKeys = true))
        assertTrue(deepSorted.startsWith("""{"a":0,"z":{"a":0,"z":"""))
        assertTrue(deepSorted.contains("""{"a":1,"z":2}"""))
        assertEquals(deep, Json.parseObject(deepSorted))

        // Non-string keys and null keys handled safely under sortKeys = true
        val mixedKeys: Map<Any?, Any?> = linkedMapOf(2 to "two", null to "skip", 1 to "one", "0" to "zero")
        assertEquals("""{"0":"zero","1":"one","2":"two"}""", Json.stringify(mixedKeys, JsonSerializeOptions(sortKeys = true)))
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

        // Non-finite Double/Float values must be rejected consistently with JsonSerializeException (: IllegalArgumentException)
        val nonFiniteEx: IllegalArgumentException = assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(Double.NaN) }
        assertTrue(nonFiniteEx.message!!.contains("non-finite"))
        assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(Double.POSITIVE_INFINITY) }
        assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(Double.NEGATIVE_INFINITY) }
        assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(Float.NaN) }
        assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(Float.POSITIVE_INFINITY) }
        assertFailsWith<JsonSerializeException> { Json.stringify(doubleArrayOf(1.0, Double.NaN)) }
        assertFailsWith<JsonSerializeException> { Json.stringify(floatArrayOf(1.0f, Float.POSITIVE_INFINITY)) }
        assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(doubleArrayOf(1.0, Double.NaN)) }
        assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(floatArrayOf(1.0f, Float.NEGATIVE_INFINITY)) }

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
    fun containersArraysPrettySortKeysAndDeepNesting() {
        // Non-RandomAccess list (Iterable-backed) + Set + Sequence + Object/Primitive arrays
        val doc: JMMap = linkedMapOf(
            "z" to 1,
            "a" to linkedMapOf(
                "emoji" to "🚀",
                "nested" to linkedMapOf("d" to 4, "b" to 2, "c" to 3)
            ),
            "emptyObj" to emptyMap<String, Any?>(),
            "emptyArr" to emptyList<Any?>(),
            "seqList" to SequentialOnlyList(listOf(1, "two", null)),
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
        assertContentEquals(doc.toJsonString(JsonSerializeOptions.PRETTY).encodeToByteArray(), doc.toJsonBytes(JsonSerializeOptions.PRETTY))
        assertContentEquals(doc.toJsonString(JsonSerializeOptions(sortKeys = true)).encodeToByteArray(), doc.toJsonBytes(JsonSerializeOptions(sortKeys = true)))
        assertContentEquals(
            doc.toJsonString(JsonSerializeOptions(pretty = true, indent = "→·", sortKeys = true)).encodeToByteArray(),
            doc.toJsonBytes(JsonSerializeOptions(pretty = true, indent = "→·", sortKeys = true))
        )
        val longIndent = " ".repeat(40)
        assertContentEquals(
            doc.toJsonString(JsonSerializeOptions(pretty = true, indent = longIndent)).encodeToByteArray(),
            doc.toJsonBytes(JsonSerializeOptions(pretty = true, indent = longIndent))
        )

        // List<JMap>.toJsonBytes and Sequence<JMap>.toJsonBytes
        val rows: List<JMap> = listOf(
            linkedMapOf("z" to 1, "a" to "日本語"),
            linkedMapOf("b" to 2, "a" to "🚀")
        )
        assertContentEquals(rows.toJsonString(JsonSerializeOptions(sortKeys = true)).encodeToByteArray(), rows.toJsonBytes(JsonSerializeOptions(sortKeys = true)))
        assertContentEquals(
            rows.asSequence().toJsonString(JsonSerializeOptions(pretty = true, sortKeys = true)).encodeToByteArray(),
            rows.asSequence().toJsonBytes(JsonSerializeOptions(pretty = true, sortKeys = true))
        )

        // Direct wire round-trip: JMap -> toJsonBytes() -> Json.parseObject(bytes)
        val wireDoc: JMap = buildJsonObject {
            "user.name" set "Ada Lovelace 🚀"
            "user.locale" set "ar-KW / العربية"
            "metrics.counts" set listOf<Any>(0, -1, 42, 9_007_199_254_740_993L)
            "flags.active" set true
            "flags.deleted" set false
            "flags.note" set null
        }
        val wireBytes = wireDoc.toJsonBytes(JsonSerializeOptions(sortKeys = true))
        assertEquals(wireDoc, Json.parseObject(wireBytes))

        // Deep nesting (>= 70 levels, crossing shallow/iterative depth-64 handoff with primitive arrays & long indent)
        var deep: JMMap = linkedMapOf(
            "z" to intArrayOf(1, 2, 3),
            "dbls" to doubleArrayOf(-0.0, 2.5),
            "chars" to charArrayOf('X', '\n'),
            "empty" to longArrayOf(),
            "a" to "leaf-日本語-🚀"
        )
        repeat(70) {
            deep = linkedMapOf("z" to deep, "a" to it)
        }
        val deepCompactBytes = assertUtf8Parity(deep, sortKeys = true, label = "deep compact sorted")
        val deepCompactStr = deepCompactBytes.decodeToString()
        assertTrue(deepCompactStr.startsWith("""{"a":69,"z":{"a":68,"z":"""))
        assertTrue(deepCompactStr.contains("\"dbls\":[-0.0,2.5]"))
        assertTrue(deepCompactStr.contains("\"chars\":[\"X\",\"\\n\"]"))
        assertTrue(deepCompactStr.contains("\"empty\":[]"))
        assertUtf8Parity(deep, pretty = true, indent = "  ", sortKeys = true, label = "deep pretty sorted")
        assertUtf8Parity(deep, pretty = true, indent = "→", label = "deep pretty utf8 indent")
        assertUtf8Parity(deep, pretty = true, indent = " ".repeat(20), label = "deep pretty long indent")
        assertEquals(deep["a"], Json.parseObject(deepCompactBytes)["a"])

        // Skewed array (huge first element, tiny remaining elements) serializes & round-trips accurately
        val skewed = ArrayList<JMap>(501).apply {
            add(linkedMapOf<String, Any?>("blob" to "x".repeat(20_000)))
            repeat(500) { i -> add(linkedMapOf<String, Any?>("id" to i)) }
        }
        val skewedJson = skewed.toJsonString()
        val reparsedSkewed = Json.parseArray(skewedJson)
        assertEquals(501, reparsedSkewed.size)
        assertEquals(20_000, withJson { reparsedSkewed.str("[0].blob")?.length })
        assertEquals(499, withJson { reparsedSkewed.int("[500].id") })

        // Nested Sequence<*> inside JMap & List (shallow and deep >= 70) across String, Appendable, ByteArray, and sink
        val nestedSeqDoc: JMap = linkedMapOf(
            "seq" to sequenceOf(1, "two", linkedMapOf("k" to sequenceOf(true, null))),
            "emptySeq" to emptySequence<Any?>()
        )
        val expectedNestedSeq = """{"seq":[1,"two",{"k":[true,null]}],"emptySeq":[]}"""
        assertEquals(expectedNestedSeq, nestedSeqDoc.toJsonString())
        assertUtf8Parity(nestedSeqDoc, label = "nested sequence shallow")
        val nestedSeqAppend = CountingAppendable()
        nestedSeqDoc.writeJsonTo(nestedSeqAppend)
        assertEquals(expectedNestedSeq, nestedSeqAppend.toString())
        val nestedSeqChunks = ArrayList<Byte>()
        nestedSeqDoc.writeJsonBytesTo { b, o, l -> for (idx in o until o + l) nestedSeqChunks.add(b[idx]) }
        assertContentEquals(expectedNestedSeq.encodeToByteArray(), nestedSeqChunks.toByteArray())

        var deepSeq: JMMap = linkedMapOf("leaf" to sequenceOf(10, 20))
        repeat(70) { deepSeq = linkedMapOf("n" to deepSeq) }
        assertUtf8Parity(deepSeq, label = "nested sequence deep")
        assertEquals(listOf<Any?>(10, 20), Json.parseObject(deepSeq.toJsonBytes()).findAll("leaf").single())

        // Non-string, null, and colliding-toString() map keys match Json.stringify
        val mixedKeys: Map<Any?, Any?> = linkedMapOf(2 to "two", null to "skip", 1 to "one", "0" to "zero")
        assertUtf8Parity(mixedKeys, label = "mixed keys")
        assertUtf8Parity(mixedKeys, sortKeys = true, label = "mixed keys sorted")
        val collidingKeys: Map<Any?, Any?> = linkedMapOf(1 to "int", "1" to "str", "0" to "zero")
        assertEquals("""{"0":"zero","1":"int","1":"str"}""", Json.stringify(collidingKeys, JsonSerializeOptions(sortKeys = true)))
        assertUtf8Parity(collidingKeys, sortKeys = true, label = "colliding toString keys sorted")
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

        val expectedSorted = objs.toJsonLines(JsonSerializeOptions(sortKeys = true)).encodeToByteArray()
        assertContentEquals(expectedSorted, objs.toJsonLinesBytes(JsonSerializeOptions(sortKeys = true)))
        assertContentEquals(expectedSorted, objs.asSequence().toJsonLinesBytes(JsonSerializeOptions(sortKeys = true)))

        // Arbitrary values via Json.stringifyLinesToBytes
        val mixed: List<Any?> = listOf(objs[0], listOf(1, 2), "text", 42, null, true)
        val mixedBytes = Json.stringifyLinesToBytes(mixed)
        assertContentEquals(Json.stringifyLines(mixed).encodeToByteArray(), mixedBytes)
        assertContentEquals(mixedBytes, Json.stringifyLinesToBytes(mixed.asSequence()))
        assertEquals(mixed, Json.parseLines(mixedBytes.decodeToString()).toList())

        // Appendable NDJSON writers: Iterable<JMap>.writeJsonLinesTo & Json.writeLinesTo(Sequence)
        val iterLinesSink = CountingAppendable()
        objs.writeJsonLinesTo(iterLinesSink, JsonSerializeOptions(sortKeys = true))
        assertEquals(objs.toJsonLines(JsonSerializeOptions(sortKeys = true)), iterLinesSink.toString())
        val seqAnyLinesSink = CountingAppendable()
        Json.writeLinesTo(mixed.asSequence(), seqAnyLinesSink, JsonSerializeOptions(sortKeys = true))
        assertEquals(Json.stringifyLines(mixed, JsonSerializeOptions(sortKeys = true)), seqAnyLinesSink.toString())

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
        bigDoc.writeJsonBytesTo(JsonSerializeOptions(pretty = true, indent = "  ", sortKeys = true), out = sink1::accept)
        assertContentEquals(bigDoc.toJsonBytes(JsonSerializeOptions(pretty = true, indent = "  ", sortKeys = true)), sink1.toByteArray())
        assertTrue(sink1.calls > 4, "Expected multiple 4 KB flushes, got ${sink1.calls}")
        assertTrue(sink1.maxChunkLen <= 4096, "Chunk exceeded 4 KB: ${sink1.maxChunkLen}")
        assertEquals(4096, sink1.maxBackingSize, "Scratch buffer must stay fixed at 4 KB")

        // 2. Oversized >4 KB indent still stays bounded at 4 KB chunks
        val giantIndent = " ".repeat(5000)
        val smallObj: JMap = linkedMapOf("k" to 1)
        val indentSink = RecordingSink()
        smallObj.writeJsonBytesTo(JsonSerializeOptions(pretty = true, indent = giantIndent), out = indentSink::accept)
        assertContentEquals(smallObj.toJsonBytes(JsonSerializeOptions(pretty = true, indent = giantIndent)), indentSink.toByteArray())
        assertEquals(4096, indentSink.maxBackingSize)

        // 3. List<JMap>, Sequence<JMap>, and Json.writeBytesTo parity (including deep nesting >= 70)
        var deep: JMMap = linkedMapOf("z" to hugeUtf8.take(500), "a" to 1)
        repeat(70) { deep = linkedMapOf("z" to deep, "a" to it) }
        val deepSink = RecordingSink()
        Json.writeBytesTo(deep, JsonSerializeOptions(sortKeys = true)) { b, o, l -> deepSink.accept(b, o, l) }
        assertContentEquals(Json.stringifyToBytes(deep, JsonSerializeOptions(sortKeys = true)), deepSink.toByteArray())
        assertEquals(4096, deepSink.maxBackingSize)

        val rows: List<JMap> = List(300) { i ->
            linkedMapOf("z" to i, "msg" to "row-$i-日本語-🚀")
        }
        val listSink = RecordingSink()
        rows.writeJsonBytesTo(JsonSerializeOptions(sortKeys = true), out = listSink::accept)
        assertContentEquals(rows.toJsonBytes(JsonSerializeOptions(sortKeys = true)), listSink.toByteArray())

        val seqSink = RecordingSink()
        rows.asSequence().writeJsonBytesTo(out = seqSink::accept)
        assertContentEquals(rows.asSequence().toJsonBytes(), seqSink.toByteArray())

        // 4. Multi-record NDJSON streaming via writeJsonLinesBytesTo and Json.writeLinesBytesTo
        val ndjsonSink = RecordingSink()
        rows.asSequence().writeJsonLinesBytesTo(JsonSerializeOptions(sortKeys = true), out = ndjsonSink::accept)
        assertContentEquals(rows.asSequence().toJsonLinesBytes(JsonSerializeOptions(sortKeys = true)), ndjsonSink.toByteArray())
        assertTrue(ndjsonSink.calls >= 2)
        assertEquals(4096, ndjsonSink.maxBackingSize)

        val iterNdjsonSink = RecordingSink()
        rows.writeJsonLinesBytesTo(out = iterNdjsonSink::accept)
        assertContentEquals(rows.toJsonLinesBytes(), iterNdjsonSink.toByteArray())

        val anyLines: List<Any?> = listOf(rows[0], listOf(1, 2), "text 🚀", 42, null, true)
        val anySeqSink = RecordingSink()
        Json.writeLinesBytesTo(anyLines.asSequence(), JsonSerializeOptions(sortKeys = true), out = anySeqSink::accept)
        assertContentEquals(Json.stringifyLinesToBytes(anyLines, JsonSerializeOptions(sortKeys = true)), anySeqSink.toByteArray())

        val anyIterSink = RecordingSink()
        Json.writeLinesBytesTo(anyLines, out = anyIterSink::accept)
        assertContentEquals(Json.stringifyLinesToBytes(anyLines), anyIterSink.toByteArray())

        // 5. Deterministic 2-/3-/4-byte UTF-8 sequences straddling the 4089..4096 scratch limit:
        //    appendEscapedStringSlow flushes before writing when p > 4089, so EVERY individual chunk
        //    must decode cleanly with throwOnInvalidSequence = true (never splitting a code point).
        for (sample in listOf("é", "中", "🚀", "\u0007")) {
            for (pad in 4086..4095) {
                val str = "a".repeat(pad) + sample + "z".repeat(24)
                val validChunks = ArrayList<ByteArray>()
                Json.writeBytesTo(str) { b, o, l ->
                    assertTrue(l in 1..4096 && b.size == 4096)
                    val copy = b.copyOfRange(o, o + l)
                    copy.decodeToString(throwOnInvalidSequence = true) // must never split a UTF-8 sequence
                    validChunks.add(copy)
                }
                assertTrue(validChunks.size >= 2, "Expected >=2 chunks for pad=$pad, sample=$sample")
                val reassembled = ByteArray(validChunks.sumOf { it.size })
                var dst = 0
                for (c in validChunks) {
                    c.copyInto(reassembled, destinationOffset = dst)
                    dst += c.size
                }
                assertContentEquals(Json.stringifyToBytes(str), reassembled, "Boundary mismatch pad=$pad sample=$sample")
            }
        }

        // 6. Empty NDJSON streams emit zero callbacks; scalar null emits one callback
        val emptySink = RecordingSink()
        emptySequence<JMap>().writeJsonLinesBytesTo(out = emptySink::accept)
        Json.writeLinesBytesTo(emptyList<Any?>(), out = emptySink::accept)
        assertEquals(0, emptySink.calls)

        val nullSink = RecordingSink()
        Json.writeBytesTo(null, out = nullSink::accept)
        assertContentEquals("null".encodeToByteArray(), nullSink.toByteArray())
        assertEquals(1, nullSink.calls)
    }

    @Test
    fun strictTypesRejectsUnsupportedValuesAndKeysAcrossAllEnginesSortModesAndDepths() {
        val strict = JsonSerializeOptions(strictTypes = true)
        val strictSorted = JsonSerializeOptions(sortKeys = true, strictTypes = true)

        val badRoot = SampleUser(1)
        val badValueDoc: JMap = linkedMapOf("user" to SampleUser(1))
        val badListElem: JMap = linkedMapOf("items" to listOf<Any?>(1, SampleUser(2)))
        val badSeqElem: JMap = linkedMapOf("seq" to sequenceOf<Any?>(SampleUser(3)))
        val deepBadValue = deepMap(70, SampleUser(4))

        // Size >= 2 maps ensure sortKeys = true exercises sortedMapEntries / writeMapSorted
        val nonStringKeyMap: Map<Any?, Any?> = linkedMapOf("a" to 1, 2 to "two")
        val nullKeyMap: Map<Any?, Any?> = linkedMapOf("a" to 1, null to "skip")
        val onlyNullKeyMap: Map<Any?, Any?> = linkedMapOf(null to "skip")
        val deepNonStringKey = deepMap(70, linkedMapOf<Any?, Any?>("a" to 1, 2 to "two"))
        val deepNullKey = deepMap(70, linkedMapOf<Any?, Any?>("a" to 1, null to "skip"))

        // Default strictTypes = false keeps lenient .toString() / skip behavior
        assertEquals("""{"user":"SampleUser(id=1)"}""", badValueDoc.toJsonString())
        assertEquals("""{"user":"SampleUser(id=1)"}""", badValueDoc.toJsonBytes().decodeToString())
        assertEquals("""{"a":1,"2":"two"}""", Json.stringify(nonStringKeyMap))
        assertEquals("""{"a":1}""", Json.stringify(nullKeyMap))

        val badInputs = listOf<Any>(
            badRoot, badValueDoc, badListElem, badSeqElem, deepBadValue,
            nonStringKeyMap, nullKeyMap, onlyNullKeyMap, deepNonStringKey, deepNullKey
        )
        for (opts in listOf(strict, strictSorted)) {
            for (bad in badInputs) {
                assertFailsWith<JsonSerializeException> { Json.stringify(bad, opts) }
                assertFailsWith<JsonSerializeException> { Json.stringifyToBytes(bad, opts) }
                assertFailsWith<JsonSerializeException> { Json.writeTo(bad, StringBuilder(), opts) }
                assertFailsWith<JsonSerializeException> { Json.writeTo(bad, CountingAppendable(), opts) }
                assertFailsWith<JsonSerializeException> { Json.writeBytesTo(bad, opts) { _, _, _ -> } }
                assertFailsWith<JsonSerializeException> { Json.stringifyLines(listOf(bad), opts) }
                assertFailsWith<JsonSerializeException> { Json.stringifyLinesToBytes(listOf(bad), opts) }
                assertFailsWith<JsonSerializeException> { Json.writeLinesTo(listOf(bad), CountingAppendable(), opts) }
                assertFailsWith<JsonSerializeException> { Json.writeLinesBytesTo(listOf(bad), opts) { _, _, _ -> } }
            }
        }

        // JMap / List<JMap> / Sequence<JMap> extensions enforce strictTypes identically
        assertFailsWith<JsonSerializeException> { badValueDoc.toJsonString(strict) }
        assertFailsWith<JsonSerializeException> { badValueDoc.toJsonBytes(strict) }
        assertFailsWith<JsonSerializeException> { badValueDoc.writeJsonTo(CountingAppendable(), strict) }
        assertFailsWith<JsonSerializeException> { badValueDoc.writeJsonBytesTo(strict) { _, _, _ -> } }
        assertFailsWith<JsonSerializeException> { listOf(badValueDoc).toJsonLines(strict) }
        assertFailsWith<JsonSerializeException> { sequenceOf(badValueDoc).toJsonLinesBytes(strict) }
        assertFailsWith<JsonSerializeException> { listOf(badValueDoc).writeJsonLinesTo(CountingAppendable(), strict) }
        assertFailsWith<JsonSerializeException> { sequenceOf(badValueDoc).writeJsonLinesBytesTo(strict) { _, _, _ -> } }

        // Valid JSON types (all primitives, Char/CharArray, all 8 primitive arrays, JsonNumber, Set, Sequence, deep) succeed
        val validDoc: JMap = linkedMapOf(
            "s" to "ok",
            "b" to true,
            "by" to 1.toByte(),
            "sh" to 2.toShort(),
            "i" to 42,
            "l" to 9_007_199_254_740_993L,
            "d" to 3.25,
            "f" to 1.5f,
            "n" to JsonNumber("19.95"),
            "c" to 'A',
            "cEsc" to '"',
            "nil" to null,
            "set" to linkedSetOf(1, 2),
            "seq" to sequenceOf("x", "y"),
            "objArr" to arrayOf<Any?>("a", 1, null),
            "ints" to intArrayOf(1, 2),
            "longs" to longArrayOf(3L),
            "dbls" to doubleArrayOf(1.5),
            "flts" to floatArrayOf(2.5f),
            "bools" to booleanArrayOf(true, false),
            "bytes" to byteArrayOf(7),
            "shorts" to shortArrayOf(8),
            "chars" to charArrayOf('A', '"', '\n')
        )
        assertEquals(validDoc.toJsonString(), validDoc.toJsonString(strict))
        assertContentEquals(validDoc.toJsonBytes(), validDoc.toJsonBytes(strict))
        assertUtf8Parity(validDoc, sortKeys = true, strictTypes = true, label = "validDoc strict sorted")
        assertUtf8Parity('"', strictTypes = true, label = "root escaped char")
        assertUtf8Parity(deepMap(70, 'Z'), sortKeys = true, strictTypes = true, label = "deep valid strict")

        // NDJSON writers always ignore pretty/indent while honoring sortKeys and strictTypes
        val prettyStrictSorted = JsonSerializeOptions(pretty = true, indent = "    ", sortKeys = true, strictTypes = true)
        val lines: List<JMap> = listOf(linkedMapOf("b" to 2, "a" to 1), linkedMapOf("d" to 4, "c" to 3))
        val expectedLines = "{\"a\":1,\"b\":2}\n{\"c\":3,\"d\":4}"
        assertEquals(expectedLines, lines.toJsonLines(prettyStrictSorted))
        assertContentEquals(expectedLines.encodeToByteArray(), lines.toJsonLinesBytes(prettyStrictSorted))
        val linesOut = CountingAppendable()
        lines.writeJsonLinesTo(linesOut, prettyStrictSorted)
        assertEquals(expectedLines, linesOut.toString())
        val sinkBytes = ArrayList<Byte>()
        lines.writeJsonLinesBytesTo(prettyStrictSorted) { b, o, l -> for (idx in o until o + l) sinkBytes.add(b[idx]) }
        assertContentEquals(expectedLines.encodeToByteArray(), sinkBytes.toByteArray())
    }

    @Test
    fun midStreamErrorsAfter4KbFlushThrowJsonSerializeExceptionCleanly() {
        // 9 KB guarantees multiple 4 KB streaming flushes (Utf8ByteBuffer flushes at 4090 bytes)
        val bigPad = "x".repeat(9_000)

        val badNaN: JMap = linkedMapOf("pad" to bigPad, "bad" to Double.NaN)
        val badCyclic: JMMap = linkedMapOf("pad" to bigPad)
        badCyclic["self"] = badCyclic
        val badStrict: JMap = linkedMapOf("pad" to bigPad, "bad" to SampleUser(7))

        val cases: List<Pair<JMap, JsonSerializeOptions>> = listOf(
            badNaN to JsonSerializeOptions.DEFAULT,
            badCyclic to JsonSerializeOptions.DEFAULT,
            badStrict to JsonSerializeOptions(strictTypes = true)
        )

        for ((doc, opts) in cases) {
            // 1. Appendable streaming (writeJsonTo) flushes >4 KB chunk, then throws cleanly
            val appendOut = CountingAppendable()
            assertFailsWith<JsonSerializeException> { doc.writeJsonTo(appendOut, opts) }
            assertTrue(appendOut.sb.length >= 4096, "Expected >=4 KB flushed before mid-stream failure")

            // 2. Fixed 4 KB UTF-8 sink (writeJsonBytesTo) emits >=1 chunk, then throws cleanly
            var byteFlushes = 0
            var bytesEmitted = 0
            assertFailsWith<JsonSerializeException> {
                doc.writeJsonBytesTo(opts) { _, _, len ->
                    byteFlushes++
                    bytesEmitted += len
                }
            }
            assertTrue(byteFlushes >= 1 && bytesEmitted >= 4096, "Expected >=4 KB UTF-8 flushed before mid-stream failure")
        }

        // 3. NDJSON streaming (writeJsonLinesTo / writeJsonLinesBytesTo): valid >4 KB record 1, failing record 2
        val records: List<JMap> = listOf(
            linkedMapOf("pad" to bigPad),
            linkedMapOf("bad" to Double.POSITIVE_INFINITY)
        )
        val linesOut = CountingAppendable()
        assertFailsWith<JsonSerializeException> { records.writeJsonLinesTo(linesOut) }
        assertTrue(linesOut.sb.length >= 4096)

        var ndjsonBytes = 0
        assertFailsWith<JsonSerializeException> {
            records.writeJsonLinesBytesTo { _, _, len -> ndjsonBytes += len }
        }
        assertTrue(ndjsonBytes >= 4096)
    }
}

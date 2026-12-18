package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract test suite for JSON & NDJSON parsing across `String`, UTF-8 `ByteArray`, and pooled slices:
 * - RFC 8259 syntax, BOM, surrogate escapes, depth limits, `STANDARD` vs. `EXACT` numbers, and `*OrNull`
 * - Direct UTF-8 RFC 3629 validation, error-offset parity, and seeded String/ByteArray fuzzers
 * - `JsonParseOptions(allowDuplicateKeys = false)` across shallow and deep (`>= 64`) objects
 * - Lazy NDJSON / JSON Lines parsing (`parseLines`, `parseObjectLines`) and RFC 8259 blank-line parity
 */
class JsonParserTest {

    @Test
    fun numberClassificationBoundaries() {
        assertEquals(0, Json.parseAny("0"))
        assertEquals(Int.MAX_VALUE, Json.parseAny("2147483647"))
        assertEquals(Int.MAX_VALUE.toLong() + 1, Json.parseAny("2147483648"))
        assertEquals(Int.MIN_VALUE, Json.parseAny("-2147483648"))
        assertEquals(Int.MIN_VALUE.toLong() - 1, Json.parseAny("-2147483649"))
        assertEquals(Long.MAX_VALUE, Json.parseAny("9223372036854775807"))
        assertEquals(JsonNumber("9223372036854775808"), Json.parseAny("9223372036854775808"))
        assertEquals(Long.MIN_VALUE, Json.parseAny("-9223372036854775808"))
        assertEquals(JsonNumber("-9223372036854775809"), Json.parseAny("-9223372036854775809"))

        assertEquals(100.0, Json.parseAny("1e2"))
        assertEquals(0.5, Json.parseAny("5E-1"))
        assertEquals(-1.5, Json.parseAny("-1.5"))
        assertEquals(JsonNumber("1e2"), Json.parseAny("1e2", EXACT_OPTIONS))
        assertEquals(JsonNumber("1e999"), Json.parseAny("1e999"))
        assertEquals(JsonNumber("-1e999"), Json.parseAny("-1e999"))
    }

    @Test
    fun negativeZeroAndUnderflowAreNotSilentlyLost() {
        val negZero = Json.stringify(Json.parseAny("-0"))
        assertTrue(negZero == "-0" || negZero == "-0.0", "-0 must keep its sign when re-serialized, got $negZero")

        for (token in listOf("1e-999", "-1e-999", "123e-999", "0.000001e-400")) {
            val d = Json.parseAny(token) as? Double
            assertFalse(d != null && d == 0.0, "'$token' silently became zero in STANDARD mode")
        }
    }

    @Test
    fun utf8BomIsAccepted() {
        assertEquals(1, Json.parseObject("\uFEFF{\"a\":1}")["a"])
    }

    @Test
    fun bomEdgeCases() {
        assertEquals(listOf<Any?>(1), Json.parseAny("\uFEFF[1]"))
        assertEquals(listOf<Any?>(1), Json.parseAny("\uFEFF \n [1]"))
        assertEquals("\uFEFF", (Json.parseAny("[\"\uFEFF\"]") as List<*>)[0], "a BOM inside a string is data")
        assertEquals("\uFEFF", Json.parseAny("\"\\uFEFF\""))
        for (bad in listOf("\uFEFF", "\uFEFF\uFEFF[1]", "[1]\uFEFF", "[\uFEFF1]", "\uFEFF\u00A0[1]")) {
            assertFailsWith<JsonParseException>("BOM edge case of ${bad.length} chars") { Json.parseAny(bad) }
        }
    }

    @Test
    fun validDocumentsCorpus() {
        val valid = listOf(
            "[]", "{}", " \t\r\n[ 1 , 2 ] \n", "\"x\"", "0", "-0", "true", "null",
            "[1E2]", "[1e+2]", "[-0.0]", "{\"\":1}", "[\"\\/\"]", "[\"\\u0000\"]", "[1.5e-10]",
            "{\"a\":{\"b\":[{},[]]}}", "[\"\\uD83D\\uDE00\"]", "[\"\u007f\"]", "[\"\\u00e9\",\"é\"]",
            "[0,-1,10,-10,1e0]"
        )
        for (s in valid) {
            val v = Json.parseAny(s, EXACT_OPTIONS)
            val t = Json.stringify(v)
            assertEquals(t, Json.stringify(Json.parseAny(t, EXACT_OPTIONS)), "not idempotent for '$s'")
        }
    }

    @Test
    fun invalidDocumentsCorpus() {
        val invalid = listOf(
            "", "   ", "[", "]", "{", "}", "[1,]", "[,1]", "{\"a\":1,}", "{,}", "{\"a\" 1}", "{\"a\":}",
            "{a:1}", "{'a':1}", "[01]", "[-]", "[.5]", "[1.e1]", "[+1]", "[NaN]", "[Infinity]", "[tru]",
            "[nul]", "[truee]", "[\"\\x\"]", "[\"\\u12\"]", "\"unterminated", "[\"\\", "{\"a\":1}{\"b\":2}",
            "[1 2]", "/*c*/[]", "[\"a\tb\"]", "\u00A0[]", "[1,2", "{\"a\":1 \"b\":2}", "[1e5.5]", "[0x10]",
            "[\"\\ud800\"]", "[\"\\udc00\"]", "[1]]", "-", "1.", ".1", "--1", "1e", "[\"\\uD83D\\u0041\"]"
        )
        for (bad in invalid) {
            val e = assertFailsWith<JsonParseException>("should reject: ${bad.take(40)}") { Json.parseAny(bad) }
            assertTrue(e.position in 0..bad.length, "position ${e.position} out of range for '${bad.take(40)}'")
        }
        for (notObject in listOf("[]", "1", "null", "\"s\"", "true")) {
            assertFailsWith<JsonParseException> { Json.parseObject(notObject) }
        }
    }

    @Test
    fun duplicateKeysLastWins() {
        val m = Json.parseObject("""{"a":1,"b":0,"a":2}""")
        assertEquals(2, m.size)
        assertEquals(2, m["a"])
    }

    @Test
    fun depthLimitsAreExactAndNeverOverflowTheStack() {
        fun arrays(n: Int) = "[".repeat(n) + "]".repeat(n)
        fun objects(n: Int) = "{\"a\":".repeat(n) + "1" + "}".repeat(n)

        Json.parseAny(arrays(512))
        Json.parseAny(objects(512))
        assertFailsWith<JsonParseException> { Json.parseAny(arrays(513)) }
        assertFailsWith<JsonParseException> { Json.parseAny(objects(513)) }

        Json.parseAny(arrays(3), maxDepth = 3)
        assertFailsWith<JsonParseException> { Json.parseAny(arrays(4), maxDepth = 3) }
        assertFailsWith<JsonParseException> { Json.parseAny("[]", maxDepth = 0) }
        assertEquals(1, Json.parseAny("1", maxDepth = 0))
        assertFailsWith<JsonParseException> { Json.parseAny("1", JsonParseOptions(maxDepth = -1)) }
        assertFailsWith<JsonParseException> { Json.parseObject("{}", JsonParseOptions(maxDepth = -1)) }
        assertFailsWith<JsonParseException> { Json.parseAny("1".encodeToByteArray(), JsonParseOptions(maxDepth = -1)) }
        assertFailsWith<JsonParseException> { Json.parseObject("{}".encodeToByteArray(), JsonParseOptions(maxDepth = -1)) }

        assertFailsWith<JsonParseException> { Json.parseAny(arrays(200_000)) }
        assertFailsWith<JsonParseException> { Json.parseAny(objects(200_000)) }
    }

    @Test
    fun hugeMaxDepthNeverCrashesTheParser() {
        if (!TestConfig.RUN_STACK_STRESS) return
        val text = "[".repeat(100_000) + "]".repeat(100_000)
        neverErrors("parse 100k-deep arrays with maxDepth = Int.MAX_VALUE") {
            Json.parseAny(text, maxDepth = Int.MAX_VALUE)
        }
    }

    @Test
    fun largeInputsParse() {
        val bigArray = buildString {
            append('[')
            for (i in 0 until 200_000) {
                if (i > 0) append(',')
                append(i)
            }
            append(']')
        }
        val list = Json.parseAny(bigArray) as List<*>
        assertEquals(200_000, list.size)
        assertEquals(199_999, list.last())

        val bigObject = buildString {
            append('{')
            for (i in 0 until 100_000) {
                if (i > 0) append(',')
                append("\"k").append(i).append("\":").append(i)
            }
            append('}')
        }
        assertEquals(100_000, Json.parseObject(bigObject).size)

        val longStr = "x".repeat(2_000_000)
        assertEquals(longStr, Json.parseAny(Json.stringify(longStr)))
    }

    @Test
    fun fastDoubleParserIsBitExactAndPreservesExactMode() {
        val samples = listOf(
            "0.0" to 0.0,
            "0.1" to 0.1,
            "19.95" to 19.95,
            "-19.95" to -19.95,
            "0.000123" to 0.000123,
            "123456.789" to 123456.789,
            "1e-7" to 1e-7,
            "1e-15" to 1e-15,
            "999999999999999e-15" to 0.999999999999999,
            "1.5e15" to 1.5e15,
            "1.0000000000000000" to 1.0,
            "0.00000000000000000001e20" to 1.0,
            "1e21" to 1e21,
            "3.14159265358979323846" to 3.141592653589793
        )
        for ((raw, expected) in samples) {
            assertEquals(expected, Json.parseAny(raw), "STANDARD fast double mismatch for '$raw'")
            assertEquals(JsonNumber(raw), Json.parseAny(raw, EXACT_OPTIONS), "EXACT must preserve '$raw'")
        }

        val negZeroDbl = Json.parseAny("-0.0") as Double
        assertTrue(negZeroDbl == 0.0 && 1.0 / negZeroDbl < 0.0, "-0.0 must stay negative zero")
        val negZeroExp = Json.parseAny("-0.00e5") as Double
        assertTrue(negZeroExp == 0.0 && 1.0 / negZeroExp < 0.0, "-0.00e5 must stay negative zero")
        assertEquals(JsonNumber("-0"), Json.parseAny("-0"))
        assertEquals(JsonNumber("1e-999"), Json.parseAny("1e-999"))
        assertEquals(JsonNumber("1e999"), Json.parseAny("1e999"))
        assertEquals(JsonNumber("1.5e999999999999"), Json.parseAny("1.5e999999999999"))
    }

    @Test
    fun parseArrayHandlesValidInvalidBomAndExactMode() {
        val arr = Json.parseArray("""[1, "two", {"k": 19.95}, null]""", EXACT_OPTIONS)
        assertEquals(4, arr.size)
        assertEquals(1, arr[0])
        assertEquals("two", arr[1])
        assertEquals(JsonNumber("19.95"), withJson { arr.num("[2].k") })
        assertNull(arr[3])

        assertEquals(listOf<Any?>(1, 2), Json.parseArray("\uFEFF [1, 2]"))
        assertEquals(listOf<Any?>(listOf<Any?>(1)), Json.parseArray("[[1]]", maxDepth = 2))
        assertFailsWith<JsonParseException> { Json.parseArray("[[[1]]]", maxDepth = 2) }

        for (notArray in listOf("{}", "1", "null", "\"s\"", "true")) {
            assertFailsWith<JsonParseException>("parseArray should reject '$notArray'") {
                Json.parseArray(notArray)
            }
        }
    }

    @Test
    fun parseObjectOrNullAndParseArrayOrNullBehaveConsistently() {
        assertEquals<JMap?>(mapOf("a" to 1), Json.parseObjectOrNull("""{"a":1}"""))
        assertEquals<JMap?>(mapOf("a" to 1), Json.parseObjectOrNull("""{"a":1}""".encodeToByteArray()))
        val slicedObj = "zz{\"a\":1}zz".encodeToByteArray()
        assertEquals<JMap?>(mapOf("a" to 1), Json.parseObjectOrNull(slicedObj, 2, 7))

        assertNull(Json.parseObjectOrNull("""{"a":}"""))
        assertNull(Json.parseObjectOrNull("""[1,2]"""))
        assertNull(Json.parseObjectOrNull("null"))
        assertNull(Json.parseObjectOrNull("""{"a":1}""", JsonParseOptions(maxDepth = 0)))
        assertNull(Json.parseObjectOrNull("""[1,2]""".encodeToByteArray()))
        assertNull(Json.parseObjectOrNull(slicedObj, 2, 6))

        assertEquals<List<Any?>?>(listOf(1, 2), Json.parseArrayOrNull("""[1,2]"""))
        assertEquals<List<Any?>?>(listOf(1, 2), Json.parseArrayOrNull("""[1,2]""".encodeToByteArray()))
        val slicedArr = "zz[1,2]zz".encodeToByteArray()
        assertEquals<List<Any?>?>(listOf(1, 2), Json.parseArrayOrNull(slicedArr, 2, 5))

        assertNull(Json.parseArrayOrNull("""[1,]"""))
        assertNull(Json.parseArrayOrNull("""{"a":1}"""))
        assertNull(Json.parseArrayOrNull("null"))
        assertNull(Json.parseArrayOrNull("""[1,2]""", JsonParseOptions(maxDepth = 0)))
        assertNull(Json.parseArrayOrNull("""{"a":1}""".encodeToByteArray()))
        assertNull(Json.parseArrayOrNull(slicedArr, 2, 4))
    }

    @Test
    fun loneSurrogateEscapesParseBackLeniently() {
        for (lone in loneSurrogateSamples()) {
            val out = try {
                Json.stringify(lone)
            } catch (e: Exception) {
                continue // rejecting is acceptable
            }
            val back = Json.parseAny(out, JsonParseOptions(strictSurrogates = false)) as String
            assertEquals(lone.length, back.length, "escape for ${lone.length}-char string must stay one unit per surrogate")
            assertTrue(back.none { it.isSurrogate() }, "lenient parse must replace lone surrogates")
        }
        assertEquals(
            "a\uFFFDb",
            Json.parseAny(
                Json.stringify(charArrayOf('a', Char(0xD83D), 'b').concatToString()),
                JsonParseOptions(strictSurrogates = false)
            )
        )
        assertEquals("\uD83D\uDE00", Json.parseAny(Json.stringify("\uD83D\uDE00")))
    }

    @Test
    fun parserFuzzOnlyEverThrowsJsonParseException() {
        val r = seededRng(1)
        repeat(4000) {
            val base = Json.stringify(randomJsonValue(r, 3), if (r.nextBoolean()) JsonSerializeOptions.PRETTY else JsonSerializeOptions.DEFAULT)
            var m = base
            repeat(r.nextInt(1, 4)) { m = mutateJsonText(m, r) }
            try {
                val v = Json.parseAny(m, EXACT_OPTIONS)
                val t = Json.stringify(v)
                assertEquals(t, Json.stringify(Json.parseAny(t, EXACT_OPTIONS)), "accepted mutant is not stable: ${m.take(80)}")
            } catch (e: JsonParseException) {
                assertTrue(e.position in 0..m.length, "bad position ${e.position} for ${m.take(80)}")
            }
        }
    }

    @Test
    fun randomDocumentsRoundTrip() {
        val r = seededRng(2)
        repeat(1500) {
            val v = randomJsonValue(r, 4)
            val s1 = Json.stringify(v)
            assertEquals(s1, Json.stringify(Json.parseAny(s1, EXACT_OPTIONS)), "compact EXACT round trip")
            assertEquals(
                s1,
                Json.stringify(Json.parseAny(Json.stringify(v, JsonSerializeOptions(pretty = true, indent = "\t")), EXACT_OPTIONS)),
                "pretty EXACT round trip"
            )
            val std = Json.stringify(Json.parseAny(s1))
            assertEquals(std, Json.stringify(Json.parseAny(std)), "STANDARD mode must be stable after one pass")
        }
    }

    @Test
    fun utf8ByteArrayParserMatchesStringParserAcrossCorpusAndSlices() {
        val samples = listOf(
            "{}",
            "[]",
            "{\"id\":42,\"ok\":true,\"no\":false,\"nil\":null,\"price\":19.95,\"neg\":-0,\"big\":999999999999999999999999999999}",
            "{\"ar\":\"مرحباً بالعالم 🚀\",\"ja\":\"東京都渋谷区\\n\\\"ビル\\\"\\\\8階\\t会議室\",\"zh\":\"实时同步🎯\",\"ko\":\"결제승인💎\",\"fr\":\"Résumé n°1\"}",
            "{\"items\":[{\"id\":1,\"k\":\"a\"},{\"id\":2,\"k\":\"b\"},{\"id\":3,\"k\":\"c\"}]}",
            "{\"escaped\":\"line1\\nline2\\t\\\"q\\\"\\\\slash\\/\\b\\f\\r\\u0041\\uD83D\\uDE00\"}",
            "{\"\":1,\"a\\nb\":\"مرحبا\\nعالم\"}"
        )

        for (raw in samples) {
            val utf8 = raw.encodeToByteArray()

            // Whole-array STANDARD & EXACT parity
            assertEquals(Json.parseAny(raw), Json.parseAny(utf8), "STANDARD parity for $raw")
            assertEquals(Json.parseAny(raw, EXACT_OPTIONS), Json.parseAny(utf8, EXACT_OPTIONS), "EXACT parity for $raw")

            // Pooled-buffer non-zero offset slice with surrounding garbage bytes (including invalid UTF-8)
            val padded = ByteArray(utf8.size + 10) { 0xFF.toByte() }
            utf8.copyInto(padded, destinationOffset = 5)
            assertEquals(Json.parseAny(raw), Json.parseAny(padded, 5, utf8.size), "slice STANDARD parity for $raw")
            assertEquals(Json.parseAny(raw, EXACT_OPTIONS), Json.parseAny(padded, 5, utf8.size, EXACT_OPTIONS), "slice EXACT parity for $raw")

            if (raw.startsWith("{")) {
                assertEquals(Json.parseObject(raw), Json.parseObject(utf8))
                assertEquals(Json.parseObject(raw), Json.parseObject(padded, 5, utf8.size))
            }
            if (raw.startsWith("[")) {
                assertEquals(Json.parseArray(raw), Json.parseArray(utf8))
                assertEquals(Json.parseArray(raw), Json.parseArray(padded, 5, utf8.size))
            }
        }

        // 3-byte UTF-8 BOM (EF BB BF) at start of whole array & slice
        val bomJson = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "{\"a\":1}".encodeToByteArray()
        assertEquals(1, Json.parseObject(bomJson)["a"])
        val bomPadded = byteArrayOf(0x80.toByte(), 0x80.toByte()) + bomJson + byteArrayOf(0xFF.toByte())
        assertEquals(1, Json.parseObject(bomPadded, 2, bomJson.size)["a"])

        // Unpaired surrogate escapes in UTF-8 bytes respect strictSurrogates
        val badSurrogate = """{"s":"\uD83D\u0041"}""".encodeToByteArray()
        assertFailsWith<JsonParseException> { Json.parseObject(badSurrogate) }
        assertEquals(
            "\uFFFDA",
            Json.parseObject(badSurrogate, JsonParseOptions(strictSurrogates = false))["s"]
        )

        // Slice bounds checks throw IndexOutOfBoundsException (never JsonParseException)
        val tiny = "{}".encodeToByteArray()
        assertFailsWith<IndexOutOfBoundsException> { Json.parseObject(tiny, -1, 2) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseObject(tiny, 0, -1) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseObject(tiny, 1, 2) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseObject(tiny, 3, 0) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseObjectOrNull(tiny, -1, 2) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseArrayOrNull(tiny, 0, 5) }

        // Relative byte offsets on slices (invalid token, truncated string/number, lone surrogate at boundary)
        val sliceBad = "XXXX{\"a\":@}YYYY".encodeToByteArray()
        val ex = assertFailsWith<JsonParseException> { Json.parseObject(sliceBad, 4, 7) }
        assertEquals(5, ex.position) // index of '@' within "{\"a\":@}"

        val truncStrBuf = "XXXX{\"a\":\"hello\"}YYYY".encodeToByteArray()
        val truncStrEx = assertFailsWith<JsonParseException> { Json.parseObject(truncStrBuf, 4, 10) }
        assertEquals(10, truncStrEx.position) // slice is "{\"a\":\"hell"

        val truncNumBuf = "XXXX{\"a\":123.45}YYYY".encodeToByteArray()
        val truncNumEx = assertFailsWith<JsonParseException> { Json.parseObject(truncNumBuf, 4, 9) }
        assertEquals(9, truncNumEx.position) // slice is "{\"a\":123."

        val truncSurBuf = "XXXX\"\\uD83D\\uDE00\"YYYY".encodeToByteArray()
        val truncSurEx = assertFailsWith<JsonParseException> { Json.parseAny(truncSurBuf, 4, 7) }
        assertEquals(1, truncSurEx.position) // slice is "\"\\uD83D" (lone high surrogate at boundary)

        // Empty, whitespace-only, and BOM-only ByteArray & slices
        val bomOnly = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val bomWsPadded = "XX".encodeToByteArray() + bomOnly + "  \t\nZZ".encodeToByteArray()
        for (emptyInput in listOf(ByteArray(0), "   \t\r\n".encodeToByteArray(), bomOnly)) {
            assertFailsWith<JsonParseException> { Json.parseAny(emptyInput) }
            assertFailsWith<JsonParseException> { Json.parseObject(emptyInput) }
            assertNull(Json.parseObjectOrNull(emptyInput))
            assertNull(Json.parseArrayOrNull(emptyInput))
        }
        assertFailsWith<JsonParseException> { Json.parseAny(bomWsPadded, 2, 0) }
        assertFailsWith<JsonParseException> { Json.parseObject(bomWsPadded, 2, 7) } // BOM + "  \t\n"
        assertNull(Json.parseObjectOrNull(bomWsPadded, 2, 7))

        // Trailing garbage after valid root primitives in UTF-8 ByteArray & slices
        val trailBool = assertFailsWith<JsonParseException> { Json.parseAny("true false".encodeToByteArray()) }
        assertEquals(5, trailBool.position)
        val trailNumSlice = "XXXX123 456YYYY".encodeToByteArray()
        val trailNumEx = assertFailsWith<JsonParseException> { Json.parseAny(trailNumSlice, 4, 7) }
        assertEquals(4, trailNumEx.position)

        // 2-way set-associative keyCache bucket eviction (k0/k60/k82/k121 all hash to bucket 37) + >64-char keys
        val longKey = "k".repeat(72)
        val cacheJson = "[{\"k0\":1,\"k60\":2,\"k82\":3,\"k121\":4,\"$longKey\":5}," +
            "{\"k0\":10,\"k60\":20,\"k82\":30,\"k121\":40,\"$longKey\":50}," +
            "{\"k121\":400,\"k82\":300,\"k60\":200,\"k0\":100,\"$longKey\":500}]"
        val cacheStr = Json.parseArray(cacheJson)
        val cacheBytes = Json.parseArray(cacheJson.encodeToByteArray())
        assertEquals(cacheStr, cacheBytes)
        assertEquals(100, withJson { cacheBytes.int("[2].k0") })
        assertEquals(500, withJson { cacheBytes.int("[2].$longKey") })

        // Depth-64 handoff & maxDepth boundaries on UTF-8 bytes
        for (d in listOf(63, 64, 65, 128)) {
            val nestedObj = ("{\"a\":".repeat(d) + "1" + "}".repeat(d)).encodeToByteArray()
            assertEquals(Json.parseObject(nestedObj.decodeToString()), Json.parseObject(nestedObj))
            assertFailsWith<JsonParseException> {
                Json.parseObject(nestedObj, JsonParseOptions(maxDepth = d - 1))
            }
            val nestedArr = ("[".repeat(d) + "1" + "]".repeat(d)).encodeToByteArray()
            assertEquals(Json.parseArray(nestedArr.decodeToString()), Json.parseArray(nestedArr))
            assertFailsWith<JsonParseException> {
                Json.parseArray(nestedArr, JsonParseOptions(maxDepth = d - 1))
            }
        }
    }

    @Test
    fun utf8ByteArrayParserRejectsMalformedRfc3629SequencesStrictly() {
        fun wrapStringBytes(vararg raw: Int): ByteArray {
            val out = ByteArray(raw.size + 2)
            out[0] = '"'.code.toByte()
            for (i in raw.indices) out[i + 1] = raw[i].toByte()
            out[out.lastIndex] = '"'.code.toByte()
            return out
        }

        val malformedVectors = listOf(
            // Stray continuation byte
            wrapStringBytes(0x80) to 1,
            wrapStringBytes(0xBF) to 1,
            // Overlong 2-byte encodings (0xC0, 0xC1)
            wrapStringBytes(0xC0, 0xAF) to 1,
            wrapStringBytes(0xC1, 0xBF) to 1,
            // Truncated & invalid-continuation (b2/b3) 2-byte / 3-byte / 4-byte sequences
            wrapStringBytes(0xC2) to 2, // quote byte fails continuation check at index 2
            wrapStringBytes(0xE2, 0x82) to 3,
            wrapStringBytes(0xE2, 0x82, 0x41) to 3,
            wrapStringBytes(0xF0, 0x9F, 0x98) to 4,
            wrapStringBytes(0xF0, 0x9F, 0x98, 0x41) to 4,
            wrapStringBytes(0xF1, 0x80, 0x41, 0x80) to 3,
            wrapStringBytes(0xF4, 0x80, 0x80, 0x41) to 4,
            // Overlong 3-byte (E0 80..9F)
            wrapStringBytes(0xE0, 0x80, 0x80) to 2,
            wrapStringBytes(0xE0, 0x9F, 0xBF) to 2,
            // UTF-16 surrogates encoded in UTF-8 (ED A0..BF)
            wrapStringBytes(0xED, 0xA0, 0x80) to 2,
            wrapStringBytes(0xED, 0xBF, 0xBF) to 2,
            // Overlong 4-byte (F0 80..8F)
            wrapStringBytes(0xF0, 0x80, 0x80, 0x80) to 2,
            wrapStringBytes(0xF0, 0x8F, 0xBF, 0xBF) to 2,
            // Code points above U+10FFFF (F4 90..BF, F5..FF)
            wrapStringBytes(0xF4, 0x90, 0x80, 0x80) to 2,
            wrapStringBytes(0xF5, 0x80, 0x80, 0x80) to 1,
            wrapStringBytes(0xFE) to 1,
            wrapStringBytes(0xFF) to 1,
            // Truncated right at end of buffer (no closing quote)
            byteArrayOf('"'.code.toByte(), 0xC2.toByte()) to 1,
            byteArrayOf('"'.code.toByte(), 0xE2.toByte(), 0x82.toByte()) to 1,
            byteArrayOf('"'.code.toByte(), 0xF0.toByte(), 0x9F.toByte(), 0x98.toByte()) to 1,
            // Stray non-ASCII byte outside string / truncated BOM
            byteArrayOf(0x80.toByte()) to 0,
            byteArrayOf(0xEF.toByte(), 0xBB.toByte()) to 0
        )

        for ((vec, expectedPos) in malformedVectors) {
            val ex = assertFailsWith<JsonParseException>("should reject malformed UTF-8 vector") {
                Json.parseAny(vec)
            }
            assertEquals(expectedPos, ex.position, "failing byte offset mismatch")
            assertNull(Json.parseObjectOrNull(vec))
        }

        // Valid RFC 3629 boundary code points must succeed (U+0080, U+07FF, U+0800, U+D7FF, U+E000, U+FFFF, U+10000, U+10FFFF)
        val validBoundary = listOf(
            "\u0080", "\u07FF", "\u0800", "\uD7FF", "\uE000", "\uFFFF",
            "\uD800\uDC00", "\uDBFF\uDFFF"
        )
        for (s in validBoundary) {
            val json = Json.stringify(s)
            val bytes = json.encodeToByteArray()
            assertEquals(s, Json.parseAny(bytes), "valid UTF-8 boundary failed")
        }
    }

    @Test
    fun utf8ParserFuzzMatchesStringParserAndOnlyThrowsJsonParseException() {
        val r = seededRng(18)
        // 1. Round-trip parity on 800 random documents (both direct and offset-sliced)
        repeat(800) {
            val doc = randomJsonValue(r, 4)
            val text = Json.stringify(doc, if (r.nextBoolean()) JsonSerializeOptions.PRETTY else JsonSerializeOptions.DEFAULT)
            val bytes = text.encodeToByteArray()
            assertEquals(Json.parseAny(text, EXACT_OPTIONS), Json.parseAny(bytes, EXACT_OPTIONS), "EXACT byte parity")
            assertEquals(Json.parseAny(text), Json.parseAny(bytes), "STANDARD byte parity")

            val padLeft = r.nextInt(0, 7)
            val padded = ByteArray(padLeft + bytes.size + 3) { 0xFF.toByte() }
            bytes.copyInto(padded, padLeft)
            assertEquals(Json.parseAny(text, EXACT_OPTIONS), Json.parseAny(padded, padLeft, bytes.size, EXACT_OPTIONS), "slice parity")
        }

        // 2. 2,000 raw byte mutations must only ever produce a valid value or JsonParseException with in-range position
        repeat(2000) {
            val base = Json.stringify(randomJsonValue(r, 3)).encodeToByteArray()
            val mutated = base.copyOf()
            if (mutated.isNotEmpty()) {
                repeat(r.nextInt(1, 4)) {
                    mutated[r.nextInt(mutated.size)] = r.nextInt(0, 256).toByte()
                }
            }
            try {
                val v = Json.parseAny(mutated, EXACT_OPTIONS)
                val re = Json.stringify(v)
                assertEquals(re, Json.stringify(Json.parseAny(re.encodeToByteArray(), EXACT_OPTIONS)))
            } catch (e: JsonParseException) {
                assertTrue(e.position in 0..mutated.size, "byte position ${e.position} out of range 0..${mutated.size}")
            }
        }
    }

    @Test
    fun utf8AndStringParserErrorMessageParityForEscapesAndNumbers() {
        // Invalid printable escape messages must match cleanly without doubled quotes
        for (badChar in listOf('x', 'q', '1', 'a', 'Z')) {
            val raw = """"\$badChar""""
            val strEx = assertFailsWith<JsonParseException> { Json.parseAny(raw) }
            val utf8Ex = assertFailsWith<JsonParseException> { Json.parseAny(raw.encodeToByteArray()) }

            assertEquals(strEx.position, utf8Ex.position, "position mismatch for '\\$badChar'")
            assertTrue(
                utf8Ex.message!!.contains("Invalid escape '\\$badChar'"),
                "unexpected UTF-8 escape error: ${utf8Ex.message}"
            )
            assertFalse(
                utf8Ex.message!!.contains("\\'$badChar'"),
                "doubled quotes in UTF-8 escape error: ${utf8Ex.message}"
            )
        }

        // Non-ASCII byte after backslash in UTF-8 bytes formats as hex byte label
        val nonAsciiEsc = byteArrayOf('"'.code.toByte(), '\\'.code.toByte(), 0xFF.toByte(), '"'.code.toByte())
        val nonAsciiEx = assertFailsWith<JsonParseException> { Json.parseAny(nonAsciiEsc) }
        assertEquals(2, nonAsciiEx.position)
        assertTrue(nonAsciiEx.message!!.contains("Invalid escape byte 0xFF"), "Got: ${nonAsciiEx.message}")

        // Invalid number syntax must be rejected at matching offsets in both String and ByteArray parsers
        val badNumbers = listOf("01", "-01", "00", "1.", "-1.", ".5", "1e", "1e+", "1e-", "-", "+1", "1.2.3")
        for (bad in badNumbers) {
            val strEx = assertFailsWith<JsonParseException>("String parser should reject '$bad'") {
                Json.parseAny(bad)
            }
            val utf8Ex = assertFailsWith<JsonParseException>("ByteArray parser should reject '$bad'") {
                Json.parseAny(bad.encodeToByteArray())
            }
            assertEquals(strEx.position, utf8Ex.position, "error position mismatch for invalid number '$bad'")
        }
    }

    @Test
    fun duplicateKeysDefaultLastWinsAndStrictModeRejectsAcrossAllParsers() {
        val strict = JsonParseOptions(allowDuplicateKeys = false)
        val payload = """{"role":"reader","role":"admin"}"""
        val bytes = payload.encodeToByteArray()

        // Default allowDuplicateKeys = true keeps last-wins behavior
        assertEquals("admin", Json.parseObject(payload).str("role"))
        assertEquals("admin", Json.parseObject(bytes).str("role"))

        // Strict mode rejects duplicate key and reports its exact start index
        val strEx = assertFailsWith<JsonParseException> { Json.parseObject(payload, strict) }
        assertTrue(strEx.message!!.contains("Duplicate JSON object key 'role'"), "Got: ${strEx.message}")
        assertEquals(17, strEx.position)

        val byteEx = assertFailsWith<JsonParseException> { Json.parseObject(bytes, strict) }
        assertTrue(byteEx.message!!.contains("Duplicate JSON object key 'role'"), "Got: ${byteEx.message}")
        assertEquals(17, byteEx.position)

        // Slice overload reports relative byte offset
        val framed = ("PREFIX" + payload + "SUFFIX").encodeToByteArray()
        val sliceEx = assertFailsWith<JsonParseException> {
            Json.parseObject(framed, offset = 6, length = bytes.size, options = strict)
        }
        assertEquals(17, sliceEx.position)

        // parseAny, parseArray, and *OrNull honor allowDuplicateKeys = false
        assertFailsWith<JsonParseException> { Json.parseAny(payload, strict) }
        assertFailsWith<JsonParseException> { Json.parseAny(bytes, strict) }
        assertFailsWith<JsonParseException> { Json.parseArray("[$payload]", strict) }
        assertFailsWith<JsonParseException> { Json.parseArray("[$payload]".encodeToByteArray(), strict) }
        assertNull(Json.parseObjectOrNull(payload, strict))
        assertNull(Json.parseObjectOrNull(bytes, strict))
        assertNull(Json.parseObjectOrNull(framed, 6, bytes.size, strict))
        assertNull(Json.parseArrayOrNull("[$payload]", strict))
        assertNull(Json.parseArrayOrNull("[$payload]".encodeToByteArray(), strict))
    }

    @Test
    fun duplicateKeysDetectNullValuesEscapedKeysUtf8KeysAndDeepNesting() {
        val strict = JsonParseOptions(allowDuplicateKeys = false)

        val cases = listOf(
            // First or second value is explicit JSON null (must use containsKey, not put != null)
            """{"a":null,"a":1}""" to "a",
            """{"a":1,"a":null}""" to "a",
            """{"a":null,"a":null}""" to "a",
            // Empty string key duplicates
            """{"":1,"":2}""" to "",
            // Escaped duplicate matching unescaped key (and reverse)
            """{"a":1,"\u0061":2}""" to "a",
            """{"\u0061":1,"a":2}""" to "a",
            // Multilingual UTF-8 & surrogate-pair emoji duplicates
            """{"مرحبا":1,"مرحبا":2}""" to "مرحبا",
            """{"🚀":1,"\uD83D\uDE80":2}""" to "🚀",
            // Nested object duplicate
            """{"outer":{"x":1,"y":2,"x":3}}""" to "x"
        )

        for ((raw, expectedKey) in cases) {
            val sEx = assertFailsWith<JsonParseException>("String failed to reject $raw") {
                Json.parseObject(raw, strict)
            }
            assertTrue(sEx.message!!.contains("Duplicate JSON object key '$expectedKey'"), "Got: ${sEx.message}")

            val bEx = assertFailsWith<JsonParseException>("UTF-8 bytes failed to reject $raw") {
                Json.parseObject(raw.encodeToByteArray(), strict)
            }
            assertTrue(bEx.message!!.contains("Duplicate JSON object key '$expectedKey'"), "Got: ${bEx.message}")
        }

        // Same key names in nested or sibling objects MUST be allowed
        val validNested = """{"a":{"a":1,"b":{"a":2}},"list":[{"a":3},{"a":4}]}"""
        assertEquals(2, Json.parseObject(validNested, strict).int("a.b.a"))
        assertEquals(2, Json.parseObject(validNested.encodeToByteArray(), strict).int("a.b.a"))

        // Deep nesting (>= 70 levels, crossing SHALLOW_PARSE_DEPTH = 64 into parseContainerIterative)
        val deepDup = buildString {
            repeat(70) { append("{\"n\":") }
            append("""{"k":null,"k":1}""")
            repeat(70) { append('}') }
        }
        val deepStrEx = assertFailsWith<JsonParseException> { Json.parseObject(deepDup, strict) }
        assertTrue(deepStrEx.message!!.contains("Duplicate JSON object key 'k'"))
        val deepByteEx = assertFailsWith<JsonParseException> { Json.parseObject(deepDup.encodeToByteArray(), strict) }
        assertTrue(deepByteEx.message!!.contains("Duplicate JSON object key 'k'"))

        val deepValid = buildString {
            repeat(70) { append("{\"n\":") }
            append("""{"k":1,"m":2}""")
            repeat(70) { append('}') }
        }
        assertEquals(1, Json.parseObject(deepValid, strict).findAll("k").single())
        assertEquals(1, Json.parseObject(deepValid.encodeToByteArray(), strict).findAll("k").single())

        // Deep array nesting (>= 70 levels, exercising ArrayFrame inside parseContainerIterative) with duplicate keys
        for ((innerObj, dupKey) in listOf("""{"":1,"":2}""" to "", """{"a":1,"b":2,"a":3}""" to "a")) {
            val deepArrDup = "[".repeat(70) + innerObj + "]".repeat(70)
            val arrStrEx = assertFailsWith<JsonParseException> { Json.parseArray(deepArrDup, strict) }
            assertTrue(arrStrEx.message!!.contains("Duplicate JSON object key '$dupKey'"))
            val arrByteEx = assertFailsWith<JsonParseException> { Json.parseArray(deepArrDup.encodeToByteArray(), strict) }
            assertTrue(arrByteEx.message!!.contains("Duplicate JSON object key '$dupKey'"))
        }

        // NDJSON parseLines / parseObjectLines report Line N: on duplicate keys
        val ndjson = "{\"ok\":1}\n\n{\"role\":\"reader\",\"role\":\"admin\"}"
        val ndStrEx = assertFailsWith<JsonParseException> {
            Json.parseObjectLines(ndjson, strict).toList()
        }
        assertTrue(ndStrEx.message!!.startsWith("Line 3: Duplicate JSON object key 'role'"), "Got: ${ndStrEx.message}")
        assertEquals(17, ndStrEx.position)

        val ndByteEx = assertFailsWith<JsonParseException> {
            Json.parseObjectLines(ndjson.encodeToByteArray(), strict).toList()
        }
        assertTrue(ndByteEx.message!!.startsWith("Line 3: Duplicate JSON object key 'role'"), "Got: ${ndByteEx.message}")
        assertEquals(17, ndByteEx.position)
    }

    @Test
    fun ndjsonRfc8259WhitespaceAndBomBlankLineParityBetweenStringAndBytes() {
        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        // 1. BOM-only blank line 1 is skipped identically on String and ByteArray
        val bomBlankStr = "\uFEFF   \t\n{\"id\":1}\n{\"id\":2}"
        val bomBlankBytes = bomBytes + "   \t\n{\"id\":1}\n{\"id\":2}".encodeToByteArray()

        assertEquals(listOf(1, 2), Json.parseObjectLines(bomBlankStr).map { it.int("id") }.toList())
        assertEquals(listOf(1, 2), Json.parseObjectLines(bomBlankBytes).map { it.int("id") }.toList())
        assertEquals(2, Json.parseLines(bomBlankStr).count())
        assertEquals(2, Json.parseLines(bomBlankBytes).count())

        // Standalone BOM-only input yields empty sequence on both String and ByteArray
        assertEquals(emptyList(), Json.parseLines("\uFEFF  \t").toList())
        assertEquals(emptyList(), Json.parseLines(bomBytes + "  \t".encodeToByteArray()).toList())

        // 2. Non-JSON Unicode whitespace (NBSP \u00A0, form feed \u000C) is NOT treated as blank
        for (nonJsonWs in listOf("\u00A0", "\u000C", "\u2003")) {
            val badStr = "$nonJsonWs\n{\"id\":1}"
            val badBytes = badStr.encodeToByteArray()

            val sAny = assertFailsWith<JsonParseException> { Json.parseLines(badStr).toList() }
            val bAny = assertFailsWith<JsonParseException> { Json.parseLines(badBytes).toList() }
            assertTrue(sAny.message!!.startsWith("Line 1: "), "Got: ${sAny.message}")
            assertTrue(bAny.message!!.startsWith("Line 1: "), "Got: ${bAny.message}")
            assertEquals(0, sAny.position)
            assertEquals(0, bAny.position)

            val sObj = assertFailsWith<JsonParseException> { Json.parseObjectLines(badStr).toList() }
            val bObj = assertFailsWith<JsonParseException> { Json.parseObjectLines(badBytes).toList() }
            assertTrue(sObj.message!!.startsWith("Line 1: "), "Got: ${sObj.message}")
            assertTrue(bObj.message!!.startsWith("Line 1: "), "Got: ${bObj.message}")
        }

        // 3. BOM on line 2 (not line 1) is NOT silently skipped as blank on either String or ByteArray
        val bomLine2Str = "{\"id\":1}\n\uFEFF   "
        val bomLine2Bytes = "{\"id\":1}\n".encodeToByteArray() + bomBytes + "   ".encodeToByteArray()
        val s2 = assertFailsWith<JsonParseException> { Json.parseObjectLines(bomLine2Str).toList() }
        val b2 = assertFailsWith<JsonParseException> { Json.parseObjectLines(bomLine2Bytes).toList() }
        assertTrue(s2.message!!.startsWith("Line 2: "), "Got: ${s2.message}")
        assertTrue(b2.message!!.startsWith("Line 2: "), "Got: ${b2.message}")
    }

    @Test
    fun ndjsonParseLinesAndWriteJsonLinesRoundTripAndShortCircuitLazily() {
        val ndjson = """
            {"z":1,"a":"first"}

               {"b":2,"a":"second"}
            [1, 2, 3]
            "hello"
            42
        """.trimIndent()

        // 1. parseLines skips blank lines and parses arbitrary JSON values
        val parsedAny = Json.parseLines(ndjson).toList()
        assertEquals(5, parsedAny.size)
        assertEquals(mapOf<String, Any?>("z" to 1, "a" to "first"), parsedAny[0])
        assertEquals(listOf<Any?>(1, 2, 3), parsedAny[2])
        assertEquals("hello", parsedAny[3])
        assertEquals(42, parsedAny[4])

        // 2. Lazy short-circuiting: malformed line #3 is never parsed when only taking 2 records
        val lazyLines = sequenceOf("""{"id":1}""", "", """{"id":2}""", "{BROKEN")
        val firstTwo = Json.parseObjectLines(lazyLines).take(2).toList()
        assertEquals(listOf(1, 2), firstTwo.map { it.int("id") })

        // Consuming the broken line throws JsonParseException with 1-based line number (counting blank lines) and exact column
        val brokenObjEx = assertFailsWith<JsonParseException> {
            Json.parseObjectLines(lazyLines).toList()
        }
        assertTrue(
            brokenObjEx.message!!.startsWith("Line 4: "),
            "Expected 'Line 4: ...' in parseObjectLines error, got: ${brokenObjEx.message}"
        )
        assertEquals(1, brokenObjEx.position)

        val brokenAnyEx = assertFailsWith<JsonParseException> {
            Json.parseLines("1\n\n  \n   @bad").toList()
        }
        assertTrue(
            brokenAnyEx.message!!.startsWith("Line 4: "),
            "Expected 'Line 4: ...' in parseLines error, got: ${brokenAnyEx.message}"
        )
        assertEquals(3, brokenAnyEx.position)

        // parseObjectLines rejects non-object lines with 1-based line number
        val nonObjEx = assertFailsWith<JsonParseException> {
            Json.parseObjectLines("\n[1,2,3]").toList()
        }
        assertTrue(
            nonObjEx.message!!.startsWith("Line 2: "),
            "Expected 'Line 2: ...' for non-object line, got: ${nonObjEx.message}"
        )
        assertEquals(0, nonObjEx.position)

        // 3. NumberMode.EXACT option forwarding
        val exactRows = Json.parseObjectLines(
            """{"price":19.95}""" + "\n" + """{"price":0.05}""",
            JsonParseOptions(numberMode = NumberMode.EXACT)
        ).toList()
        assertEquals(JsonNumber("20.00"), exactRows.sumExact("price"))

        // 4. toJsonLines / writeJsonLinesTo / Json.stringifyLines / Json.writeLinesTo
        val objs: List<JMap> = listOf(
            linkedMapOf("z" to 1, "a" to "x"),
            linkedMapOf("b" to 2, "a" to "y")
        )
        assertEquals("{\"z\":1,\"a\":\"x\"}\n{\"b\":2,\"a\":\"y\"}", objs.toJsonLines())
        assertEquals("{\"a\":\"x\",\"z\":1}\n{\"a\":\"y\",\"b\":2}", objs.asSequence().toJsonLines(JsonSerializeOptions(sortKeys = true)))

        val sink = CountingAppendable()
        objs.asSequence().writeJsonLinesTo(sink, JsonSerializeOptions(sortKeys = true))
        assertEquals("{\"a\":\"x\",\"z\":1}\n{\"a\":\"y\",\"b\":2}", sink.toString())

        val roundTripped = Json.parseObjectLines(sink.toString()).toList()
        assertEquals(objs, roundTripped)

        // Empty collections produce empty string / no output
        assertEquals("", emptyList<JMap>().toJsonLines())
        assertEquals("", emptySequence<Any?>().let { Json.stringifyLines(it) })
        val emptySink = CountingAppendable()
        Json.writeLinesTo(emptyList<Any?>(), emptySink)
        assertEquals("", emptySink.toString())
    }

    @Test
    fun ndjsonUtf8BytesAndSlicesParseLazilyWithBomCrlfAndLineNumbers() {
        // 1. UTF-8 BOM + CRLF + blank lines + multilingual + trailing newline
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val body = "{\"id\":1,\"msg\":\"مرحبا 🚀\"}\r\n\r\n  \t \n{\"id\":2,\"msg\":\"日本語\"}\r\n"
        val bytesWithBom = bom + body.encodeToByteArray()
        val parsedObjs = Json.parseObjectLines(bytesWithBom).toList()
        assertEquals(2, parsedObjs.size)
        assertEquals("مرحبا 🚀", parsedObjs[0].str("msg"))
        assertEquals("日本語", parsedObjs[1].str("msg"))

        // 2. Pooled-buffer slice [offset, offset + length) with arbitrary values and standalone CR
        val inner = "1\r\r[2,3]\n\"ok 🚀\""
        val framed = ("NOISE" + inner + "TAIL").encodeToByteArray()
        val sliceSeq = Json.parseLines(framed, offset = 5, length = inner.encodeToByteArray().size)
        assertEquals(listOf<Any?>(1, listOf<Any?>(2, 3), "ok 🚀"), sliceSeq.toList())
        // Re-iterable Sequence check
        assertEquals(3, sliceSeq.count())

        // 3. Lazy short-circuiting before a broken line + 1-based line number & byte column on failure
        val badNdjson = "{\"id\":1}\r\n\r\n{\"id\":2}\n   {BROKEN".encodeToByteArray()
        val firstTwo = Json.parseObjectLines(badNdjson).take(2).toList()
        assertEquals(listOf(1, 2), firstTwo.map { it.int("id") })

        val objErr = assertFailsWith<JsonParseException> { Json.parseObjectLines(badNdjson).toList() }
        assertTrue(objErr.message!!.startsWith("Line 4: "), "Got: ${objErr.message}")
        assertEquals(4, objErr.position)

        val anyErr = assertFailsWith<JsonParseException> {
            Json.parseLines("1\n\n  \n   @bad".encodeToByteArray()).toList()
        }
        assertTrue(anyErr.message!!.startsWith("Line 4: "), "Got: ${anyErr.message}")
        assertEquals(3, anyErr.position)

        // Rejects non-object line in parseObjectLines(ByteArray) with 1-based line number
        val nonObjErr = assertFailsWith<JsonParseException> {
            Json.parseObjectLines("\n[1,2]".encodeToByteArray()).toList()
        }
        assertTrue(nonObjErr.message!!.startsWith("Line 2: "), "Got: ${nonObjErr.message}")
        assertEquals(0, nonObjErr.position)

        // 4. Eager IndexOutOfBoundsException on invalid slice bounds (before iterating)
        assertFailsWith<IndexOutOfBoundsException> { Json.parseLines(framed, -1, 2) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseLines(framed, 0, framed.size + 1) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseObjectLines(framed, framed.size, 1) }

        // 5. Empty bytes & NumberMode.EXACT + round-trip with toJsonLinesBytes()
        assertEquals(emptyList(), Json.parseLines(ByteArray(0)).toList())
        assertEquals(emptyList(), Json.parseObjectLines(ByteArray(0)).toList())
        val wireLines = parsedObjs.toJsonLinesBytes(JsonSerializeOptions(sortKeys = true))
        assertEquals(parsedObjs, Json.parseObjectLines(wireLines).toList())

        // 6. Non-zero-offset UTF-8 slices starting with BOM (data line 1 & BOM-only blank line 1)
        val bomSliceBody = bom + "{\"id\":7}\n{\"id\":8}".encodeToByteArray()
        val bomSliceFramed = "HDR:".encodeToByteArray() + bomSliceBody + ":END".encodeToByteArray()
        assertEquals(
            listOf(7, 8),
            Json.parseObjectLines(bomSliceFramed, offset = 4, length = bomSliceBody.size).map { it.int("id") }.toList()
        )
        val bomBlankSliceBody = bom + "  \t\n{\"id\":9}".encodeToByteArray()
        val bomBlankSliceFramed = "HDR:".encodeToByteArray() + bomBlankSliceBody + ":END".encodeToByteArray()
        assertEquals(
            listOf(9),
            Json.parseObjectLines(bomBlankSliceFramed, offset = 4, length = bomBlankSliceBody.size).map { it.int("id") }.toList()
        )

        // 7. Concatenated JSON objects on a single NDJSON line fail with Line N: on both String & ByteArray
        val concatNdjson = "{\"ok\":1}\n{\"a\":1}{\"b\":2}"
        val concatStrEx = assertFailsWith<JsonParseException> { Json.parseObjectLines(concatNdjson).toList() }
        val concatByteEx = assertFailsWith<JsonParseException> { Json.parseObjectLines(concatNdjson.encodeToByteArray()).toList() }
        assertTrue(concatStrEx.message!!.startsWith("Line 2: "), "Got: ${concatStrEx.message}")
        assertTrue(concatByteEx.message!!.startsWith("Line 2: "), "Got: ${concatByteEx.message}")
        assertEquals(7, concatStrEx.position)
        assertEquals(7, concatByteEx.position)

        // 8. Mid-stream maxDepth & strictSurrogates = false forwarding on String & ByteArray NDJSON readers
        val depthNdjson = "{\"a\":1}\n{\"a\":{\"b\":{\"c\":1}}}"
        val depthOpts = JsonParseOptions(maxDepth = 2)
        val depthStrEx = assertFailsWith<JsonParseException> { Json.parseObjectLines(depthNdjson, depthOpts).toList() }
        val depthByteEx = assertFailsWith<JsonParseException> { Json.parseObjectLines(depthNdjson.encodeToByteArray(), depthOpts).toList() }
        assertTrue(depthStrEx.message!!.startsWith("Line 2: "), "Got: ${depthStrEx.message}")
        assertTrue(depthByteEx.message!!.startsWith("Line 2: "), "Got: ${depthByteEx.message}")

        val surNdjson = "{\"s\":\"ok\"}\n{\"s\":\"\\uD83D\\u0041\"}"
        val lenientOpts = JsonParseOptions(strictSurrogates = false)
        assertEquals(listOf("ok", "\uFFFDA"), Json.parseObjectLines(surNdjson, lenientOpts).map { it.str("s") }.toList())
        assertEquals(listOf("ok", "\uFFFDA"), Json.parseObjectLines(surNdjson.encodeToByteArray(), lenientOpts).map { it.str("s") }.toList())
        assertEquals(listOf<Any?>("\uFFFDA"), Json.parseLines("\"\\uD83D\\u0041\"", lenientOpts).toList())
        assertEquals(listOf<Any?>("\uFFFDA"), Json.parseLines("\"\\uD83D\\u0041\"".encodeToByteArray(), lenientOpts).toList())
    }
}

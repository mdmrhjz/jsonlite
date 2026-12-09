package jsonlite

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reusable contract + regression suite for jsonlite.
 *
 * - Complements JsonLiteTest (readable example tests) and JsonJoinAndLazyTest (joins, lazy sequences,
 *   shape, and Json namespace); this file holds the fuzzers, oracles, and policy-gated suites.
 *   Only the public API is used.
 * - Written against the *intended* behaviour, so it fails on versions that have the known bugs.
 * - Where a behaviour is a legitimate design decision, flip the switch in [ContractPolicy]
 *   (false = accept the legacy behaviour; the affected test is then skipped).
 * - Kotlin Multiplatform: only kotlin.test, kotlin.random and the public jsonlite API are used, so this file
 *   belongs in commonTest and runs on every target. Nothing relies on platform number formatting or on Int and
 *   Double being distinct at runtime (they are not on Kotlin/JS).
 * - Tests that deliberately build 10k+-deep or cyclic structures are gated by [ContractPolicy.STACK_HOSTILE_TESTS].
 *   On Kotlin/Native a stack overflow aborts the process instead of failing a single test, so set it to false
 *   there and run those tests on JVM/JS.
 * - All randomness is seeded, so failures are reproducible.
 */
object ContractPolicy {
    /** putAt must not silently replace an existing scalar/list/map when the path needs another container type. */
    val STRICT_PUTAT_CONFLICTS = true

    /** diff / join / Json.equals / Json.key treat 1, 1L, 1.0 and JsonNumber("1.00") as the same number. */
    val NUMERIC_EQUALITY_BY_VALUE = true

    /** A join alias that collides with an existing field of the left row is an error. */
    val JOIN_ALIAS_COLLISION_THROWS = true

    /** STANDARD mode never turns "-0" into 0 or a non-zero decimal underflow into 0.0. */
    val NO_SILENT_NUMBER_LOSS = true

    /** A leading UTF-8 BOM (U+FEFF) is ignored by the parser (RFC 8259 allows this). */
    val ACCEPT_UTF8_BOM = true

    /** deepCopy / Json.copy also copies arrays and non-List iterables (Set) instead of sharing them with the source. */
    val DEEPCOPY_COPIES_ARRAYS_AND_SETS = true

    /** applyDiff either applies every operation or leaves the document untouched. */
    val APPLYDIFF_IS_ATOMIC = true

    /** LCS diff stays minimal for more than 1000 edits / huge lists (no silent fallback to an index diff). */
    val LCS_MINIMAL_BEYOND_1000_EDITS = true

    /**
     * Runs tests that build 10k+-deep or cyclic structures to catch unguarded recursion.
     * Set to false on Kotlin/Native, where a stack overflow kills the whole test process.
     */
    val STACK_HOSTILE_TESTS = true
}

@Suppress("UNCHECKED_CAST")
class JsonLiteContractTest {

    private val exact = JsonParseOptions(numberMode = NumberMode.EXACT)

    private fun rng(salt: Int) = Random(0x5EED + salt)

    /** The block must throw an Exception. An Error (StackOverflowError, OOM, ...) counts as a failure. */
    private fun expectException(what: String, block: () -> Unit): Exception {
        try {
            block()
        } catch (t: Throwable) {
            if (t is Exception) return t
            fail("$what: threw ${t::class.simpleName} (an Error) instead of an Exception")
        }
        fail("$what: expected an exception but none was thrown")
    }

    /** The block may succeed or throw an Exception, but must never die with an Error. */
    private fun neverErrors(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (t !is Exception) fail("$what: threw ${t::class.simpleName} (an Error)")
        }
    }

    private fun sgn(i: Int) = if (i < 0) -1 else if (i > 0) 1 else 0

    private fun ids(rows: List<JMap>): List<Int?> = rows.map { it.int("id") }

    // =========================================================================
    // 1. PARSER
    // =========================================================================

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
        assertEquals(JsonNumber("1e2"), Json.parseAny("1e2", exact))
        assertEquals(JsonNumber("1e999"), Json.parseAny("1e999"))
        assertEquals(JsonNumber("-1e999"), Json.parseAny("-1e999"))
    }

    @Test
    fun negativeZeroAndUnderflowAreNotSilentlyLost() {
        if (!ContractPolicy.NO_SILENT_NUMBER_LOSS) return
        val negZero = Json.stringify(Json.parseAny("-0"))
        assertTrue(negZero == "-0" || negZero == "-0.0", "-0 must keep its sign when re-serialized, got $negZero")

        for (token in listOf("1e-999", "-1e-999", "123e-999", "0.000001e-400")) {
            val d = Json.parseAny(token) as? Double
            assertFalse(d != null && d == 0.0, "'$token' silently became zero in STANDARD mode")
        }
    }

    @Test
    fun utf8BomIsAccepted() {
        if (!ContractPolicy.ACCEPT_UTF8_BOM) return
        assertEquals(1, Json.parseObject("\uFEFF{\"a\":1}")["a"])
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
            val v = Json.parseAny(s, exact)
            val t = Json.stringify(v)
            assertEquals(t, Json.stringify(Json.parseAny(t, exact)), "not idempotent for '$s'")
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

        assertFailsWith<JsonParseException> { Json.parseAny(arrays(200_000)) }
        assertFailsWith<JsonParseException> { Json.parseAny(objects(200_000)) }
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

    // ---- random JSON generators --------------------------------------------

    private fun randomString(r: Random): String {
        val alphabet = listOf(
            "a", "b", "Z", "0", " ", "\"", "\\", "/", "\n", "\r", "\t", "\u0001", "\u001f", "\u007f",
            "é", "漢", "\uD83D\uDE00", "\u2028", ".", "[", "]", "'", "*"
        )
        return buildString { repeat(r.nextInt(0, 8)) { append(alphabet[r.nextInt(alphabet.size)]) } }
    }

    private fun randomNumber(r: Random): Any {
        val decimals = mutableListOf("0.5", "-1.25e10", "1E-7", "0.0", "3.14159265358979323846")
        if (ContractPolicy.NO_SILENT_NUMBER_LOSS) decimals += "-0"
        return when (r.nextInt(7)) {
            0 -> r.nextInt(-5, 5)
            1 -> r.nextInt()
            2 -> r.nextLong()
            3 -> JsonNumber("123456789012345678901234567890")
            4 -> JsonNumber(decimals[r.nextInt(decimals.size)])
            5 -> r.nextDouble(-1e6, 1e6)
            else -> listOf(0.1, 1e21, 1e-7, Double.MAX_VALUE, Double.MIN_VALUE, -0.0)[r.nextInt(6)]
        }
    }

    private fun randomJson(r: Random, depth: Int): Any? {
        val pick = if (depth <= 0) r.nextInt(5) else r.nextInt(7)
        return when (pick) {
            0 -> null
            1 -> r.nextBoolean()
            2 -> randomString(r)
            3, 4 -> randomNumber(r)
            5 -> ArrayList<Any?>().also { l -> repeat(r.nextInt(0, 5)) { l += randomJson(r, depth - 1) } }
            else -> LinkedHashMap<String, Any?>().also { m ->
                repeat(r.nextInt(0, 5)) { m[randomString(r)] = randomJson(r, depth - 1) }
            }
        }
    }

    private fun mutateText(s: String, r: Random): String {
        if (s.isEmpty()) return "x"
        val junk = "{}[],:\"\\ 0-.eE+tfnu/\u0000\u0001\n\t\u00e9"
        val i = r.nextInt(s.length)
        return when (r.nextInt(5)) {
            0 -> s.removeRange(i, i + 1)
            1 -> s.substring(0, i) + junk[r.nextInt(junk.length)] + s.substring(i)
            2 -> s.substring(0, i)
            3 -> s.substring(0, i) + junk[r.nextInt(junk.length)] + s.substring(i + 1)
            else -> s + junk[r.nextInt(junk.length)]
        }
    }

    @Test
    fun parserFuzzOnlyEverThrowsJsonParseException() {
        val r = rng(1)
        repeat(4000) {
            val base = Json.stringify(randomJson(r, 3), pretty = r.nextBoolean())
            var m = base
            repeat(r.nextInt(1, 4)) { m = mutateText(m, r) }
            try {
                val v = Json.parseAny(m, exact)
                val t = Json.stringify(v)
                assertEquals(t, Json.stringify(Json.parseAny(t, exact)), "accepted mutant is not stable: ${m.take(80)}")
            } catch (e: JsonParseException) {
                assertTrue(e.position in 0..m.length, "bad position ${e.position} for ${m.take(80)}")
            }
        }
    }

    @Test
    fun randomDocumentsRoundTrip() {
        val r = rng(2)
        repeat(1500) {
            val v = randomJson(r, 4)
            val s1 = Json.stringify(v)
            assertEquals(s1, Json.stringify(Json.parseAny(s1, exact)), "compact EXACT round trip")
            assertEquals(
                s1,
                Json.stringify(Json.parseAny(Json.stringify(v, pretty = true, indent = "\t"), exact)),
                "pretty EXACT round trip"
            )
            val std = Json.stringify(Json.parseAny(s1))
            assertEquals(std, Json.stringify(Json.parseAny(std)), "STANDARD mode must be stable after one pass")
        }
    }

    // =========================================================================
    // 2. SERIALIZER
    // =========================================================================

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
            doc.toJsonString(pretty = true)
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

    private fun loneSurrogateSamples(): List<String> = listOf(
        charArrayOf('a', Char(0xD83D), 'b').concatToString(),
        charArrayOf('a', Char(0xDE00), 'b').concatToString(),
        charArrayOf(Char(0xD83D)).concatToString()
    )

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
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        val m = LinkedHashMap<String, Any?>()
        m["self"] = m
        expectException("serialize cyclic map") { m.toJsonString() }
        expectException("deepCopy cyclic map") { m.deepCopy() }

        val l = ArrayList<Any?>()
        l.add(l)
        expectException("serialize cyclic list") { Json.stringify(l) }
        expectException("deepCopy cyclic list") { mapOf("l" to l).deepCopy() }
    }

    @Test
    fun veryDeepStructuresNeverCrashWithAnError() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        var deep: Any? = 1
        repeat(100_000) { deep = arrayListOf(deep) }
        val d = deep
        neverErrors("serialize 100k-deep structure") { Json.stringify(d) }
        neverErrors("deepCopy 100k-deep structure") { Json.copy(d) }
    }

    // =========================================================================
    // 3. JsonNumber
    // =========================================================================

    @Test
    fun jsonNumberValidation() {
        val bad = listOf(
            "", "-", "+1", "01", "00", "-01", "1.", ".5", "1e", "1e+", "1.e1", "NaN", "Infinity",
            "-Infinity", " 1", "1 ", "0x10", "--1", "1.2.3", "1,5", "\u0661"
        )
        for (s in bad) assertFailsWith<IllegalArgumentException>("should reject '$s'") { JsonNumber(s) }
        for (s in listOf("0", "-0", "1", "-1", "0.0", "1E2", "1e+2", "1e-2", "0.5e0", "1.5E-10", "123456789012345678901234567890")) {
            JsonNumber(s)
        }
    }

    @Test
    fun jsonNumberEqualityIsLexicalAndComparisonIsNumeric() {
        assertEquals(JsonNumber("1.0"), JsonNumber("1.0"))
        assertEquals(JsonNumber("1.0").hashCode(), JsonNumber("1.0").hashCode())
        assertFalse(JsonNumber("1.0") == JsonNumber("1.00"))

        val table = listOf(
            Triple("1", "1.0", 0), Triple("1.0", "1.00", 0), Triple("100", "1e2", 0), Triple("1E2", "1e+2", 0),
            Triple("0", "-0", 0), Triple("0.0", "-0.000", 0), Triple("0.1", "0.10", 0),
            Triple("-1", "1", -1), Triple("1", "-1", 1), Triple("-2", "-1", -1), Triple("0.09", "0.1", -1),
            Triple("12", "123", -1), Triple("5", "49", -1), Triple("1e-5", "1e-6", 1),
            Triple("1e1000", "1e999", 1), Triple("-1e1000", "-1e999", -1), Triple("1e-1000", "1e-999", -1),
            Triple("123456789012345678901234567890", "123456789012345678901234567891", -1),
            Triple("0.30000000000000004", "0.3", 1), Triple("-0.5", "-0.05", -1), Triple("0.5", "-0.05", 1),
            Triple("9.99", "10", -1), Triple("10", "9.99", 1),
            Triple("1e999999999999999999999", "1e999999999999999999998", 1),
            Triple("-1e999999999999999999999", "0", -1)
        )
        for ((a, b, e) in table) {
            val x = JsonNumber(a)
            val y = JsonNumber(b)
            assertEquals(e, sgn(x.compareTo(y)), "$a <=> $b")
            assertEquals(-e, sgn(y.compareTo(x)), "$b <=> $a")
            assertEquals(e == 0, x.numericallyEquals(y), "$a numericallyEquals $b")
        }
    }

    /** Plain decimal normal form (no exponent): sign, no leading zeros, no trailing fractional zeros. */
    private fun plain(raw: String): String {
        var s = raw
        val neg = s.startsWith("-")
        if (neg) s = s.substring(1)
        val dot = s.indexOf('.')
        var ip = if (dot < 0) s else s.substring(0, dot)
        var fp = if (dot < 0) "" else s.substring(dot + 1)
        ip = ip.trimStart('0').ifEmpty { "0" }
        fp = fp.trimEnd('0')
        val body = if (fp.isEmpty()) ip else "$ip.$fp"
        return if (neg && body != "0") "-$body" else body
    }

    private fun hasExponent(raw: String) = raw.contains('e') || raw.contains('E')

    @Test
    fun jsonNumberArithmeticTable() {
        val add = listOf(
            Triple("0.1", "0.2", "0.3"), Triple("1", "-1", "0"), Triple("-1", "1", "0"),
            Triple("1.5", "1.5", "3"), Triple("-0.5", "0.25", "-0.25"), Triple("100", "-0.01", "99.99"),
            Triple("0.1", "-0.1", "0"), Triple("123.456", "876.544", "1000"), Triple("-5", "-7", "-12"),
            Triple("1e2", "1e-2", "100.01"), Triple("0", "0", "0"), Triple("-0", "0", "0"),
            Triple("5", "-0", "5"), Triple("0.000", "12", "12"), Triple("9.99", "0.01", "10"),
            Triple("999999999999999999999999999999", "1", "1000000000000000000000000000000"),
            Triple("1e30", "1", "1000000000000000000000000000001"),
            Triple("1e-30", "1e-30", "0.000000000000000000000000000002")
        )
        for ((a, b, expected) in add) {
            val r = JsonNumber(a) + JsonNumber(b)
            assertTrue(r.numericallyEquals(JsonNumber(expected)), "$a + $b = $r, expected $expected")
            if (!hasExponent(r.raw)) assertEquals(plain(expected), plain(r.raw), "$a + $b")
            val back = JsonNumber(b) + JsonNumber(a)
            assertTrue(back.numericallyEquals(r), "addition must commute: $a + $b")
        }

        val sub = listOf(
            Triple("1", "1.5", "-0.5"), Triple("5", "5", "0"), Triple("0", "7", "-7"),
            Triple("1e30", "1e30", "0"), Triple("0.3", "0.1", "0.2")
        )
        for ((a, b, expected) in sub) {
            val r = JsonNumber(a) - JsonNumber(b)
            assertTrue(r.numericallyEquals(JsonNumber(expected)), "$a - $b = $r, expected $expected")
        }

        assertEquals("-5", (-JsonNumber("5")).raw)
        assertEquals("5", (-JsonNumber("-5")).raw)
        assertEquals("0", (-JsonNumber("0")).raw)
        assertEquals("0", (-JsonNumber("-0")).raw)
        assertTrue((-JsonNumber("1e5")).numericallyEquals(JsonNumber("-100000")))
        assertEquals("0", JsonNumber.ZERO.raw)
    }

    private fun pow10(n: Int): Long {
        var r = 1L
        repeat(n) { r *= 10 }
        return r
    }

    private fun fmtScaled(m: Long, scale: Int): String {
        val neg = m < 0
        val digits = (if (neg) (-m).toString() else m.toString()).padStart(scale + 1, '0')
        val body = if (scale == 0) digits
        else digits.substring(0, digits.length - scale) + "." + digits.substring(digits.length - scale)
        return if (neg) "-$body" else body
    }

    @Test
    fun jsonNumberAgainstLongOracle() {
        val r = rng(3)
        repeat(2000) {
            val m1 = r.nextLong(-1_000_000_000_000L, 1_000_000_000_001L)
            val m2 = r.nextLong(-1_000_000_000_000L, 1_000_000_000_001L)
            val s1 = r.nextInt(0, 7)
            val s2 = r.nextInt(0, 7)
            val scale = maxOf(s1, s2)
            val v1 = m1 * pow10(scale - s1)
            val v2 = m2 * pow10(scale - s2)

            fun token(m: Long, s: Int) = if (r.nextBoolean()) fmtScaled(m, s) else "${m}e-$s"
            val t1 = token(m1, s1)
            val t2 = token(m2, s2)
            val a = JsonNumber(t1)
            val b = JsonNumber(t2)

            assertEquals(sgn(v1.compareTo(v2)), sgn(a.compareTo(b)), "compare $t1 <=> $t2")

            val sum = a + b
            val expectedSum = fmtScaled(v1 + v2, scale)
            assertTrue(sum.numericallyEquals(JsonNumber(expectedSum)), "$t1 + $t2 = $sum, expected $expectedSum")
            if (!hasExponent(sum.raw)) assertEquals(plain(expectedSum), plain(sum.raw), "$t1 + $t2")

            val diff = a - b
            val expectedDiff = fmtScaled(v1 - v2, scale)
            assertTrue(diff.numericallyEquals(JsonNumber(expectedDiff)), "$t1 - $t2 = $diff, expected $expectedDiff")

            assertTrue(((a + b) - b).numericallyEquals(a), "(a+b)-b == a for $t1, $t2")
            assertTrue((a + (-a)).numericallyEquals(JsonNumber.ZERO), "a + -a == 0 for $t1")
        }
    }

    @Test
    fun jsonNumberHugeExponentsAreSafe() {
        expectException("1e999999999 + 1") { JsonNumber("1e999999999") + JsonNumber("1") }
        expectException("1e-999999999 + 1") { JsonNumber("1e-999999999") + JsonNumber("1") }
        assertEquals(1, sgn(JsonNumber("1e999999999").compareTo(JsonNumber("1e999999998"))))
        assertEquals(-1, sgn(JsonNumber("-1e999999999999999999999").compareTo(JsonNumber("0"))))
    }

    // =========================================================================
    // 4. TYPED ACCESSORS, PATHS, WALK & FIND
    // =========================================================================

    @Test
    fun typedAccessorsNeverWrapOrSaturate() {
        val doc = Json.parseObject(
            """{"i":2147483648,"j":-2147483649,"ok":5,"big":99999999999999999999,"d":1e20,"s":"x","b":true,"n":null}"""
        )
        assertEquals(5, doc.int("ok"))
        assertNull(doc.int("i"), "2147483648 does not fit an Int")
        assertNull(doc.int("j"))
        assertNull(doc.int("big"))
        assertNull(doc.int("d"))
        assertEquals(2147483648L, doc.long("i"))
        assertEquals(-2147483649L, doc.long("j"))
        assertNull(doc.long("big"), "99999999999999999999 does not fit a Long")
        assertNull(doc.long("d"), "1e20 does not fit a Long")

        assertNull(doc.int("s"))
        assertNull(doc.str("ok"))
        assertNull(doc.bool("s"))
        assertEquals(true, doc.bool("b"))
        assertNull(doc.str("n"))
        assertNull(doc.num("s"))
        assertNull(doc.list("s"))
        assertNull(doc.list("n"))
        assertNull(doc.list("missing"))

        assertTrue(doc.num("d")!!.numericallyEquals(JsonNumber("100000000000000000000")))
        assertEquals(JsonNumber("5"), doc.num("ok"))
        assertTrue(doc.num("big")!!.numericallyEquals(JsonNumber("99999999999999999999")))
    }

    @Test
    fun pathReadSemanticsAndFastPathParity() {
        val doc = Json.parseObject("""{"a":[10,20,30,40],"m":[[1,2],[3,4]],"n":null,"e":[],"o":{"k":"v"},"simple":42}""")
        assertEquals(42, doc.pick("simple"))
        assertEquals(42, doc.int("simple"))
        assertNull(doc.pick("missingSimple"))
        assertEquals(40, doc.pick("a[-1]"))
        assertEquals(10, doc.pick("a[-4]"))
        assertNull(doc.pick("a[-5]"))
        assertNull(doc.pick("a[4]"))
        assertEquals(20, doc.pick("a[ 1 ]"))

        assertEquals(listOf(20, 30), doc.pick("a[1..2]"))
        assertEquals(listOf(20, 30), doc.pick("a[1 .. 2]"))
        assertEquals(listOf(10, 20), doc.pick("a[..1]"))
        assertEquals(listOf(30, 40), doc.pick("a[2..]"))
        assertEquals(listOf(30, 40), doc.pick("a[-2..-1]"))
        assertEquals(listOf(20, 30, 40), doc.pick("a[1..99]"))
        assertEquals(emptyList<Any?>(), doc.pick("a[3..1]"))
        assertEquals(emptyList<Any?>(), doc.pick("e[*]"))
        assertEquals(emptyList<Any?>(), doc.pick("e[0..3]"))
        assertEquals(listOf(10, 40), doc.pick("a[0,-1]"))
        assertEquals(listOf(10), doc.pick("a[0,99]"))
        assertEquals(listOf(10, 20, 30, 40), doc.pick("a[*]"))
        assertEquals(listOf(3, 4), doc.pick("m[1]"))
        assertEquals(listOf(3, 4), doc.list("m[1]"))
        assertEquals(emptyList<Any?>(), doc.list("e"))
        assertNull(doc.list("o"))
        assertEquals(4, doc.pick("m[1][1]"))

        assertNull(doc.pick("n.x"))
        assertNull(doc.pick("o.k.z"))
        assertNull(doc.pick("a.b"))
        assertNull(doc.pick("o[0]"))
        assertNull(doc.pick("a[*]x"))

        for (p in listOf(
            "", ".", "a.", ".a", "a..b", "a[", "a[0", "a[x]", "a[1.5]", "a]", "a[]", "[", "a['x",
            "a[0]b", "a[0]]", "a[0,]", "a[0..x]"
        )) {
            assertNull(doc.pick(p), "invalid path '$p' must yield null")
        }
    }

    @Test
    fun findAllAndWalkSemantics() {
        val d = Json.parseObject("""{"a":{"a":1},"l":[{"a":2},[{"a":3}]],"x":null}""")
        assertEquals(listOf<Any?>(mapOf("a" to 1), 1, 2, 3), d.findAll("a"))
        assertEquals(listOf<Any?>(mapOf("a" to 1), 1, 2, 3), d.findAllSeq("a").toList())
        assertEquals(listOf<Any?>(null), d.findAll("x"))
        assertEquals(emptyList<Any?>(), d.findAll("zzz"))
        assertEquals(emptyList<Any?>(), withJson { (5 as Any?).findAll("a") })

        val nodes = d.walk().toList()
        assertEquals(0, nodes.first().depth)
        assertEquals("", nodes.first().path)
        val leaf3 = nodes.first { it.value == 3 }
        assertEquals("l[1][0].a", leaf3.path)
        assertEquals(3, d.pick(leaf3.path))
    }

    @Test
    fun arbitraryKeysSurvivePathRoundTrips() {
        val r = rng(7)
        val parts = listOf(
            ".", "[", "]", "\"", "'", "\\", " ", "a", "0", "*", ",", "..", "\n", "\t", "\u0001",
            "é", "\uD83D\uDE00", "-", "#", "[0]", "\\.", "]]"
        )
        fun key(): String = buildString { repeat(r.nextInt(0, 6)) { append(parts[r.nextInt(parts.size)]) } }

        repeat(600) {
            val k1 = key()
            val k2 = key()
            val ctx = "k1=${Json.stringify(k1)} k2=${Json.stringify(k2)}"
            val before = linkedMapOf<String, Any?>(k1 to arrayListOf<Any?>(LinkedHashMap<String, Any?>()))
            val after = linkedMapOf<String, Any?>(k1 to arrayListOf<Any?>(linkedMapOf<String, Any?>(k2 to 1)))

            val diffs = before.diff(after)
            assertEquals(1, diffs.size, ctx)
            val path = diffs[0].path

            assertEquals(1, after.pick(path), "pick('$path') $ctx")
            val built: JMMap = LinkedHashMap()
            built.putAt(path, 1)
            assertEquals(after, built, "putAt('$path') $ctx")
            val removed = after.deepCopy()
            removed.removeAt(path)
            assertEquals(before, removed, "removeAt('$path') $ctx")
            assertEquals(after, before.deepCopy().applyDiff(diffs), "applyDiff $ctx")
        }
    }

    // =========================================================================
    // 5. MUTATION: putAt / removeAt / deepCopy / mergeWith / shape
    // =========================================================================

    @Test
    fun putAtRejectsInvalidPaths() {
        for (p in listOf("", "[0]", "a[*]", "a[0..1]", "a[0,1]", "a.", ".a", "a[x]", "a[")) {
            assertFailsWith<IllegalArgumentException>("putAt('$p')") { LinkedHashMap<String, Any?>().putAt(p, 1) }
            assertFailsWith<IllegalArgumentException>("removeAt('$p')") { LinkedHashMap<String, Any?>().removeAt(p) }
        }
    }

    @Test
    fun putAtIsAtomicWhenItFails() {
        val doc: JMMap = LinkedHashMap()
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("x.y[-1]", 1) }
        assertTrue(doc.isEmpty(), "failed putAt left debris: ${doc.toJsonString()}")

        val doc2 = Json.parseObject("""{"a":{}}""")
        val snapshot = doc2.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> { doc2.putAt("a.b.c[-2]", 1) }
        assertEquals(snapshot, doc2.toJsonString(), "failed putAt left debris")
    }

    @Test
    fun putAtCapsListPadding() {
        val doc: JMMap = LinkedHashMap()
        doc.putAt("ok[10]", 1)
        assertEquals(11, (doc["ok"] as List<*>).size)
        assertNull(doc.pick("ok[3]"))

        val victim: JMMap = LinkedHashMap()
        expectException("putAt a[10_000_000]") { victim.putAt("a[10000000]", 1) }
        expectException("putAt a[10_000_000].b") { victim.putAt("a[10000000].b", 1) }
        assertTrue(victim.isEmpty(), "failed padding left debris")
    }

    @Test
    fun putAtDoesNotSilentlyDestroyExistingData() {
        if (!ContractPolicy.STRICT_PUTAT_CONFLICTS) return

        fun assertConflict(existing: Any?, path: String) {
            val doc = linkedMapOf<String, Any?>("a" to existing)
            val before = doc.toJsonString()
            expectException("putAt('$path') over $before") { doc.putAt(path, 1) }
            assertEquals(before, doc.toJsonString(), "data modified despite failure for '$path' over $before")
        }
        assertConflict(5, "a.b")
        assertConflict("str", "a.b")
        assertConflict(5, "a[0]")
        assertConflict(linkedMapOf<String, Any?>(), "a[0]")
        assertConflict(arrayListOf<Any?>(1), "a.b")
        assertConflict(arrayListOf<Any?>(5), "a[0].b")

        val nullSlot = linkedMapOf<String, Any?>("a" to null)
        nullSlot.putAt("a.b", 1)
        assertEquals(1, nullSlot.pick("a.b"), "null counts as absent")

        val overwriteLeaf = linkedMapOf<String, Any?>("a" to 5)
        overwriteLeaf.putAt("a", 7)
        assertEquals(7, overwriteLeaf["a"])
    }

    @Test
    fun removeAtEdgeCases() {
        val doc = Json.parseObject("""{"a":[1,2,3],"n":null,"o":{"k":1},"l":[{"x":1},{"x":2}]}""")
        doc.removeAt("missing.deep.path")
        doc.removeAt("missingSimple")
        doc.removeAt("a[99]")
        doc.removeAt("o.k.z")
        doc.removeAt("a.b")
        assertEquals(3, (doc["a"] as List<*>).size)

        doc.removeAt("a[-1]")
        assertEquals(listOf(1, 2), doc.pick("a"))
        doc.removeAt("n")
        assertFalse(doc.containsKey("n"))
        doc.removeAt("l[1].x")
        assertEquals(Json.parseObject("""{"x":1}"""), (doc["l"] as List<*>)[0])
        assertEquals(emptyMap<String, Any?>(), (doc["l"] as List<*>)[1])
    }

    @Test
    fun deepCopyIsolationAndShape() {
        val src = Json.parseObject("""{"m":{"k":[1,{"z":1}]},"l":[[1],[2]],"n":null}""")
        val c = src.deepCopy()
        assertEquals(src, c)
        assertEquals(src.keys.toList(), c.keys.toList())
        assertTrue(c["m"] !== src["m"])
        (c.pick("m.k") as MutableList<Any?>).add(99)
        (c.pick("l[0]") as MutableList<Any?>).add(99)
        assertEquals(Json.parseObject("""{"m":{"k":[1,{"z":1}]},"l":[[1],[2]],"n":null}"""), src)

        val fromImmutable = mapOf<String, Any?>("a" to listOf(1)).deepCopy()
        (fromImmutable["a"] as MutableList<Any?>).add(2)
        assertEquals(listOf(1, 2), fromImmutable["a"])

        val s = shape {
            "a.b" to 1
            "a.c[1]" to 2
            "a.b" to 3
            "skip" toIfNotNull null
            "keep" toIfNotNull 9
        }
        assertEquals(Json.parseObject("""{"a":{"b":3,"c":[null,2]},"keep":9}"""), s)

        val isolated = shape(deepCopy = true) {
            "m" to src["m"]
        }
        (isolated.pick("m.k") as MutableList<Any?>).add(777)
        assertEquals(listOf(1, mapOf("z" to 1)), src.pick("m.k"))
    }

    @Test
    fun mergeWithSemantics() {
        val base = Json.parseObject("""{"a":{"x":1,"y":{"z":1}},"l":[1,2],"s":1,"t":{"u":1},"n":1}""")
        val over = Json.parseObject("""{"a":{"y":{"w":2},"x":null},"l":[3],"s":{"now":"map"},"t":5,"n":null}""")
        val merged = base.mergeWith(over)
        assertEquals(
            Json.parseObject("""{"a":{"x":null,"y":{"z":1,"w":2}},"l":[3],"s":{"now":"map"},"t":5,"n":null}"""),
            merged
        )
        assertEquals(1, base.pick("a.x"))
        assertEquals(listOf(1, 2), base.pick("l"))
        (merged.pick("a.y") as MutableMap<String, Any?>)["extra"] = 1
        assertNull(base.pick("a.y.extra"))
        assertNull(over.pick("a.y.extra"))
    }

    // =========================================================================
    // 6. DIFF / APPLYDIFF
    // =========================================================================

    private fun assertRoundTrips(a: JMap, b: JMap, label: String) {
        val aJson = a.toJsonString()
        val bJson = b.toJsonString()
        val runs = listOf(
            "LCS+matchBy" to a.diff(b, ListDiffMode.LCS) { it["id"] },
            "LCS" to a.diff(b, ListDiffMode.LCS),
            "INDEX" to a.diff(b)
        )
        for ((name, diffs) in runs) {
            val applied = a.deepCopy().applyDiff(diffs)
            assertEquals(b, applied, "$label [$name] diffs=$diffs")
        }
        assertEquals(aJson, a.toJsonString(), "$label: diff/applyDiff mutated the source")
        assertEquals(bJson, b.toJsonString(), "$label: diff/applyDiff mutated the target")
    }

    @Test
    fun diffKindsAndPaths() {
        val a = Json.parseObject("""{"keep":1,"chg":1,"rm":2,"nul":null,"n":{"x":[1,2],"y":"s"}}""")
        val b = Json.parseObject("""{"keep":1,"chg":2,"add":3,"nul":null,"n":{"x":[1,2,3],"y":"t"}}""")
        val d = a.diff(b)
        assertEquals(5, d.size)
        assertEquals(
            setOf(
                JsonDiff("chg", DiffKind.CHANGED, 1, 2),
                JsonDiff("rm", DiffKind.REMOVED, 2, null),
                JsonDiff("add", DiffKind.ADDED, null, 3),
                JsonDiff("n.x[2]", DiffKind.ADDED, null, 3),
                JsonDiff("n.y", DiffKind.CHANGED, "s", "t")
            ),
            d.toSet()
        )

        val empty = Json.parseObject("{}")
        val withNull = Json.parseObject("""{"a":null}""")
        assertEquals(listOf(JsonDiff("a", DiffKind.REMOVED, null, null)), withNull.diff(empty))
        assertEquals(listOf(JsonDiff("a", DiffKind.ADDED, null, null)), empty.diff(withNull))
        assertEquals(
            listOf(JsonDiff("a", DiffKind.CHANGED, null, 0)),
            withNull.diff(Json.parseObject("""{"a":0}"""))
        )

        for ((l, r) in listOf(
            """{"a":{"x":1}}""" to """{"a":[1]}""",
            """{"a":1}""" to """{"a":"1"}""",
            """{"a":[1]}""" to """{"a":null}"""
        )) {
            val diff = Json.parseObject(l).diff(Json.parseObject(r))
            assertEquals(1, diff.size, "$l -> $r")
            assertEquals(DiffKind.CHANGED, diff[0].kind)
        }
        assertTrue(Json.parseObject(l0).diff(Json.parseObject(l0)).isEmpty())
    }

    private val l0 = """{"a":[1,{"b":[null,"x"]}],"c":{"d":1.5}}"""

    @Test
    fun lcsEmitsMinimalInsertedAndRemoved() {
        val l = Json.parseObject("""{"l":[1,2,3]}""")
        assertEquals(
            listOf(JsonDiff("l[1]", DiffKind.INSERTED, null, 9)),
            l.diff(Json.parseObject("""{"l":[1,9,2,3]}"""), ListDiffMode.LCS)
        )
        assertEquals(
            listOf(JsonDiff("l[1]", DiffKind.REMOVED, 2, null)),
            l.diff(Json.parseObject("""{"l":[1,3]}"""), ListDiffMode.LCS)
        )
        assertEquals(
            setOf(
                JsonDiff("l[1]", DiffKind.CHANGED, 2, 9),
                JsonDiff("l[2]", DiffKind.CHANGED, 3, 2),
                JsonDiff("l[3]", DiffKind.ADDED, null, 3)
            ),
            l.diff(Json.parseObject("""{"l":[1,9,2,3]}""")).toSet()
        )
    }

    @Test
    fun applyDiffRegressionsAroundRemovedAndShiftedElements() {
        // A removed element at [0] and a nested removal inside the element that shifts into [0].
        assertRoundTrips(
            Json.parseObject("""{"users":[{"id":1,"name":"Temp"},{"id":2,"name":"Ada","roles":["dev","ops"]}]}"""),
            Json.parseObject("""{"users":[{"id":2,"name":"Ada","roles":["dev"]}]}"""),
            "descendant-of-removed"
        )
        assertRoundTrips(
            Json.parseObject("""{"u":[{"id":1},{"id":2,"r":["a","b","c"],"m":{"k":1,"j":2}}]}"""),
            Json.parseObject("""{"u":[{"id":2,"r":["a"],"m":{"k":9}}]}"""),
            "nested list+map under shifted element"
        )
        assertRoundTrips(
            Json.parseObject("""{"u":[{"id":1,"r":[1]},{"id":2,"r":[1,2]},{"id":3,"r":[1,2,3]},{"id":4,"r":[]}]}"""),
            Json.parseObject("""{"u":[{"id":3,"r":[3]},{"id":5,"r":[5]},{"id":4,"r":[4,4]}]}"""),
            "two removals + insertion + nested edits"
        )
        assertRoundTrips(
            Json.parseObject("""{"g":[[1,2],[3,4],[5]]}"""),
            Json.parseObject("""{"g":[[3,4],[5,6]]}"""),
            "lists of lists"
        )
        assertRoundTrips(
            Json.parseObject("""{"l":[1,1,2,1]}"""),
            Json.parseObject("""{"l":[1,2,1,1,3]}"""),
            "duplicates"
        )
        assertRoundTrips(
            Json.parseObject("""{"l":[1,2,3,4]}"""),
            Json.parseObject("""{"l":[2,9,4,5]}"""),
            "interleaved removals and insertions"
        )
        assertRoundTrips(
            Json.parseObject("""{"a":{"b":{"c":[1,2,{"d":[1,2,3]}]}}}"""),
            Json.parseObject("""{"a":{"b":{"c":[{"d":[3]},1]}}}"""),
            "deep nesting"
        )
    }

    private val smallKeys = listOf("id", "a", "b", "x.y", "[0]", "k k", "")

    private fun smallScalar(r: Random): Any? = when (r.nextInt(5)) {
        0 -> null
        1 -> r.nextBoolean()
        2 -> listOf("a", "b", "c")[r.nextInt(3)]
        else -> r.nextInt(0, 3)
    }

    private fun smallTree(r: Random, depth: Int): Any? {
        val k = r.nextInt(if (depth <= 0) 4 else 8)
        return when {
            k < 4 -> smallScalar(r)
            k < 6 -> ArrayList<Any?>().also { l -> repeat(r.nextInt(0, 5)) { l += smallTree(r, depth - 1) } }
            else -> LinkedHashMap<String, Any?>().also { m ->
                repeat(r.nextInt(0, 4)) { m[smallKeys[r.nextInt(smallKeys.size)]] = smallTree(r, depth - 1) }
            }
        }
    }

    private fun smallRootMap(r: Random): JMMap = LinkedHashMap<String, Any?>().also { m ->
        repeat(r.nextInt(0, 4)) { m[smallKeys[r.nextInt(smallKeys.size)]] = smallTree(r, 3) }
    }

    private fun mutate(x: Any?, r: Random, p: Double): Any? = when (x) {
        is Map<*, *> -> {
            val out = LinkedHashMap<String, Any?>()
            for ((k, v) in x) {
                if (r.nextDouble() < p / 3) continue
                out[k as String] = if (r.nextDouble() < p) mutate(v, r, p) else v
            }
            if (r.nextDouble() < p / 3) out[smallKeys[r.nextInt(smallKeys.size)]] = smallTree(r, 2)
            out
        }
        is List<*> -> {
            val out = ArrayList<Any?>()
            for (v in x) {
                if (r.nextDouble() < p / 3) continue
                if (r.nextDouble() < p / 3) out += smallTree(r, 1)
                out += if (r.nextDouble() < p) mutate(v, r, p) else v
            }
            if (r.nextDouble() < p / 3) out += smallTree(r, 1)
            if (out.size > 1 && r.nextDouble() < p / 4) out.shuffle(r)
            out
        }
        else -> if (r.nextDouble() < p) smallScalar(r) else x
    }

    @Test
    fun diffApplyDiffFuzzOnStructuredDocuments() {
        val r = rng(4)
        repeat(1500) { i ->
            val a = smallRootMap(r)
            val b = if (r.nextInt(4) == 0) smallRootMap(r) else mutate(a.deepCopy(), r, 0.5) as JMap
            assertRoundTrips(a, b, "fuzz#$i")
            assertTrue(a.diff(a.deepCopy()).isEmpty(), "fuzz#$i: diff against an equal copy must be empty")
            assertTrue(a.diff(a.deepCopy(), ListDiffMode.LCS).isEmpty(), "fuzz#$i: LCS diff against an equal copy")
        }
    }

    @Test
    fun diffApplyDiffFuzzOnLargeLists() {
        val r = rng(5)
        repeat(40) { i ->
            val base = (0 until r.nextInt(100, 160)).map { r.nextInt(0, 30) }
            val after = mutate(ArrayList<Any?>(base), r, 0.3) as List<*>
            assertRoundTrips(
                linkedMapOf<String, Any?>("l" to ArrayList<Any?>(base)),
                linkedMapOf<String, Any?>("l" to after),
                "large-list fuzz#$i"
            )
        }
    }

    @Test
    fun largeListsStayMinimalAndDoNotSilentlyFallBackToIndexDiff() {
        val items = (0 until 300).map { linkedMapOf<String, Any?>("id" to it, "v" to it) }
        val left = linkedMapOf<String, Any?>("items" to items)
        val rItems = (0 until 300).map { linkedMapOf<String, Any?>("id" to it, "v" to it) }.toMutableList()
        rItems.removeAt(10)
        rItems.add(150, linkedMapOf<String, Any?>("id" to 1000, "v" to 1000))
        rItems.first { it["id"] == 200 }["v"] = -1
        val right = linkedMapOf<String, Any?>("items" to rItems)

        val d = left.diff(right, ListDiffMode.LCS) { it["id"] }
        assertEquals(3, d.size, "one removal + one insertion + one field change expected, got ${d.size}")
        assertEquals(setOf(DiffKind.REMOVED, DiffKind.INSERTED, DiffKind.CHANGED), d.map { it.kind }.toSet())
        val rj = rItems.indexOfFirst { it["id"] == 200 }
        assertTrue(d.any { it.kind == DiffKind.REMOVED && it.path == "items[10]" }, "$d")
        assertTrue(d.any { it.kind == DiffKind.INSERTED && it.path == "items[150]" }, "$d")
        assertTrue(d.any { it.kind == DiffKind.CHANGED && it.path == "items[$rj].v" && it.newValue == -1 }, "$d")
        assertEquals(right, left.deepCopy().applyDiff(d))

        val ints = linkedMapOf<String, Any?>("l" to (0 until 400).toList())
        val ints2 = linkedMapOf<String, Any?>("l" to (0 until 400).toMutableList().apply { add(200, 9999) })
        assertEquals(
            listOf(JsonDiff("l[200]", DiffKind.INSERTED, null, 9999)),
            ints.diff(ints2, ListDiffMode.LCS)
        )
    }

    @Test
    fun diffTreatsNumbersByValue() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        fun same(a: Any?, b: Any?) {
            val x = linkedMapOf<String, Any?>("a" to a, "l" to listOf(a))
            val y = linkedMapOf<String, Any?>("a" to b, "l" to listOf(b))
            assertTrue(x.diff(y).isEmpty(), "INDEX: $a vs $b")
            assertTrue(x.diff(y, ListDiffMode.LCS).isEmpty(), "LCS: $a vs $b")
            assertTrue(Json.equals(x, y), "Json.equals: $a vs $b")
        }
        same(1, 1L)
        same(1, 1.0)
        same(1L, JsonNumber("1"))
        same(JsonNumber("1.0"), JsonNumber("1.00"))
        same(JsonNumber("1e2"), 100)
        assertEquals(1, Json.parseObject("""{"a":1}""").diff(Json.parseObject("""{"a":2}""")).size)
        assertEquals(1, Json.parseObject("""{"a":1}""").diff(Json.parseObject("""{"a":"1"}""")).size)
    }

    @Test
    fun applyDiffIdentityAndIsolation() {
        val t = Json.parseObject("""{"a":1}""")
        assertSame(t, t.applyDiff(emptyList()))
        assertSame(t, t.applyDiff(listOf(JsonDiff("a", DiffKind.CHANGED, 1, 2))))
        assertEquals(2, t["a"])

        val a = Json.parseObject("""{"k":1}""")
        val b = Json.parseObject("""{"k":1,"n":{"deep":[1]}}""")
        val res = a.deepCopy().applyDiff(a.diff(b))
        (res.pick("n.deep") as MutableList<Any?>).add(2)
        assertEquals(listOf(1), b.pick("n.deep"), "ADDED value leaked a reference into the target")

        val a2 = Json.parseObject("""{"l":[1]}""")
        val b2 = Json.parseObject("""{"l":[{"k":[1]},1]}""")
        val res2 = a2.deepCopy().applyDiff(a2.diff(b2, ListDiffMode.LCS))
        (res2.pick("l[0].k") as MutableList<Any?>).add(2)
        assertEquals(listOf(1), b2.pick("l[0].k"), "INSERTED value leaked a reference into the target")
    }

    // =========================================================================
    // 7. FLUENT JOINS (Iterable<JMap> & lazy Sequence<JMap>) & EXACT SUMS
    // =========================================================================

    private fun company(): JMMap = Json.parseObject(
        """
        {
          "users": [
            {"id":1,"name":"Ada","dept":"eng","age":36,"salary":120000.50,"manager":null},
            {"id":2,"name":"Grace","dept":"eng","age":45,"salary":150000.25,"manager":1},
            {"id":3,"name":"Linus","dept":"ops","age":29,"salary":90000,"manager":1},
            {"id":4,"name":"Ken","dept":"ops","age":null,"salary":95000.10,"manager":3},
            {"id":5,"name":"Dennis","age":51,"salary":130000,"manager":2},
            {"id":6,"name":"Barbara","dept":"eng","age":36,"salary":110000.75}
          ],
          "orders": [
            {"id":100,"userId":1,"amount":10.10},
            {"id":101,"userId":1,"amount":20.20},
            {"id":102,"userId":2,"amount":0.30},
            {"id":103,"userId":9,"amount":5},
            {"id":104,"amount":7}
          ],
          "profiles": [
            {"userId":1,"bio":"first"},
            {"userId":3,"bio":"third"},
            {"userId":3,"bio":"third-b"}
          ]
        }
        """.trimIndent(),
        exact
    )

    @Test
    fun innerAndLeftJoinSemantics() {
        val doc = company()

        val inner = doc.objs("users").innerJoin(doc.objs("orders"), "id", "userId", "order")
        assertEquals(listOf(1 to 100, 1 to 101, 2 to 102), inner.map { it.int("id") to it.int("order.id") })

        val bosses = doc.objs("users").leftJoin(doc.objs("users"), "manager", "id", "boss")
        assertEquals(listOf(null, "Ada", "Ada", "Linus", "Grace", null), bosses.map { it.str("boss.name") })
        assertTrue(bosses.all { it.containsKey("boss") })

        val fanOut = doc.objs("users").innerJoin(doc.objs("profiles"), { it["id"] }, { it["userId"] }, "p")
        assertEquals(listOf(1 to "first", 3 to "third", 3 to "third-b"), fanOut.map { it.int("id") to it.str("p.bio") })

        val noProfile = doc.objs("users")
            .leftJoin(doc.objs("profiles"), "id", "userId", "profile")
            .filter { it["profile"] == null }
        assertEquals(listOf(2, 4, 5, 6), ids(noProfile))

        assertFailsWith<IllegalArgumentException> {
            doc.objs("users").innerJoin(doc.objs("orders"), "id", "userId", "")
        }
    }

    @Test
    fun chainedLazyJoinsMultiplyRowsLikeSql() {
        val doc = company()
        val rows = doc.objs("users").asSequence()
            .leftJoin(doc.objs("profiles").asSequence(), "id", "userId", "p")
            .leftJoin(doc.objs("orders").asSequence(), "id", "userId", "o")
            .toList()
        assertEquals(8, rows.size)
        assertEquals(listOf(1, 1, 2, 3, 3, 4, 5, 6), ids(rows))
    }

    @Test
    fun nullJoinKeysNeverMatch() {
        val l = listOf<JMap>(mapOf("k" to null, "n" to 1))
        val r = listOf<JMap>(mapOf("k" to null, "m" to 2))
        assertEquals(0, l.innerJoin(r, "k", "k", "r").size)
        val left = l.leftJoin(r, "k", "k", "r")
        assertEquals(1, left.size)
        assertNull(left[0]["r"])
    }

    @Test
    fun joinsMatchNumbersByValue() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        val lefts = listOf<JMap>(
            mapOf("k" to 1), mapOf("k" to 1L), mapOf("k" to 1.0), mapOf("k" to JsonNumber("1.00"))
        )
        val rights = listOf<JMap>(mapOf("k" to 1))
        assertEquals(4, lefts.innerJoin(rights, "k", "k", "r").size)
    }

    @Test
    fun joinAliasCollisionRules() {
        if (!ContractPolicy.JOIN_ALIAS_COLLISION_THROWS) return
        val rights = listOf<JMap>(mapOf("id" to 1, "r" to "a right-side field is fine"))

        val users = listOf<JMap>(mapOf("id" to 1), mapOf("id" to 2, "r" to null))
        expectException("collision on one of two rows") {
            users.leftJoin(rights, "id", "id", "r")
        }

        val ok = listOf<JMap>(mapOf("id" to 1)).innerJoin(rights, "id", "id", "r")
        assertEquals(1, ok.size)
        assertEquals("a right-side field is fine", ok[0].str("r.r"))

        expectException("second join reuses the alias of the first") {
            listOf<JMap>(mapOf("id" to 1)).asSequence()
                .leftJoin(rights, "id", "id", "j")
                .leftJoin(rights, "id", "id", "j")
                .toList()
        }
    }

    @Test
    fun eagerJoinsDoNotMutateOrAliasTheSource() {
        val doc = company()
        val before = doc.toJsonString()
        val rows = doc.objs("users").innerJoin(doc.objs("orders"), "id", "userId", "order")
        assertEquals(before, doc.toJsonString())
        assertNull(doc.pick("users[0].order"))

        (rows[0]["order"] as MutableMap<String, Any?>)["amount"] = "tampered"
        assertEquals(before, doc.toJsonString(), "joined row aliased the source")
        assertEquals(JsonNumber("20.20"), rows[1].num("order.amount"), "rows sharing a right row must not share state")
    }

    @Test
    fun exactSumsAreLosslessAndNullSafe() {
        val doc = company()
        val totalPayroll = doc.objs("users").sumExact("salary")
        assertTrue(totalPayroll.numericallyEquals(JsonNumber("695001.6")), "got ${totalPayroll.raw}")

        val orderTotalSeq = doc.objs("orders").asSequence().sumExactOf { it.num("amount") }
        assertTrue(orderTotalSeq.numericallyEquals(JsonNumber("42.6")), "got ${orderTotalSeq.raw}")

        val tenths = List<JMap>(10) { mapOf("v" to 0.1) }
        assertTrue(tenths.sumExact("v").numericallyEquals(JsonNumber("1")))
        assertTrue(emptyList<JMap>().sumExact("v").numericallyEquals(JsonNumber.ZERO))
        assertTrue(emptySequence<JsonNumber>().sum().numericallyEquals(JsonNumber.ZERO))

        val mixed = listOf<JMap>(
            mapOf("v" to 1), mapOf("v" to 0.5), mapOf("v" to JsonNumber("0.25")), mapOf("v" to null)
        ).sumExact("v")
        assertTrue(mixed.numericallyEquals(JsonNumber("1.75")), "got ${mixed.raw}")
    }

    // =========================================================================
    // 8. KMP PORTABILITY
    // =========================================================================

    @Test
    fun serializedFloatingPointNumbersAreValidJsonOnEveryPlatform() {
        val doubles = listOf(
            0.1, 1.0, -1.5, 100.0, 4.35, 1e15, 1e16, 1e21, 1e-7, 1e300, 123456789.125,
            Double.MAX_VALUE, -Double.MAX_VALUE, Double.MIN_VALUE
        )
        for (d in doubles) {
            val s = Json.stringify(d)
            JsonNumber(s) // throws if the text is not RFC 8259 number grammar on this platform
            val back = (Json.parseAny(s) as Number).toDouble()
            assertEquals(d, back, "Double $d serialized as $s")
        }
        for (f in listOf(0.1f, 1.5f, -16777216f, 3.4028235E38f, 1.17549435E-38f)) {
            val s = Json.stringify(f)
            JsonNumber(s)
            assertEquals(f, (Json.parseAny(s) as Number).toFloat(), "Float $f serialized as $s")
        }
        for (z in listOf<Number>(-0.0, -0.0f)) {
            val s = Json.stringify(z)
            JsonNumber(s)
            val x = (Json.parseAny(s) as Number).toDouble()
            assertTrue(x == 0.0 && 1.0 / x < 0.0, "negative zero lost: $s")
        }
    }

    @Test
    fun longsBeyondDoublePrecisionSurviveRoundTrips() {
        for (v in listOf(9007199254740993L, -9007199254740993L, Long.MAX_VALUE, Long.MIN_VALUE, 4611686018427387905L)) {
            val text = v.toString()
            assertEquals(v, Json.parseAny(text), "parse $text")
            assertEquals(text, Json.stringify(v))
            assertEquals(v, linkedMapOf<String, Any?>("v" to v).long("v"))
        }
        assertEquals("9007199254740993", Json.stringify(Json.parseAny("9007199254740993")))
        val big = JsonNumber("9007199254740993")
        assertEquals(9007199254740993L, linkedMapOf<String, Any?>("v" to big).long("v"))
    }

    @Test
    fun bomEdgeCases() {
        if (!ContractPolicy.ACCEPT_UTF8_BOM) return
        assertEquals(listOf<Any?>(1), Json.parseAny("\uFEFF[1]"))
        assertEquals(listOf<Any?>(1), Json.parseAny("\uFEFF \n [1]"))
        assertEquals("\uFEFF", (Json.parseAny("[\"\uFEFF\"]") as List<*>)[0], "a BOM inside a string is data")
        assertEquals("\uFEFF", Json.parseAny("\"\\uFEFF\""))
        for (bad in listOf("\uFEFF", "\uFEFF\uFEFF[1]", "[1]\uFEFF", "[\uFEFF1]", "\uFEFF\u00A0[1]")) {
            assertFailsWith<JsonParseException>("BOM edge case of ${bad.length} chars") { Json.parseAny(bad) }
        }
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
        assertEquals("\uD83D\uDE00", Json.parseAny(Json.stringify("\uD83D\uDE00")))
    }

    // =========================================================================
    // 9. LIMITS MUST BE CONSISTENT ACROSS PARSER / SERIALIZER / COPY
    // =========================================================================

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
    fun hugeMaxDepthNeverCrashesTheParser() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        val text = "[".repeat(100_000) + "]".repeat(100_000)
        neverErrors("parse 100k-deep arrays with maxDepth = Int.MAX_VALUE") {
            Json.parseAny(text, maxDepth = Int.MAX_VALUE)
        }
    }

    // =========================================================================
    // 10. UNGUARDED RECURSION: deep and cyclic structures
    // =========================================================================

    private fun deepMap(n: Int, leaf: Any?): JMMap {
        var d: Any? = leaf
        repeat(n) { d = linkedMapOf<String, Any?>("a" to d) }
        return d as JMMap
    }

    private fun deepList(n: Int, leaf: Any?): Any? {
        var d: Any? = leaf
        repeat(n) { d = arrayListOf<Any?>(d) }
        return d
    }

    @Test
    fun deepStructuresNeverCrashDiffFindAllWalkMergeOrKeyNormalization() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        val n = 12_000
        val a = deepMap(n, 1)
        val b = deepMap(n, 2)
        neverErrors("diff of deep maps (INDEX)") { a.diff(b) }
        neverErrors("diff of deep maps (LCS)") { a.diff(b, ListDiffMode.LCS) }
        neverErrors("findAll on a deep map") { a.findAll("a") }
        neverErrors("walk on a deep map") { a.walk().count() }
        neverErrors("mergeWith on deep maps") { a.mergeWith(b) }
        neverErrors("Json.equals on deep maps") { Json.equals(a, b) }

        val la = deepList(n, 1)
        val lb = deepList(n, 2)
        val ra = linkedMapOf<String, Any?>("l" to la)
        val rb = linkedMapOf<String, Any?>("l" to lb)
        neverErrors("diff of deep lists (INDEX)") { ra.diff(rb) }
        neverErrors("diff of deep lists (LCS)") { ra.diff(rb, ListDiffMode.LCS) }
        neverErrors("Json.key on deep list") { Json.key(la) }
        val rows = listOf<JMap>(mapOf("k" to la), mapOf("k" to lb))
        neverErrors("join on a deep key") {
            rows.innerJoin(rows, "k", "k", "r")
        }
    }

    @Test
    fun cyclicStructuresAreRejectedNotRecursedForever() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        val a = LinkedHashMap<String, Any?>()
        a["x"] = a
        val b = LinkedHashMap<String, Any?>()
        b["x"] = b
        expectException("diff of two cyclic maps") { a.diff(b) }
        expectException("LCS diff of two cyclic maps") { a.diff(b, ListDiffMode.LCS) }
        expectException("findAll on a cyclic map") { a.findAll("zzz") }
        expectException("walk on a cyclic map") { a.walk().count() }
        expectException("mergeWith on cyclic maps") { a.mergeWith(b) }
        expectException("Json.equals on cyclic maps") { Json.equals(a, b) }

        val la = ArrayList<Any?>()
        la.add(la)
        val lb = ArrayList<Any?>()
        lb.add(lb)
        expectException("LCS diff of cyclic lists") { mapOf("l" to la).diff(mapOf("l" to lb), ListDiffMode.LCS) }
        expectException("Json.key on cyclic list") { Json.key(la) }

        val arr = arrayOfNulls<Any?>(1)
        arr[0] = arr
        expectException("serialize a self-containing array") { Json.stringify(arr) }
    }

    // =========================================================================
    // 11. LCS OPTIMALITY (reference DP oracle) AND LARGE LISTS
    // =========================================================================

    private fun lcsLength(a: List<Int>, b: List<Int>): Int {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.size - 1 downTo 0) {
            for (j in b.size - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        return dp[0][0]
    }

    @Test
    fun lcsDiffIsOptimalAgainstReferenceDp() {
        val r = rng(11)
        repeat(300) { i ->
            val alphabet = listOf(2, 3, 5, 40)[r.nextInt(4)]
            val a = List(r.nextInt(0, 90)) { r.nextInt(alphabet) }
            val b = List(r.nextInt(0, 90)) { r.nextInt(alphabet) }
            val l = lcsLength(a, b)

            val left = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(a))
            val right = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(b))
            val d = left.diff(right, ListDiffMode.LCS)
            val ctx = "case#$i a=$a b=$b"
            assertEquals(a.size - l, d.count { it.kind == DiffKind.REMOVED }, "removals not minimal: $ctx")
            assertEquals(b.size - l, d.count { it.kind == DiffKind.INSERTED }, "insertions not minimal: $ctx")
            assertEquals(0, d.count { it.kind == DiffKind.CHANGED || it.kind == DiffKind.ADDED }, ctx)
            assertEquals(right, left.deepCopy().applyDiff(d), "round trip: $ctx")

            // same alignment when elements are objects matched by id
            val lm = linkedMapOf<String, Any?>("l" to a.map { linkedMapOf<String, Any?>("id" to it, "v" to r.nextInt(3)) })
            val rm = linkedMapOf<String, Any?>("l" to b.map { linkedMapOf<String, Any?>("id" to it, "v" to r.nextInt(3)) })
            val dm = lm.diff(rm, ListDiffMode.LCS) { it["id"] }
            assertEquals(a.size - l, dm.count { it.kind == DiffKind.REMOVED }, "matchBy removals: $ctx")
            assertEquals(b.size - l, dm.count { it.kind == DiffKind.INSERTED }, "matchBy insertions: $ctx")
            assertEquals(rm, lm.deepCopy().applyDiff(dm), "matchBy round trip: $ctx")
        }
    }

    @Test
    fun lcsStaysMinimalForLargeBlockEdits() {
        if (!ContractPolicy.LCS_MINIMAL_BEYOND_1000_EDITS) return
        val left = linkedMapOf<String, Any?>("l" to (0 until 3000).toList())
        val right = linkedMapOf<String, Any?>("l" to (0 until 3000 step 2).toList())
        val d = left.diff(right, ListDiffMode.LCS)
        assertEquals(1500, d.size, "keeping every second element needs exactly 1500 removals, got ${d.size}")
        assertTrue(d.all { it.kind == DiffKind.REMOVED }, "only removals expected")
        assertEquals(right, left.deepCopy().applyDiff(d))
    }

    @Test
    fun unrelatedLargeListsStillRoundTrip() {
        val r = rng(12)
        repeat(3) { i ->
            val a = List(1500) { r.nextInt(40) }
            val b = List(1500) { r.nextInt(40) }
            val left = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(a))
            val right = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(b))
            val d = left.diff(right, ListDiffMode.LCS)
            assertEquals(right, left.deepCopy().applyDiff(d), "large random lists #$i")
        }
    }

    // =========================================================================
    // 12. deepCopy / Json.copy: arrays, sets, empties, odd keys, shared siblings
    // =========================================================================

    @Test
    fun deepCopyDoesNotShareArraysOrSets() {
        if (!ContractPolicy.DEEPCOPY_COPIES_ARRAYS_AND_SETS) return
        val ints = intArrayOf(1, 2)
        val set = linkedSetOf<Any?>(1, 2)
        val inner = linkedMapOf<String, Any?>("k" to 1)
        val objs = arrayOf<Any?>(inner)
        val src = linkedMapOf<String, Any?>("ints" to ints, "set" to set, "objs" to objs)
        val before = src.toJsonString()
        val copy = src.deepCopy()
        ints[0] = 99
        set.add(3)
        inner["k"] = 2
        assertEquals(before, copy.toJsonString(), "the copy aliases an array, a set or a map inside an array")
    }

    @Test
    fun deepCopyEdgeCases() {
        val src = Json.parseObject("""{"e":{},"l":[],"n":[[],{}],"z":null}""")
        val c = src.deepCopy()
        assertEquals(src, c)
        assertTrue(c["e"] !== src["e"] && c["l"] !== src["l"], "empty containers must be copied too")
        (c["e"] as MutableMap<String, Any?>)["k"] = 1
        (c["l"] as MutableList<Any?>).add(1)
        assertEquals(0, (src["e"] as Map<*, *>).size)
        assertEquals(0, (src["l"] as List<*>).size)
        assertTrue(c.containsKey("z"))

        val odd = mapOf<Any?, Any?>(1 to "a", null to "dropped", "k" to null)
        assertEquals(mapOf<Any?, Any?>("1" to "a", "k" to null), Json.copy(odd) as Map<*, *>)

        val rootList = Json.copy(listOf(1, listOf(2))) as MutableList<Any?>
        rootList.add(3)
        assertEquals(3, rootList.size)
        assertEquals(5, Json.copy(5))
        assertEquals("s", Json.copy("s"))
        assertNull(Json.copy(null))
        val emptyCopy = emptyMap<String, Any?>().deepCopy()
        emptyCopy["x"] = 1
        assertEquals(1, emptyCopy["x"])

        val objList = listOf<JMap>(linkedMapOf("k" to mutableListOf(1)))
        val copiedObjList = objList.deepCopy()
        (copiedObjList[0]["k"] as MutableList<Any?>).add(2)
        assertEquals(listOf(1), objList[0]["k"])
    }

    @Test
    fun sharedSiblingsAreNotCyclesAndCopiesAreIndependent() {
        val shared = arrayListOf<Any?>(1, 2)
        val sharedMap = linkedMapOf<String, Any?>("k" to 1)
        val sharedArr = intArrayOf(7)
        val doc = linkedMapOf<String, Any?>(
            "x" to shared, "y" to shared, "z" to listOf(shared, shared),
            "m1" to sharedMap, "m2" to sharedMap, "a1" to sharedArr, "a2" to sharedArr
        )
        val expected = """{"x":[1,2],"y":[1,2],"z":[[1,2],[1,2]],"m1":{"k":1},"m2":{"k":1},"a1":[7],"a2":[7]}"""
        assertEquals(expected, doc.toJsonString(), "a container used twice is shared, not cyclic")
        val copy = doc.deepCopy()
        assertEquals(expected, copy.toJsonString())
        assertTrue(copy["x"] !== copy["y"], "copies of a shared list must be independent")
        (copy["x"] as MutableList<Any?>).add(3)
        assertEquals(listOf(1, 2), copy["y"])
        assertEquals(listOf<Any?>(1, 2), shared)
    }

    // =========================================================================
    // 13. applyDiff is all-or-nothing
    // =========================================================================

    @Test
    fun applyDiffIsAllOrNothing() {
        if (!ContractPolicy.APPLYDIFF_IS_ATOMIC) return
        fun fresh() = Json.parseObject("""{"a":1,"b":5,"l":[1,2,3]}""")

        val conflicting = listOf(
            JsonDiff("a", DiffKind.CHANGED, 1, 2),
            JsonDiff("l[1]", DiffKind.REMOVED, 2, null),
            JsonDiff("b.c", DiffKind.ADDED, null, 1) // b is a scalar: path conflict
        )
        val hugePadding = listOf(
            JsonDiff("a", DiffKind.CHANGED, 1, 2),
            JsonDiff("l[5000000]", DiffKind.ADDED, null, 1)
        )
        val badSyntax = listOf(
            JsonDiff("a", DiffKind.CHANGED, 1, 2),
            JsonDiff("x[", DiffKind.ADDED, null, 1)
        )
        for ((name, diffs) in listOf("conflict" to conflicting, "padding" to hugePadding, "syntax" to badSyntax)) {
            val doc = fresh()
            val before = doc.toJsonString()
            expectException("applyDiff with $name") { doc.applyDiff(diffs) }
            assertEquals(before, doc.toJsonString(), "applyDiff ($name) left the document half-patched")
        }
    }

    // =========================================================================
    // 14. CANONICAL NUMERIC KEYS (Json.key, Json.equals, joins)
    // =========================================================================

    private fun row(v: Any?): JMap = mapOf("g" to v)

    private fun numericMix(): List<JMap> =
        listOf(1L, "1", 1, true, null, JsonNumber("1.0"), 0, -0.0, JsonNumber("-0"), Double.NaN, Double.NaN)
            .map { row(it) }

    @Test
    fun canonicalKeysKeepTypesApartAndWorkWithStdlibCollections() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        val grouped = numericMix().groupBy { Json.key(it["g"]) }.values.toList()
        // {1L, 1, 1.0}  "1"  true  null  {0, -0.0, -0}  {NaN, NaN}
        assertEquals(listOf(3, 1, 1, 1, 3, 2), grouped.map { it.size })
        assertEquals(1L, grouped[0].first()["g"])
        assertEquals("1", grouped[1].first()["g"])
        assertEquals(true, grouped[2].first()["g"])
        assertNull(grouped[3].first()["g"])

        assertEquals(6, numericMix().distinctBy { Json.key(it["g"]) }.size)

        val lefts = numericMix().filterNot { (it["g"] as? Double)?.isNaN() == true }
        val rights = listOf<JMap>(
            mapOf("k" to 1, "tag" to "one"),
            mapOf("k" to JsonNumber("0e7"), "tag" to "zero")
        )
        val joined = lefts.innerJoin(rights, "g", "k", "r")
        assertEquals(6, joined.size)
        assertEquals(3, joined.count { it.str("r.tag") == "one" })
        assertEquals(3, joined.count { it.str("r.tag") == "zero" })
    }

    @Test
    fun nonFiniteFloatsAndDoublesMatchConsistentlyAcrossPlatforms() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return

        // Float.NaN and Double.NaN must canonicalize identically on JVM, Native, and JS
        val nanRows = listOf<JMap>(
            mapOf("k" to Double.NaN, "v" to 1),
            mapOf("k" to Float.NaN, "v" to 2)
        )
        assertEquals(1, nanRows.groupBy { Json.key(it["k"]) }.size)
        assertEquals(1, nanRows.distinctBy { Json.key(it["k"]) }.size)
        assertTrue(Json.equals(Double.NaN, Float.NaN))
        assertTrue(mapOf("k" to Double.NaN).diff(mapOf("k" to Float.NaN)).isEmpty())

        // Positive and negative infinities must match across Float/Double without colliding with each other
        val infRows = listOf<JMap>(
            mapOf("k" to Double.POSITIVE_INFINITY),
            mapOf("k" to Float.POSITIVE_INFINITY),
            mapOf("k" to Double.NEGATIVE_INFINITY),
            mapOf("k" to Float.NEGATIVE_INFINITY)
        )
        assertEquals(listOf(2, 2), infRows.groupBy { Json.key(it["k"]) }.values.map { it.size })
        assertTrue(Json.equals(Double.POSITIVE_INFINITY, Float.POSITIVE_INFINITY))
        assertFalse(Json.equals(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY))
        assertTrue(mapOf("k" to Double.POSITIVE_INFINITY).diff(mapOf("k" to Float.POSITIVE_INFINITY)).isEmpty())
        assertEquals(1, mapOf("k" to Double.POSITIVE_INFINITY).diff(mapOf("k" to Double.NEGATIVE_INFINITY)).size)
    }

    // =========================================================================
    // 15. EXACT CONVERSIONS, putAt BOUNDARIES, DEEP NUMERIC EQUALITY
    // =========================================================================

    @Test
    fun exactIntegralConversionsFromJsonNumberAndDouble() {
        fun asLong(raw: String) = linkedMapOf<String, Any?>("v" to JsonNumber(raw)).long("v")
        fun asInt(raw: String) = linkedMapOf<String, Any?>("v" to JsonNumber(raw)).int("v")
        fun dblToLong(d: Double) = linkedMapOf<String, Any?>("v" to d).long("v")
        fun dblToInt(d: Double) = linkedMapOf<String, Any?>("v" to d).int("v")

        assertEquals(5L, asLong("5.00"))
        assertEquals(100L, asLong("1e2"))
        assertEquals(1L, asLong("100e-2"))
        assertEquals(0L, asLong("0.00"))
        assertEquals(0L, asLong("-0"))
        assertNull(asLong("1.5"))
        assertNull(asLong("12e-1"))
        assertNull(asLong("1e-1"))
        assertEquals(Long.MAX_VALUE, asLong("9223372036854775807"))
        assertEquals(Long.MAX_VALUE, asLong("9.223372036854775807e18"))
        assertNull(asLong("9223372036854775808"))
        assertEquals(Long.MIN_VALUE, asLong("-9223372036854775808"))
        assertNull(asLong("-9223372036854775809"))
        assertNull(asLong("1e19"))
        assertNull(asLong("-1e19"))
        assertNull(asLong("1e999999999999"))

        assertEquals(Int.MAX_VALUE, asInt("2147483647"))
        assertNull(asInt("2147483648"))
        assertEquals(Int.MIN_VALUE, asInt("-2147483648"))
        assertNull(asInt("-2147483649"))
        assertEquals(7, asInt("7.0e0"))
        assertNull(asInt("7.5"))

        assertEquals(9007199254740992L, dblToLong(9007199254740992.0))
        assertNull(dblToLong(9223372036854775807.0), "that literal rounds up to 2^63, which is out of range")
        assertEquals(Long.MIN_VALUE, dblToLong(-9223372036854775808.0))
        assertNull(dblToLong(1e19))
        assertNull(dblToLong(2.5))
        assertNull(dblToLong(Double.NaN))
        assertNull(dblToLong(Double.POSITIVE_INFINITY))
        assertEquals(Int.MAX_VALUE, dblToInt(2147483647.0))
        assertNull(dblToInt(2147483648.0))
        assertEquals(0, dblToInt(-0.0))
        assertNull(dblToInt(2.5))
    }

    @Test
    fun putAtBoundariesAndNegativeIndices() {
        val doc = Json.parseObject("""{"l":[1,2,3]}""")
        doc.putAt("l[-1]", 9)
        assertEquals(listOf(1, 2, 9), doc.pick("l"))

        val snapshot = doc.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("l[-4]", 0) }
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("l[-9].x", 0) }
        expectException("padding behind an existing list") { doc.putAt("l[5].deep[5000000]", 1) }
        expectException("padding of the list itself") { doc.putAt("l[5000000]", 1) }
        assertEquals(snapshot, doc.toJsonString(), "failed writes must not modify the document")

        doc.putAt("l[5]", 6)
        assertEquals(listOf<Any?>(1, 2, 9, null, null, 6), doc.pick("l"))
        doc.putAt("grid[2][1]", 1)
        assertEquals(listOf<Any?>(null, null, listOf<Any?>(null, 1)), doc.pick("grid"))
    }

    @Test
    fun numericEqualityIsDeepAndTypeStrict() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        val a = Json.parseObject("""{"a":[{"x":1,"y":[1,2]}],"m":{"n":2}}""")
        val b = linkedMapOf<String, Any?>(
            "a" to listOf(linkedMapOf<String, Any?>("x" to 1.0, "y" to listOf(JsonNumber("1.0"), 2L))),
            "m" to linkedMapOf<String, Any?>("n" to JsonNumber("2e0"))
        )
        assertTrue(Json.equals(a, b))
        assertTrue(a.diff(b).isEmpty(), "INDEX")
        assertTrue(a.diff(b, ListDiffMode.LCS).isEmpty(), "LCS")
        assertTrue(a.diff(b, ListDiffMode.LCS) { it["x"] }.isEmpty(), "LCS + matchBy")

        val pairs = listOf<Pair<Any?, Any?>>(
            1 to "1", 1 to true, 0 to false, 0 to null, "" to null,
            1 to listOf(1), 1 to mapOf("a" to 1), 1 to Double.NaN
        )
        for ((l, r) in pairs) {
            assertFalse(Json.equals(l, r), "$l vs $r must differ in Json.equals")
            val d = linkedMapOf<String, Any?>("v" to l).diff(linkedMapOf<String, Any?>("v" to r))
            assertEquals(1, d.size, "$l vs $r must differ")
        }
    }

    @Test
    fun nestedFastPathMatchesGeneralPathParserOnAllEdgeCases() {
        val doc = Json.parseObject(
            """
            {
              "a": { "b": { "c": [10, { "d": [20, 30] }] } },
              "arr": [[1, 2], [3, 4]]
            }
            """.trimIndent()
        )
        assertEquals(10, doc.int("a.b.c[0]"))
        assertEquals(30, doc.int("a.b.c[-1].d[1]"))
        assertEquals(20, doc.int("a.b.c[ 1 ].d[ 0 ]"))
        assertEquals(4, doc.int("arr[-1][-1]"))
        assertNull(doc.pick("a.b.c[99].d[0]"))
        assertNull(doc.pick("a.b.c[0].d[0]"))

        // Every invalid syntax must return null (never partially match before failing)
        val invalidNested = listOf(
            "a.b.", ".a.b", "a..b", "a.b[", "a.b[]", "a.b[ ]", "a.b[0", "a.b[0]]",
            "a.b[0]c", "a.b[0]1", "a.b[x]", "a.b[1.2]", "a.b[1..2]x", "a.b.[0]"
        )
        for (bad in invalidNested) {
            assertNull(doc.pick(bad), "malformed nested path '$bad' must yield null")
        }

        val rootArr = Json.parseAny("""[{"x": {"y": 7}}]""")
        withJson {
            assertEquals(7, rootArr.int("[0].x.y"))
            assertNull(rootArr.pick("[0].x."))
            assertNull(rootArr.pick("[0]x"))
        }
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
            assertEquals(JsonNumber(raw), Json.parseAny(raw, exact), "EXACT must preserve '$raw'")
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
    fun projectionFastPathsDetachTerminalsAndPreserveMultiIndexNulls() {
        val doc = Json.parseObject(
            """
            {
              "items": [null, {"name": "Ada", "tags": ["a"]}, {"name": "Grace", "tags": ["b"]}],
              "nums": [10, null, 30, 40]
            }
            """.trimIndent()
        )
        assertEquals(listOf<Any?>(10, null, 40), doc.pick("nums[0, 1, -1]"))
        assertEquals(listOf<Any?>(null, "Ada", "Grace"), doc.pick("items[*].name"))
        assertEquals(listOf<Any?>(null, "Ada"), doc.pick("items[0..1].name"))
        assertEquals(listOf<Any?>(null, "Grace"), doc.pick("items[0, 2].name"))
        assertEquals(listOf("b"), doc.pick("items[1..2][1].tags"))
        assertEquals(listOf<Any?>(null, 30), doc.pick("nums[1..3][0..1]"))
        assertEquals(listOf<Any?>(10, null, 30, 40), doc.pick("nums[*][*]"))
        assertNull(doc.pick("nums[10..20][0]"))

        // Mutating a returned terminal slice/wildcard must not mutate the source document
        val sliced = doc.pick("nums[0..1]") as MutableList<Any?>
        sliced.add(999)
        assertEquals(4, (doc["nums"] as List<*>).size)

        val wild = doc.pick("nums[*]") as MutableList<Any?>
        wild.add(999)
        assertEquals(4, (doc["nums"] as List<*>).size)
    }

    @Test
    fun mergeWithIgnoreNullsAndDeepCopyOptions() {
        val baseList = arrayListOf<Any?>("b1")
        val untouchedMap = linkedMapOf<String, Any?>("k" to 1)
        val overList = arrayListOf<Any?>("ok", null)
        val base: JMap = mapOf(
            "a" to 1,
            "keepNull" to null,
            "nested" to mapOf("x" to 10, "y" to 20, "baseNull" to null),
            "untouched" to untouchedMap,
            "arr" to baseList
        )
        val over: JMap = mapOf(
            "a" to null,
            "absentNull" to null,
            "nested" to mapOf("x" to null, "z" to 30),
            "newObj" to mapOf("m" to 1, "n" to null, "deep" to mapOf("ok" to true, "drop" to null)),
            "tags" to overList
        )

        // 1. ignoreNulls = true, deepCopy = true (default isolation)
        val mergedIgnoreDeep = base.mergeWith(over, ignoreNulls = true, deepCopy = true)
        assertEquals(
            Json.parseObject(
                """
                {
                  "a": 1,
                  "keepNull": null,
                  "nested": {"x": 10, "y": 20, "baseNull": null, "z": 30},
                  "untouched": {"k": 1},
                  "arr": ["b1"],
                  "newObj": {"m": 1, "deep": {"ok": true}},
                  "tags": ["ok", null]
                }
                """.trimIndent()
            ),
            mergedIgnoreDeep
        )
        assertFalse(mergedIgnoreDeep.containsKey("absentNull"))
        assertFalse((mergedIgnoreDeep["newObj"] as Map<*, *>).containsKey("n"))
        assertFalse((mergedIgnoreDeep.pick("newObj.deep") as Map<*, *>).containsKey("drop"))
        assertTrue(mergedIgnoreDeep["untouched"] !== untouchedMap)
        assertTrue(mergedIgnoreDeep["tags"] !== overList)

        // 2. ignoreNulls = true, deepCopy = false (shallow-clones only merged/filtered branches; never mutates inputs)
        val mergedIgnoreShallow = base.mergeWith(over, ignoreNulls = true, deepCopy = false)
        assertEquals(mergedIgnoreDeep, mergedIgnoreShallow)
        assertTrue(mergedIgnoreShallow["untouched"] === untouchedMap, "untouched subtree should be shared")
        assertTrue(mergedIgnoreShallow["arr"] === baseList, "untouched list should be shared")
        assertTrue(mergedIgnoreShallow["tags"] === overList, "replaced list should be shared when deepCopy = false")
        assertTrue((over["newObj"] as Map<*, *>).containsKey("n"), "override must never be mutated")
        assertEquals(10, (base["nested"] as Map<*, *>)["x"], "base must never be mutated")
        assertNull((base["nested"] as Map<*, *>)["z"], "base nested map must never be mutated")

        // 3. ignoreNulls = false, deepCopy = false (preserves nulls, works on immutable maps & self-merge)
        val mergedShallow = base.mergeWith(over, ignoreNulls = false, deepCopy = false)
        assertNull(mergedShallow["a"])
        assertTrue(mergedShallow.containsKey("absentNull"))
        assertNull(mergedShallow.pick("newObj.n"))
        assertTrue(mergedShallow["untouched"] === untouchedMap)
        assertTrue(mergedShallow["newObj"] === over["newObj"])

        val selfDoc = linkedMapOf<String, Any?>("sub" to linkedMapOf<String, Any?>("x" to 1))
        val selfMerged = selfDoc.mergeWith(selfDoc, deepCopy = false)
        assertEquals(selfDoc, selfMerged)
        assertTrue(selfMerged["sub"] !== selfDoc["sub"])

        // 4. Cycle & depth guards still hold when deepCopy = false
        if (ContractPolicy.STACK_HOSTILE_TESTS) {
            val cyc = LinkedHashMap<String, Any?>()
            cyc["x"] = cyc
            expectException("shallow mergeWith cyclic maps") { cyc.mergeWith(cyc, deepCopy = false) }
            expectException("shallow ignoreNulls mergeWith cyclic override") {
                emptyMap<String, Any?>().mergeWith(cyc, ignoreNulls = true, deepCopy = false)
            }
            val deepA = deepMap(12_000, 1)
            val deepB = deepMap(12_000, 2)
            neverErrors("shallow mergeWith deep maps") { deepA.mergeWith(deepB, deepCopy = false) }
            neverErrors("shallow ignoreNulls mergeWith deep override") {
                emptyMap<String, Any?>().mergeWith(deepB, ignoreNulls = true, deepCopy = false)
            }
        }
    }

    @Test
    fun projectionsWorkCorrectlyOnNonRandomAccessLists() {
        class SequentialOnlyList<E>(private val backing: List<E>) : AbstractList<E>() {
            override val size: Int get() = backing.size
            override fun get(index: Int): E = backing[index]
        }

        val items = SequentialOnlyList<Any?>(
            listOf(
                null,
                mapOf("name" to "Ada", "meta" to mapOf("rank" to 1)),
                mapOf("name" to "Grace", "meta" to mapOf("rank" to 2)),
                mapOf("name" to "Linus", "meta" to mapOf("rank" to 3))
            )
        )
        val doc: JMap = mapOf("items" to items)

        assertEquals(listOf<Any?>(null, "Ada", "Grace", "Linus"), doc.pick("items[*].name"))
        assertEquals(listOf<Any?>("Ada", "Grace"), doc.pick("items[1..2].name"))
        assertEquals(listOf<Any?>(null, 1, 2, 3), doc.pick("items[*].meta.rank"))
        assertEquals(listOf<Any?>(2, 3), doc.pick("items[2..3].meta.rank"))
        assertEquals(listOf<Any?>(null, "Linus", "Ada"), doc.pick("items[0, -1, 1].name"))
        assertEquals(listOf<Any?>(null, 3), doc.pick("items[0, 3].meta.rank"))
        assertEquals("Grace", doc.pick("items[1..3][1].name"))
        assertEquals(2, (doc.pick("items[1..2]") as List<*>).size)
    }

    @Test
    fun jsonNumberPublicConversionsMatchMapAccessors() {
        val cases = listOf(
            "5.00" to 5L,
            "1e2" to 100L,
            "100e-2" to 1L,
            "0.00" to 0L,
            "-0" to 0L,
            "1.5" to null,
            "12e-1" to null,
            "9223372036854775807" to Long.MAX_VALUE,
            "9.223372036854775807e18" to Long.MAX_VALUE,
            "9223372036854775808" to null,
            "-9223372036854775808" to Long.MIN_VALUE,
            "-9223372036854775809" to null,
            "1e19" to null,
            "1e999999999999" to null
        )
        for ((raw, expectedLong) in cases) {
            val n = JsonNumber(raw)
            val doc = mapOf<String, Any?>("v" to n)
            assertEquals(expectedLong, n.toLongOrNull(), "toLongOrNull('$raw')")
            assertEquals(doc.long("v"), n.toLongOrNull(), "long parity for '$raw'")
            val expectedInt = expectedLong?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
            assertEquals(expectedInt, n.toIntOrNull(), "toIntOrNull('$raw')")
            assertEquals(doc.int("v"), n.toIntOrNull(), "int parity for '$raw'")
        }
    }

    @Test
    fun arbitraryPrecisionNumberSubclassesAreExactEverywhere() {
        // Pure-KMP Number subclass simulating BigInteger / BigDecimal across JVM, Native, and JS
        class ExactCustomNumber(private val text: String) : Number() {
            override fun toByte(): Byte = toInt().toByte()
            override fun toDouble(): Double = text.toDoubleOrNull() ?: Double.POSITIVE_INFINITY
            override fun toFloat(): Float = toDouble().toFloat()
            override fun toInt(): Int = text.toIntOrNull() ?: 0
            override fun toLong(): Long = text.toLongOrNull() ?: 0L
            override fun toShort(): Short = toInt().toShort()
            override fun toString(): String = text
        }

        // Short & Byte work identically on every target (JVM, Native, JS, Wasm)
        val primDoc: JMap = mapOf("shortVal" to 7.toShort(), "byteVal" to 3.toByte())
        assertEquals(7, primDoc.int("shortVal"))
        assertEquals(3L, primDoc.long("byteVal"))
        assertTrue(Json.equals(7.toShort(), 7))
        assertTrue(Json.equals(3.toByte(), 3L))
        assertEquals("7", Json.stringify(7.toShort()))
        assertEquals("3", Json.stringify(3.toByte()))

        val huge400 = ExactCustomNumber("1E+400")
        // Kotlin/JS compiles `x is Number` to `typeof x === "number" || x instanceof Long`,
        // so custom Number() subclasses do not satisfy `is Number` at runtime on JS.
        if ((huge400 as Any) !is Number) return

        val huge401 = ExactCustomNumber("1E+401")
        val hugeInt = ExactCustomNumber("999999999999999999999999999999")
        val preciseLong = ExactCustomNumber("9007199254740993") // 2^53 + 1 (loses precision via Double)
        val price = ExactCustomNumber("19.95")

        // Never conflated with Double.POSITIVE_INFINITY
        assertFalse(Json.equals(huge400, huge401))
        assertFalse(Json.equals(huge400, Double.POSITIVE_INFINITY))
        assertTrue(Json.equals(huge400, JsonNumber("1e400")))
        assertEquals(Json.key(huge400), Json.key(JsonNumber("1e400")))
        assertFalse(Json.key(huge400) == Json.key(huge401))

        val doc: JMap = mapOf(
            "huge400" to huge400,
            "hugeInt" to hugeInt,
            "preciseLong" to preciseLong,
            "price" to price
        )
        assertEquals(JsonNumber("1E+400"), doc.num("huge400"))
        assertEquals(JsonNumber("999999999999999999999999999999"), doc.num("hugeInt"))
        assertEquals(9007199254740993L, doc.long("preciseLong"))
        assertNull(doc.int("preciseLong"))

        // sumExact must include arbitrary-precision Numbers (never silently skip them)
        val rows = listOf<JMap>(
            mapOf("v" to hugeInt),
            mapOf("v" to ExactCustomNumber("1")),
            mapOf("v" to price)
        )
        assertTrue(
            rows.sumExact("v").numericallyEquals(JsonNumber("1000000000000000000000000000019.95")),
            "sumExact dropped arbitrary-precision Number"
        )

        // Serializer emits exact tokens for valid custom Numbers and rejects non-finite ones
        assertEquals("1E+400", Json.stringify(huge400))
        val nonFiniteCustom = object : Number() {
            override fun toByte(): Byte = 0
            override fun toDouble(): Double = Double.NaN
            override fun toFloat(): Float = Float.NaN
            override fun toInt(): Int = 0
            override fun toLong(): Long = 0L
            override fun toShort(): Short = 0
            override fun toString(): String = "NotAValidJsonNumber"
        }
        assertFailsWith<IllegalArgumentException> { Json.stringify(nonFiniteCustom) }
    }

    @Test
    fun floatAndDoubleCanonicalEqualityMatchesRuntimeValue() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        assertTrue(Json.equals(1.5f, 1.5))
        assertTrue(Json.equals(2.0f, 2))
        assertTrue(Json.equals(1.1f, 1.1f.toDouble()))
        assertEquals(Json.key(1.1f), Json.key(1.1f.toDouble()))

        // On JVM/Native, binary32 1.1f != binary64 1.1 (false); on Kotlin/JS, Float erases to 64-bit JS number (true).
        // Json.equals and Json.key must always agree with the actual widened IEEE 754 value `1.1f.toDouble() == 1.1`.
        val sameValue = 1.1f.toDouble() == 1.1
        assertEquals(sameValue, Json.equals(1.1f, 1.1))
        assertEquals(sameValue, Json.key(1.1f) == Json.key(1.1))
    }

    @Test
    fun zeroAllocJsonNumberCompareHandlesPrefixTailsAndHugeExponents() {
        val pairs = listOf(
            Triple("0", "-0.0e999999999999999999999", 0),
            Triple("1", "1.000", 0),
            Triple("1", "1.05", -1),
            Triple("1.05", "1", 1),
            Triple("-1", "-1.05", 1),
            Triple("1e000000000000000000000005", "100000", 0),
            Triple("10e999999999999999999998", "1e999999999999999999999", 0),
            Triple("1e-999999999999999999999", "1e-999999999999999999998", -1),
            Triple("0.001e3", "1.0", 0),
            Triple("0.000000000000000000000000000001", "1e-30", 0)
        )
        for ((a, b, exp) in pairs) {
            assertEquals(exp, sgn(JsonNumber(a).compareTo(JsonNumber(b))), "$a <=> $b")
            assertEquals(-exp, sgn(JsonNumber(b).compareTo(JsonNumber(a))), "$b <=> $a")
        }
    }

    @Test
    fun objAccessorExtractsNestedObjectsCleanlyOnJMapAndJsonScope() {
        val doc = Json.parseObject(
            """
            {
              "": { "secret": 42 },
              "hosts": {
                "192.168.1.1": { "port": 8080, "tls": { "enabled": true } }
              },
              "users": [
                { "id": 1, "name": "Ada" },
                null,
                "not-an-object"
              ],
              "empty": {},
              "arr": [1, 2],
              "scalar": "hello",
              "nil": null
            }
            """.trimIndent()
        )

        // Direct JMap.obj reads: simple, nested, quoted, indexed, empty object
        val host = doc.obj("hosts.\"192.168.1.1\"")
        assertEquals(8080, host?.int("port"))
        assertEquals(true, host?.obj("tls")?.bool("enabled"))
        assertEquals("Ada", doc.obj("users[0]")?.str("name"))
        assertEquals(42, doc.obj("\"\"")?.int("secret"))
        assertEquals(emptyMap<String, Any?>(), doc.obj("empty"))

        // Non-maps, missing paths, wildcards, and empty path "" all return null
        assertNull(doc.obj(""))
        assertNull(doc.obj("missing"))
        assertNull(doc.obj("nil"))
        assertNull(doc.obj("scalar"))
        assertNull(doc.obj("arr"))
        assertNull(doc.obj("users"))
        assertNull(doc.obj("users[1]"))
        assertNull(doc.obj("users[2]"))
        assertNull(doc.obj("users[*]"))
        assertNull(doc.obj("a["))

        // JsonScope (withJson + root array + null receiver)
        val rootArr: Any? = Json.parseAny("""[{"x": 1, "y": 2}, null, 99]""")
        val nullRoot: Any? = null
        withJson {
            assertEquals(1, rootArr.obj("[0]")?.int("x"))
            assertNull(rootArr.obj(""))
            assertNull(rootArr.obj("[1]"))
            assertNull(rootArr.obj("[2]"))
            assertNull(nullRoot.obj("a"))
            assertEquals(8080, (doc as Any?).obj("hosts['192.168.1.1']")?.int("port"))
        }

        // Works seamlessly inside shape { } (which implements JsonScope)
        val reshaped = shape {
            "hostPort" to doc.obj("hosts['192.168.1.1']")?.int("port")
            "firstUser" to rootArr.obj("[0]")?.int("y")
        }
        assertEquals(8080, reshaped.int("hostPort"))
        assertEquals(2, reshaped.int("firstUser"))
    }

    @Test
    fun typedMapViewsNavigateDictionaryTreesWithZeroCastingAndO1Lookups() {
        val doc = Json.parseObject(
            """
            {
              "services": {
                "auth": {
                  "region": "us-east-1",
                  "env": {
                    "LOG_LEVEL": "INFO",
                    "ISSUER": "https://auth.example.com",
                    "badNull": null,
                    "badNum": 99
                  }
                },
                "billing": {
                  "region": "eu-west-1",
                  "env": {
                    "LOG_LEVEL": "WARN"
                  }
                },
                "meta": "skip-non-object",
                "nil": null
              },
              "quotas": {
                "auth": { "maxRps": 1200 },
                "billing": { "maxRps": 400 }
              },
              "": {
                "inner": { "ok": true }
              }
            }
            """.trimIndent()
        )

        // Nested dictionary traversal (no `as? JMap` or `as? String` casts)
        val collected = ArrayList<String>()
        val quotas = doc.objMap("quotas")
        for ((serviceId, service) in doc.objMap("services")) {
            val maxRps = quotas[serviceId]?.int("maxRps")
            for ((envKey, envVal) in service.strMap("env")) {
                collected += "$serviceId:$envKey($maxRps)=$envVal"
            }
        }
        assertEquals(
            listOf(
                "auth:LOG_LEVEL(1200)=INFO",
                "auth:ISSUER(1200)=https://auth.example.com",
                "billing:LOG_LEVEL(400)=WARN"
            ),
            collected
        )

        // O(1) lookup, containsKey, size, isEmpty, keys, values, entries.contains, equals, hashCode
        val services = doc.objMap("services")
        assertFalse(services.isEmpty())
        assertEquals(2, services.size)
        assertTrue(services.containsKey("auth"))
        assertFalse(services.containsKey("meta"))
        assertFalse(services.containsKey("nil"))
        assertFalse(services.containsKey("missing"))
        assertNull(services["meta"])
        assertEquals(setOf("auth", "billing"), services.keys)

        val authEnv = services["auth"]!!.strMap("env")
        val expectedAuthEnv = mapOf("LOG_LEVEL" to "INFO", "ISSUER" to "https://auth.example.com")
        assertEquals(expectedAuthEnv, authEnv)
        assertEquals(authEnv, expectedAuthEnv)
        assertEquals(expectedAuthEnv.hashCode(), authEnv.hashCode())
        assertTrue(authEnv.entries.contains(expectedAuthEnv.entries.first()))
        assertFalse(authEnv.entries.contains(mapOf("LOG_LEVEL" to "wrong").entries.first()))

        // Root map default path "" vs quoted empty key "\"\"" / "''"
        val rootObjs = doc.objMap()
        assertEquals(setOf("services", "quotas", ""), rootObjs.keys)
        assertEquals(rootObjs, doc.objMap(""))
        assertEquals(setOf("inner"), doc.objMap("\"\"").keys)
        assertEquals(setOf("inner"), doc.objMap("''").keys)
        assertEquals(true, doc.objMap("\"\"")["inner"]?.bool("ok"))

        // Lazy short-circuiting via Map.asSequence()
        var visited = 0
        val firstTwo = doc.objMap("services").asSequence()
            .flatMap { (sid, s) ->
                s.strMap("env").asSequence().map { (k, v) ->
                    visited++
                    "$sid:$k=$v"
                }
            }
            .take(2)
            .toList()
        assertEquals(listOf("auth:LOG_LEVEL=INFO", "auth:ISSUER=https://auth.example.com"), firstTwo)
        assertEquals(2, visited)

        // Strict all-fields validation idiom using raw obj() + typed *Map()
        val rawAuthEnv = doc.obj("services.auth.env")!!
        val typedAuthEnv = rawAuthEnv.strMap()
        assertTrue(typedAuthEnv.size != rawAuthEnv.size)
        assertEquals("badNull", rawAuthEnv.keys.first { it !in typedAuthEnv })

        val rawBillingEnv = doc.obj("services.billing.env")!!
        assertEquals(rawBillingEnv.size, rawBillingEnv.strMap().size)
    }

    @Test
    fun allEightTypedMapViewsRespectStrictConversionsAndJsonScope() {
        val doc: JMap = linkedMapOf(
            "ints" to linkedMapOf<Any?, Any?>(
                "a" to 1,
                "b" to 2L,
                "c" to 3.0,
                "d" to JsonNumber("4.00"),
                "e" to JsonNumber("1e2"),
                "negZero" to JsonNumber("-0"),
                "frac" to 1.5,
                "oob" to 2147483648L,
                "str" to "5",
                "nil" to null,
                123 to 99,      // non-String key must be ignored
                null to 88      // null key must be ignored
            ),
            "longs" to linkedMapOf<String, Any?>(
                "max" to Long.MAX_VALUE,
                "min" to JsonNumber("-9223372036854775808"),
                "tooBig" to JsonNumber("9223372036854775808"),
                "frac" to 2.5,
                "ok" to 42
            ),
            "dbls" to linkedMapOf<String, Any?>(
                "a" to 1.5,
                "b" to JsonNumber("2.25"),
                "c" to 3,
                "nan" to Double.NaN,
                "inf" to Double.POSITIVE_INFINITY,
                "bad" to "1.5"
            ),
            "nums" to linkedMapOf<String, Any?>(
                "p1" to JsonNumber("19.95"),
                "p2" to JsonNumber("0.05"),
                "int" to 10,
                "nan" to Double.NaN,
                "bad" to "10"
            ),
            "bools" to linkedMapOf<String, Any?>(
                "on" to true,
                "off" to false,
                "str" to "true",
                "num" to 1,
                "nil" to null
            ),
            "lists" to linkedMapOf<String, Any?>(
                "tags" to listOf("a", "b"),
                "empty" to emptyList<Any?>(),
                "notList" to mapOf("x" to 1),
                "nil" to null
            ),
            "onlyBad" to linkedMapOf<String, Any?>(
                "a" to null,
                "b" to "nope"
            ),
            "arr" to listOf(1, 2, 3)
        )

        assertEquals(
            mapOf("a" to 1, "b" to 2, "c" to 3, "d" to 4, "e" to 100, "negZero" to 0),
            doc.intMap("ints")
        )
        assertEquals(
            mapOf("max" to Long.MAX_VALUE, "min" to Long.MIN_VALUE, "ok" to 42L),
            doc.longMap("longs")
        )
        assertEquals(
            mapOf("a" to 1.5, "b" to 2.25, "c" to 3.0),
            doc.dblMap("dbls")
        )
        val nums = doc.numMap("nums")
        assertEquals(setOf("p1", "p2", "int"), nums.keys)
        assertTrue(nums.values.sum().numericallyEquals(JsonNumber("30")))
        assertEquals(mapOf("on" to true, "off" to false), doc.boolMap("bools"))
        assertEquals(mapOf("tags" to listOf<Any?>("a", "b"), "empty" to emptyList<Any?>()), doc.listMap("lists"))

        // Empty / non-matching / non-map / missing paths
        val emptyInt = doc.intMap("onlyBad")
        assertTrue(emptyInt.isEmpty())
        assertTrue(emptyInt.entries.isEmpty())
        assertEquals(0, emptyInt.size)
        assertEquals(emptyMap<String, Int>(), emptyInt)
        assertEquals(0, emptyInt.hashCode())
        assertEquals(emptyMap<String, Int>(), doc.intMap("arr"))
        assertEquals(emptyMap<String, Int>(), doc.intMap("missing"))
        assertEquals(emptyMap<String, Int>(), doc.intMap("a["))

        // Composition with JMap extensions (Map<String, V> is a JMap)
        assertEquals("""{"on":true,"off":false}""", doc.boolMap("bools").toJsonString())
        assertEquals(mapOf<String, Any?>("on" to true, "off" to false), doc.boolMap("bools").deepCopy())
        assertTrue(doc.boolMap("bools").diff(mapOf("on" to true, "off" to false)).isEmpty())

        // JsonScope (withJson + root array + null receiver + shape)
        val rootArr: Any? = Json.parseAny("""[{"a": 1, "b": "x"}, {"k": "v"}]""")
        val nullRoot: Any? = null
        withJson {
            assertEquals(mapOf("a" to 1), rootArr.intMap("[0]"))
            assertEquals(mapOf("b" to "x"), rootArr.strMap("[0]"))
            assertEquals(mapOf("k" to "v"), rootArr.strMap("[1]"))
            assertEquals(emptyMap<String, Int>(), rootArr.intMap())
            assertEquals(emptyMap<String, String>(), nullRoot.strMap())
            assertEquals(emptyMap<String, JMap>(), nullRoot.objMap("a"))
        }

        val reshaped = shape {
            "firstCount" to rootArr.intMap("[0]")["a"]
            "flagKeys" to doc.boolMap("bools").keys.toList()
        }
        assertEquals(1, reshaped.int("firstCount"))
        assertEquals(listOf("on", "off"), reshaped.list("flagKeys"))
    }

    // =========================================================================
    // 16. parseArray, Root-Array Diff/ApplyDiff, Option A INSERTED
    // =========================================================================

    @Test
    fun parseArrayHandlesValidInvalidBomAndExactMode() {
        val arr = Json.parseArray("""[1, "two", {"k": 19.95}, null]""", exact)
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
    fun rootArrayAndArbitraryValueDiffAndApplyDiffRoundTrip() {
        // 1. Typed List<JMap>.diff + MutableList<JMMap>.applyDiff with JsonScope matchBy
        val beforeNodes: List<JMap> = listOf(
            shape { "meta.id" to "n1"; "port" to 8080; "tags" to mutableListOf("a", "b") },
            shape { "meta.id" to "n2"; "port" to 8080; "tags" to mutableListOf("c") }
        )
        val afterNodes: List<JMap> = listOf(
            shape { "meta.id" to "n0"; "port" to 80; "tags" to mutableListOf("edge") },
            shape { "meta.id" to "n1"; "port" to 8443; "tags" to mutableListOf("a") }
        )

        val lcsDiffs = beforeNodes.diff(afterNodes, ListDiffMode.LCS) { it.str("meta.id") }
        assertTrue(lcsDiffs.any { it.path == "[0]" && it.kind == DiffKind.INSERTED })
        assertTrue(lcsDiffs.any { it.path == "[1]" && it.kind == DiffKind.REMOVED })
        assertTrue(lcsDiffs.any { it.path == "[1].port" && it.kind == DiffKind.CHANGED && it.newValue == 8443 })
        assertTrue(lcsDiffs.any { it.path == "[1].tags[1]" && it.kind == DiffKind.REMOVED })

        val patchedNodes = beforeNodes.deepCopy().applyDiff(lcsDiffs)
        assertEquals(afterNodes, patchedNodes)
        assertEquals(8080, beforeNodes[0].int("port")) // source untouched

        val indexDiffs = beforeNodes.diff(afterNodes, ListDiffMode.INDEX)
        assertEquals(afterNodes, beforeNodes.deepCopy().applyDiff(indexDiffs))

        // 2. MutableList<JMMap>.applyDiff rejects non-map root writes & null-padding atomically
        val typedTarget = beforeNodes.deepCopy()
        val typedSnap = typedTarget.toJsonString()
        assertFailsWith<IllegalStateException> {
            typedTarget.applyDiff(listOf(JsonDiff("[-1]", DiffKind.INSERTED, null, "not-a-map")))
        }
        assertFailsWith<IllegalStateException> {
            typedTarget.applyDiff(listOf(JsonDiff("[0]", DiffKind.CHANGED, null, 123)))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            typedTarget.applyDiff(listOf(JsonDiff("[5]", DiffKind.ADDED, null, shape { "meta.id" to "gap" })))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            typedTarget.applyDiff(listOf(JsonDiff("[5].port", DiffKind.ADDED, null, 8080)))
        }
        assertFailsWith<IllegalArgumentException> {
            typedTarget.applyDiff(listOf(JsonDiff("key", DiffKind.ADDED, null, 1)))
        }
        assertEquals(typedSnap, typedTarget.toJsonString())

        // 3. Json.diff & Json.applyDiff on scalar arrays and root replacements (path == "")
        val oldTags = Json.parseArray("""["edge", "tls", "v1"]""")
        val newTags = Json.parseArray("""["edge", "mtls", "tls", "v1"]""")
        val tagDiffs = Json.diff(oldTags, newTags, ListDiffMode.LCS)
        assertEquals(listOf(JsonDiff("[1]", DiffKind.INSERTED, null, "mtls")), tagDiffs)
        val patchedTags = Json.applyDiff(oldTags, tagDiffs)
        assertEquals(newTags, patchedTags)
        assertEquals(listOf<Any?>("edge", "tls", "v1"), oldTags) // source untouched

        val scalarDiff = Json.diff(1, 2)
        assertEquals(listOf(JsonDiff("", DiffKind.CHANGED, 1, 2)), scalarDiff)
        assertEquals(2, Json.applyDiff(1, scalarDiff))
        assertTrue(Json.diff(1, JsonNumber("1.00")).isEmpty())

        val typeSwapDiff = Json.diff(mapOf("a" to 1), listOf(1, 2))
        assertEquals(listOf(JsonDiff("", DiffKind.CHANGED, mapOf("a" to 1), listOf(1, 2))), typeSwapDiff)
        assertEquals(listOf<Any?>(1, 2), Json.applyDiff(mapOf("a" to 1), typeSwapDiff))

        assertFailsWith<IllegalArgumentException> {
            Json.applyDiff(1, listOf(JsonDiff("", DiffKind.REMOVED, 1, null)))
        }
        assertFailsWith<IllegalStateException> {
            Json.applyDiff(1, listOf(JsonDiff("a", DiffKind.ADDED, null, 2)))
        }
    }

    @Test
    fun applyDiffInsertedOptionANegativeIndicesAndStrictErrors() {
        // -1 appends, -2 inserts before last, -3 prepends on 2-element list
        val doc = Json.parseObject("""{"items": ["A", "B"], "empty": [], "groups": [{"items": ["x"]}, {"items": ["y"]}], "s": 5}""")

        val d1 = doc.deepCopy().applyDiff(listOf(JsonDiff("items[-1]", DiffKind.INSERTED, null, "C")))
        assertEquals(listOf<Any?>("A", "B", "C"), d1.list("items"))
        assertEquals("C", d1.pick("items[-1]"))

        val d2 = doc.deepCopy().applyDiff(listOf(JsonDiff("items[-2]", DiffKind.INSERTED, null, "X")))
        assertEquals(listOf<Any?>("A", "X", "B"), d2.list("items"))
        assertEquals("X", d2.pick("items[-2]"))

        val d3 = doc.deepCopy().applyDiff(listOf(JsonDiff("items[-3]", DiffKind.INSERTED, null, "Z")))
        assertEquals(listOf<Any?>("Z", "A", "B"), d3.list("items"))
        assertEquals("Z", d3.pick("items[-3]"))

        // -1 on empty list inserts at 0
        val dEmpty = doc.deepCopy().applyDiff(listOf(JsonDiff("empty[-1]", DiffKind.INSERTED, null, "first")))
        assertEquals(listOf<Any?>("first"), dEmpty.list("empty"))

        // Multiple insertions: non-negative ascending first, then negative in caller order
        val dMulti = doc.deepCopy().applyDiff(
            listOf(
                JsonDiff("items[-1]", DiffKind.INSERTED, null, "tail1"),
                JsonDiff("items[0]", DiffKind.INSERTED, null, "head"),
                JsonDiff("items[-1]", DiffKind.INSERTED, null, "tail2")
            )
        )
        assertEquals(listOf<Any?>("head", "A", "B", "tail1", "tail2"), dMulti.list("items"))

        // Intermediate negative index uses existing-element indexing; terminal uses post-insertion indexing
        // Also tests O(1) resolved parent-path bucketing when groups[1] and groups[-1] alias the same list
        val dNested = doc.deepCopy().applyDiff(
            listOf(
                JsonDiff("groups[1].items[0]", DiffKind.INSERTED, null, "pre"),
                JsonDiff("groups[-1].items[-1]", DiffKind.INSERTED, null, "post")
            )
        )
        assertEquals(listOf<Any?>("pre", "y", "post"), dNested.list("groups[1].items"))

        // Strict fail-fast & atomicity on underflow, overflow, missing parent, scalar parent, non-index path
        val snap = doc.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> {
            doc.applyDiff(listOf(JsonDiff("items[-4]", DiffKind.INSERTED, null, "oob")))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            doc.applyDiff(listOf(JsonDiff("items[3]", DiffKind.INSERTED, null, "oob")))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            doc.applyDiff(listOf(JsonDiff("empty[-2]", DiffKind.INSERTED, null, "oob")))
        }
        assertFailsWith<IllegalStateException> {
            doc.applyDiff(listOf(JsonDiff("missing[0]", DiffKind.INSERTED, null, "x")))
        }
        assertFailsWith<IllegalStateException> {
            doc.applyDiff(listOf(JsonDiff("s[0]", DiffKind.INSERTED, null, "x")))
        }
        assertFailsWith<IllegalArgumentException> {
            doc.applyDiff(listOf(JsonDiff("items", DiffKind.INSERTED, null, "x")))
        }
        assertEquals(snap, doc.toJsonString(), "failed INSERTED diffs must leave document untouched")
    }

    @Test
    fun typedScalarListViewsAndJsonScalarConvertersHandleMixedArrays() {
        val exactDoc = Json.parseObject(
            """
            {
              "prices": [10, 19.95, 0.05, null, "bad"],
              "ids": [1, 2.0, 3.00, 1.5, 2147483648, "4", null],
              "longs": [1, 9223372036854775807, 9223372036854775808, 2.5],
              "tags": ["a", null, 1, "b"],
              "flags": [true, false, "true", 1, null],
              "onlyBad": [null, "nope"],
              "": [7, 8]
            }
            """.trimIndent(),
            exact
        )

        // Exact mixed-number array: Int(10) + JsonNumber("19.95") + JsonNumber("0.05")
        val prices = exactDoc.numList("prices")
        assertFalse(prices.isEmpty())
        assertEquals(3, prices.size)
        assertTrue(prices.sum().numericallyEquals(JsonNumber("30")))
        assertEquals(listOf(10.0, 19.95, 0.05), exactDoc.dblList("prices"))

        assertEquals(listOf(1, 2, 3), exactDoc.intList("ids"))
        assertEquals(listOf(1L, Long.MAX_VALUE), exactDoc.longList("longs"))
        assertEquals(listOf("a", "b"), exactDoc.strList("tags"))
        assertEquals(listOf(true, false), exactDoc.boolList("flags"))
        assertEquals(listOf(7, 8), exactDoc.intList("\"\""))
        assertTrue(exactDoc.intList("onlyBad").isEmpty())
        assertEquals(0, exactDoc.intList("onlyBad").size)
        assertEquals(emptyList<Int>(), exactDoc.intList("missing"))

        // Lazy streaming short-circuits without materializing
        assertEquals(listOf("a"), exactDoc.strList("tags").asSequence().take(1).toList())

        // JsonScope parity: default path "" on root arrays (including objs() default)
        val rootNums = Json.parseArray("""[10, 19.95, "skip", 0.05]""", exact)
        val rootObjs = Json.parseArray("""[{"id": 1}, "skip", {"id": 2}]""")
        withJson {
            assertTrue(rootNums.numList().sum().numericallyEquals(JsonNumber("30")))
            assertEquals(listOf(10), rootNums.intList())
            assertEquals(listOf("skip"), rootNums.strList())
            assertEquals(listOf(1, 2), rootObjs.objs().map { it.int("id") })
        }

        // Json.* scalar converters on loose Any? values
        assertEquals("hi", Json.str("hi"))
        assertNull(Json.str(5))
        assertEquals(5, Json.int(JsonNumber("5.00")))
        assertNull(Json.int(2147483648L))
        assertEquals(2147483648L, Json.long(2147483648L))
        assertNull(Json.long(1.5))
        assertEquals(1.5, Json.dbl(JsonNumber("1.5")))
        assertNull(Json.dbl(Double.NaN))
        assertEquals(JsonNumber("10"), Json.num(10))
        assertNull(Json.num(Double.POSITIVE_INFINITY))
        assertEquals(true, Json.bool(true))
        assertNull(Json.bool("true"))
        assertTrue(exactDoc.list("prices")!!.mapNotNull(Json::num).sum().numericallyEquals(JsonNumber("30")))
    }

    @Test
    fun jsonKeyWrapperPreservesValueAndAlignsWithJsonEquals() {
        val k1 = Json.key(1)
        val k2 = Json.key(1L)
        val k3 = Json.key(JsonNumber("1.00"))
        assertEquals(k1, k2)
        assertEquals(k2, k3)
        assertEquals(k1.hashCode(), k3.hashCode())
        assertEquals(1, k1.value)
        assertEquals(JsonNumber("1.00"), k3.value)
        assertEquals("1.00", k3.toString())
        assertSame(k3, Json.key(k3))

        val listKey = Json.key(listOf(1, 2))
        assertEquals(Json.key(listOf(1L, JsonNumber("2.0"))), listKey)
        assertEquals("[1, 2]", listKey.toString())

        // Alignment of Json.equals and Json.key on non-String map keys
        val m1 = mapOf<Any?, Any?>(1 to "a", "x" to 2)
        val m2 = mapOf<Any?, Any?>(1L to "a", "x" to 2.0)
        assertTrue(Json.equals(m1, m2))
        assertEquals(Json.key(m1), Json.key(m2))

        val m3 = mapOf<Any?, Any?>(1 to "a", 1L to "a")
        val m4 = mapOf<Any?, Any?>(1L to "a", "x" to "b")
        assertFalse(Json.equals(m3, m4))
    }

    @Test
    fun compiledJsonPathEvaluatesAllAccessorsAndValidatesUpfront() {
        val doc = Json.parseObject(
            """
            {
              "hosts": { "192.168.1.1": { "port": 8080, "tls": true, "tags": ["a", "b"], "nums": [1, 2.5] } },
              "items": [{"id": 1}, "skip", {"id": 2}],
              "env": {"A": "1", "B": 2}
            }
            """.trimIndent(),
            exact
        )

        val pPort = JsonPath.compile("""hosts."192.168.1.1".port""")
        val pHost = JsonPath.compile("""hosts['192.168.1.1']""")
        val pTags = JsonPath.compile("""hosts."192.168.1.1".tags""")
        val pNums = JsonPath.compile("""hosts."192.168.1.1".nums""")
        val pItems = JsonPath.compile("items[*]")
        val pEnv = JsonPath.compile("env")

        assertEquals(8080, pPort.int(doc))
        assertEquals(8080L, pPort.long(doc))
        assertEquals(8080.0, pPort.dbl(doc))
        assertEquals(JsonNumber("8080"), pPort.num(doc))
        assertEquals(true, pHost.obj(doc)?.bool("tls"))
        assertEquals(listOf("a", "b"), pTags.strList(doc))
        assertTrue(pNums.numList(doc).sum().numericallyEquals(JsonNumber("3.5")))
        assertEquals(listOf(1, 2), pItems.objs(doc).map { it.int("id") })
        assertEquals(mapOf("A" to "1"), pEnv.strMap(doc))
        assertEquals(mapOf("B" to 2), pEnv.intMap(doc))

        assertEquals(pPort, JsonPath.compile("""hosts."192.168.1.1".port"""))
        assertEquals(pPort.hashCode(), JsonPath.compile("""hosts."192.168.1.1".port""").hashCode())
        assertEquals("""hosts."192.168.1.1".port""", pPort.toString())

        assertFailsWith<IllegalArgumentException> { JsonPath.compile("") }
        assertFailsWith<IllegalArgumentException> { JsonPath.compile("a[") }
        assertFailsWith<IllegalArgumentException> { JsonPath.compile("a.") }
    }

    @Test
    fun streamingWriteToAndNoCopyIterableSerialization() {
        val doc = Json.parseObject("""{"a":[1,2],"b":{"c":"hi"}}""")
        val out1 = StringBuilder()
        doc.writeJsonTo(out1)
        assertEquals(doc.toJsonString(), out1.toString())

        val outPretty = StringBuilder()
        doc.writeJsonTo(outPretty, pretty = true)
        assertEquals(doc.toJsonString(pretty = true), outPretty.toString())

        // Custom Appendable (not StringBuilder) exercises Appendable-only code paths
        class CustomAppendable : Appendable {
            val sb = StringBuilder()
            override fun append(value: Char): Appendable { sb.append(value); return this }
            override fun append(value: CharSequence?): Appendable { sb.append(value); return this }
            override fun append(value: CharSequence?, startIndex: Int, endIndex: Int): Appendable {
                sb.append(value, startIndex, endIndex); return this
            }
        }
        val custom = CustomAppendable()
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

        // Multi-chunk flush test (> 12 KB payload + long string into CustomAppendable)
        val bigPayload = linkedMapOf<String, Any?>(
            "longText" to ("abc\"def\\ghi\n".repeat(1_000)),
            "rows" to (1..300).map { i -> mapOf("id" to i, "label" to "row-$i") }
        )
        val bigCustom = CustomAppendable()
        bigPayload.writeJsonTo(bigCustom)
        assertEquals(bigPayload.toJsonString(), bigCustom.sb.toString())
    }

    @Test
    fun iterativeEvalStepsNeverOverflowsOnDeepOrWildcardPaths() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return

        // 1. 2,500-deep quoted path (forces evalSteps instead of walkSimpleNestedPath)
        val deep = deepMap(2_500, 99)
        val root = linkedMapOf<String, Any?>("x.y" to deep)
        val deepPath = "\"x.y\"" + ".a".repeat(2_500)
        assertEquals(99, root.int(deepPath))

        // 2. Hostile chained wildcard path: 10,000 consecutive [*] steps
        val doc = linkedMapOf<String, Any?>("a" to listOf(1, 2))
        val wildcardPath = "a" + "[*]".repeat(10_000)
        assertEquals(listOf<Any?>(1, 2), doc.pick(wildcardPath))

        // 3. Chained slices never nest subList wrappers
        val slicePath = "a" + "[0..1]".repeat(10_000)
        assertEquals(listOf<Any?>(1, 2), doc.pick(slicePath))
    }

    @Test
    fun putAtAndRemoveAtHandleReadOnlyNestedContainersAtomically() {
        val readOnlyNested = mapOf("m" to mapOf("items" to listOf("x")))
        val doc = shape {
            "tags" to listOf("a")
            "nested" to readOnlyNested
        }

        // Failed writes against read-only containers must still fail atomically before any mutation
        val snap = doc.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("tags[-5]", "bad") }
        assertFailsWith<IllegalStateException> { doc.putAt("tags.bad", 1) }
        assertFailsWith<IllegalArgumentException> { doc.putAt("tags[5000000]", 1) }
        assertEquals(snap, doc.toJsonString())

        // Valid writes transparently promote nested read-only listOf / mapOf to mutable copies
        doc.putAt("tags[1]", "b")
        assertEquals(listOf("a", "b"), doc.strList("tags"))

        doc.putAt("nested.m.items[1]", "y")
        assertEquals(listOf("x", "y"), doc.strList("nested.m.items"))

        doc.removeAt("tags[0]")
        assertEquals(listOf("b"), doc.strList("tags"))
    }

    @Test
    fun walkSkipsNullKeysAndEnginesStreamNonRandomAccessLists() {
        val mapWithNullKey = linkedMapOf<Any?, Any?>(null to "drop", "ok" to 1)
        val walked = withJson { mapWithNullKey.walk().toList() }
        assertEquals(listOf("", "ok"), walked.map { it.path })

        class SequentialOnlyList<E>(private val backing: List<E>) : AbstractList<E>() {
            override val size: Int get() = backing.size
            override fun get(index: Int): E = backing[index]
        }

        val seqList = SequentialOnlyList<Any?>(listOf(mapOf("id" to 1), "skip", mapOf("id" to 2)))
        val doc: JMap = mapOf("items" to seqList)
        assertEquals(listOf(1, 2), doc.objs("items").asSequence().map { it.int("id") }.toList())
        assertEquals("""{"items":[{"id":1},"skip",{"id":2}]}""", doc.toJsonString())
        assertTrue(Json.equals(doc, doc.deepCopy()))
        assertEquals(Json.key(doc), Json.key(doc.deepCopy()))
        assertEquals(listOf<Any?>(1, 2), doc.findAll("id"))
        assertTrue(doc.walk().any { it.path == "items[2].id" && it.value == 2 })
    }

    // =========================================================================
    // 17. Hybrid Depth-64 Boundary & Primitive LongIntHashMap Parity
    // =========================================================================

    @Test
    fun hybridDepth64HandoffBoundariesForParseSerializeCopyAndDiff() {
        fun nestedJson(depth: Int, leaf: Int) = "{\"a\":".repeat(depth) + leaf + "}".repeat(depth)
        fun nestedArrJson(depth: Int) = "[".repeat(depth) + "1" + "]".repeat(depth)

        // Exercise exact boundary depths 63 (shallow), 64 (handoff), 65 (iterative), and 128
        for (d in listOf(63, 64, 65, 128)) {
            val raw1 = nestedJson(d, 1)
            val raw2 = nestedJson(d, 2)

            val p1 = Json.parseObject(raw1)
            val p2 = Json.parseObject(raw2)
            assertEquals(raw1, p1.toJsonString(), "compact serialize at depth $d")

            // Pretty-print across the depth-64 handoff must match exact indentation and re-parse losslessly
            val pretty1 = p1.toJsonString(pretty = true, indent = "  ")
            assertEquals(p1, Json.parseObject(pretty1), "pretty round-trip at depth $d")
            val leafLine = pretty1.lines().first { it.trim().startsWith("\"a\": 1") }
            assertEquals(d * 2, leafLine.indexOf('"'), "exact indentation at depth $d")

            // Exact maxDepth boundary at 63/64/65
            assertEquals(raw1, Json.parseObject(raw1, maxDepth = d).toJsonString())
            assertFailsWith<JsonParseException>("maxDepth=${d - 1} must reject depth $d") {
                Json.parseObject(raw1, maxDepth = d - 1)
            }
            assertEquals(nestedArrJson(d), Json.stringify(Json.parseArray(nestedArrJson(d), maxDepth = d)))
            assertFailsWith<JsonParseException> {
                Json.parseArray(nestedArrJson(d), maxDepth = d - 1)
            }

            // DeepCopy across depth 63/64/65
            val copy = p1.deepCopy()
            assertEquals(p1, copy, "deepCopy at depth $d")
            assertTrue(copy !== p1)

            // Diff + applyDiff across depth 63/64/65 (both INDEX and LCS)
            val expectedPath = (1..d).joinToString(".") { "a" }
            val dIdx = p1.diff(p2, ListDiffMode.INDEX)
            val dLcs = p1.diff(p2, ListDiffMode.LCS)
            assertEquals(listOf(JsonDiff(expectedPath, DiffKind.CHANGED, 1, 2)), dIdx, "INDEX diff at depth $d")
            assertEquals(listOf(JsonDiff(expectedPath, DiffKind.CHANGED, 1, 2)), dLcs, "LCS diff at depth $d")
            assertEquals(p2, p1.deepCopy().applyDiff(dLcs), "applyDiff at depth $d")
        }

        // Cross-boundary cycle detection: ancestor at depth 2 referenced at depth 70 (inside iterative phase)
        val root = linkedMapOf<String, Any?>()
        val level2 = linkedMapOf<String, Any?>()
        root["r"] = linkedMapOf<String, Any?>("l2" to level2)
        var cur = level2
        repeat(68) {
            val next = linkedMapOf<String, Any?>()
            cur["n"] = next
            cur = next
        }
        cur["cycleBackToShallow"] = level2

        assertFailsWith<IllegalArgumentException> { root.toJsonString() }
        assertFailsWith<IllegalArgumentException> { root.deepCopy() }

        // Mirror the exact key path down to depth 70 so diff and Json.equals traverse across the depth-64 handoff
        val otherRoot = linkedMapOf<String, Any?>()
        val otherLevel2 = linkedMapOf<String, Any?>()
        otherRoot["r"] = linkedMapOf<String, Any?>("l2" to otherLevel2)
        var otherCur = otherLevel2
        repeat(68) {
            val next = linkedMapOf<String, Any?>()
            otherCur["n"] = next
            otherCur = next
        }
        otherCur["cycleBackToShallow"] = linkedMapOf<String, Any?>("n" to 1)

        assertFailsWith<IllegalArgumentException> { root.diff(otherRoot) }
        assertFailsWith<IllegalArgumentException> { root.diff(otherRoot, ListDiffMode.LCS) }
        assertFailsWith<IllegalArgumentException> { Json.equals(root, otherRoot) }
    }

    @Test
    fun lcsLongIntHashMapHandlesEdgeLongsAndMixedNumericIdentityTypes() {
        // Test 0L, -0.0, Long.MIN_VALUE, Long.MAX_VALUE, Int/Long/Double/JsonNumber equivalence,
        // and strict separation from String "1" and null/Json.key(null)
        val left: List<JMap> = listOf(
            linkedMapOf("id" to 0, "v" to "zero-old"),
            linkedMapOf("id" to Long.MIN_VALUE, "v" to "min-old"),
            linkedMapOf("id" to Long.MAX_VALUE, "v" to "max-old"),
            linkedMapOf("id" to 1, "v" to "one-int"),
            linkedMapOf("id" to "1", "v" to "one-str"),
            linkedMapOf("id" to 1.5, "v" to "frac-old"),
            linkedMapOf("id" to Double.NaN, "v" to "nan-old")
        )
        val right: List<JMap> = listOf(
            linkedMapOf("id" to JsonNumber("-0"), "v" to "zero-new"),
            linkedMapOf("id" to JsonNumber("-9223372036854775808"), "v" to "min-new"),
            linkedMapOf("id" to Long.MAX_VALUE, "v" to "max-new"),
            linkedMapOf("id" to 1.0, "v" to "one-int-new"),
            linkedMapOf("id" to "1", "v" to "one-str-new"),
            linkedMapOf("id" to JsonNumber("1.50"), "v" to "frac-new"),
            linkedMapOf("id" to Float.NaN, "v" to "nan-new")
        )

        val diffs = left.diff(right, ListDiffMode.LCS) { it["id"] }
        // Every single element should match by identity -> 0 REMOVED, 0 INSERTED, only 7 field CHANGED ops on `.v`!
        assertEquals(0, diffs.count { it.kind == DiffKind.REMOVED || it.kind == DiffKind.INSERTED }, "diffs=$diffs")
        assertEquals(7, diffs.size, "diffs=$diffs")
        assertTrue(diffs.all { it.kind == DiffKind.CHANGED && it.path.endsWith(".v") }, "diffs=$diffs")
        assertTrue(Json.equals(right, left.deepCopy().applyDiff(diffs)))

        // Ensure direct Double/Float/Int/Long arrays serialize & diff cleanly including -0.0 and NaN
        val primArrs = linkedMapOf<String, Any?>(
            "ints" to intArrayOf(1, 2, 3),
            "longs" to longArrayOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE),
            "dbls" to doubleArrayOf(-0.0, 0.5, 1.25),
            "flts" to floatArrayOf(-0.0f, 1.5f),
            "bools" to booleanArrayOf(true, false),
            "bytes" to byteArrayOf(-1, 2),
            "shorts" to shortArrayOf(-3, 4),
            "chars" to charArrayOf('A', '"', '\n')
        )
        val serialized = primArrs.toJsonString()
        assertEquals(
            """{"ints":[1,2,3],"longs":[-9223372036854775808,0,9223372036854775807],"dbls":[-0.0,0.5,1.25],"flts":[-0.0,1.5],"bools":[true,false],"bytes":[-1,2],"shorts":[-3,4],"chars":["A","\"","\n"]}""",
            serialized
        )
        assertFailsWith<IllegalArgumentException> { Json.stringify(doubleArrayOf(Double.NaN)) }
        assertFailsWith<IllegalArgumentException> { Json.stringify(floatArrayOf(Float.POSITIVE_INFINITY)) }
    }

    @Test
    fun regressionsPow10SkewedCapacityShallowEqualsAndEqualNestedLists() {
        // 1. POW10_DOUBLE extended to 10^-22..10^22 bit-exactness
        val expSamples = listOf(
            "1e16" to 1e16,
            "1.5e22" to 1.5e22,
            "123456789012345e-22" to 1.23456789012345e-8,
            "9e-22" to 9e-22,
            "-4.25e20" to -4.25e20,
            "1e23" to 1e23,
            "1e-23" to 1e-23
        )
        for ((raw, expected) in expSamples) {
            assertEquals(expected, Json.parseAny(raw), "STANDARD double mismatch for '$raw'")
            assertEquals(JsonNumber(raw), Json.parseAny(raw, exact), "EXACT mismatch for '$raw'")
        }

        // 2. Hybrid shallow Json.equals across depth 63/64/65 and non-String map keys
        for (d in listOf(1, 2, 3, 63, 64, 65, 100)) {
            assertTrue(Json.equals(deepMap(d, 1), deepMap(d, JsonNumber("1.00"))), "equal at depth $d")
            assertFalse(Json.equals(deepMap(d, 1), deepMap(d, 2)), "not equal at depth $d")
            assertTrue(Json.equals(deepList(d, 1), deepList(d, 1L)), "equal list at depth $d")
            assertFalse(Json.equals(deepList(d, 1), deepList(d, "1")), "not equal list at depth $d")
        }
        assertTrue(Json.equals(mapOf<Any?, Any?>(1 to "a", "k" to 2), mapOf<Any?, Any?>(1L to "a", "k" to 2.0)))
        assertFalse(Json.equals(mapOf<Any?, Any?>(1 to "a", 1L to "a"), mapOf<Any?, Any?>(1L to "a", "x" to "b")))

        // 3. Skewed array (huge first element, tiny remaining elements) serializes accurately
        val hugeFirst = linkedMapOf<String, Any?>("blob" to "x".repeat(20_000))
        val skewed = ArrayList<JMap>(501).apply {
            add(hugeFirst)
            repeat(500) { i -> add(linkedMapOf<String, Any?>("id" to i)) }
        }
        val skewedJson = skewed.toJsonString()
        val reparsedSkewed = Json.parseArray(skewedJson)
        assertEquals(501, reparsedSkewed.size)
        assertEquals(20_000, withJson { reparsedSkewed.str("[0].blob")?.length })
        assertEquals(499, withJson { reparsedSkewed.int("[500].id") })

        // 4. LCS diff equal-list fast path preserves exact diffs on equal vs modified nested lists
        val before = shape {
            "items" to listOf(
                shape { "id" to 1; "tags" to listOf("a", "b"); "codes" to listOf(10, 20) },
                shape { "id" to 2; "tags" to listOf("c", "d"); "codes" to listOf(30) }
            )
        }
        val after = shape {
            "items" to listOf(
                shape { "id" to 1; "tags" to listOf("a", "b"); "codes" to listOf(10L, JsonNumber("20.0")) },
                shape { "id" to 2; "tags" to listOf("c", "x", "d"); "codes" to listOf(30) }
            )
        }
        val diffs = before.diff(after, ListDiffMode.LCS) { it["id"] }
        assertEquals(listOf(JsonDiff("items[1].tags[1]", DiffKind.INSERTED, null, "x")), diffs)
        assertTrue(Json.equals(after, before.deepCopy().applyDiff(diffs)))
    }

    @Test
    fun canonicalDoubleAndJsonNumberHashParityAcrossKeysJoinsAndLcsDiff() {
        // 1. Exact decimal Doubles match equivalent JsonNumbers in Json.equals and Json.key (hashCode + equals)
        val equivPairs = listOf(
            19.95 to JsonNumber("19.950"),
            -19.95 to JsonNumber("-19.9500"),
            1.5f to JsonNumber("1.50"),
            1.5f to 1.5,
            1e20 to JsonNumber("100000000000000000000"),
            1e20 to JsonNumber("1.0e+20"),
            1e-7 to JsonNumber("0.00000010"),
            Double.MAX_VALUE to JsonNumber(Double.MAX_VALUE.toString()),
            Double.MIN_VALUE to JsonNumber(Double.MIN_VALUE.toString()),
            -0.0 to JsonNumber("-0"),
            -0.0f to 0L
        )
        for ((a, b) in equivPairs) {
            assertTrue(Json.equals(a, b), "Json.equals($a, $b)")
            assertEquals(Json.key(a), Json.key(b), "Json.key($a) == Json.key($b)")
            assertEquals(Json.key(a).hashCode(), Json.key(b).hashCode(), "hashCode($a) == hashCode($b)")
        }

        // 2. High-precision JsonNumbers beyond Double precision MUST NOT falsely collide with rounded Double
        val overPrecise = JsonNumber("100000000000000000001")
        assertFalse(Json.equals(1e20, overPrecise))
        assertFalse(Json.key(1e20) == Json.key(overPrecise))
        val beyondDouble = JsonNumber("1e400")
        assertFalse(Json.equals(Double.POSITIVE_INFINITY, beyondDouble))
        assertFalse(Json.key(Double.POSITIVE_INFINITY) == Json.key(beyondDouble))

        // 3. innerJoin and LCS diff matchBy align Double, Float, and JsonNumber fractional keys seamlessly
        val leftRows: List<JMap> = listOf(
            linkedMapOf("k" to 19.95, "v" to "a"),
            linkedMapOf("k" to 1.5f, "v" to "b"),
            linkedMapOf("k" to 1e20, "v" to "c")
        )
        val rightRows: List<JMap> = listOf(
            linkedMapOf("k" to JsonNumber("19.950"), "v" to "a2"),
            linkedMapOf("k" to JsonNumber("1.50"), "v" to "b2"),
            linkedMapOf("k" to JsonNumber("100000000000000000000"), "v" to "c2")
        )
        assertEquals(3, leftRows.innerJoin(rightRows, "k", "k", "r").size)
        val lcsDiffs = leftRows.diff(rightRows, ListDiffMode.LCS) { it["k"] }
        assertEquals(0, lcsDiffs.count { it.kind == DiffKind.REMOVED || it.kind == DiffKind.INSERTED }, "diffs=$lcsDiffs")
        assertEquals(3, lcsDiffs.size, "diffs=$lcsDiffs")
        assertTrue(Json.equals(rightRows, leftRows.deepCopy().applyDiff(lcsDiffs)))
    }

    @Test
    fun pathControlCharactersArePrintableAndRoundTripAcrossAllApis() {
        // Every ASCII control character 0x00..0x1F must escape to printable path text and round-trip cleanly
        for (code in 0x00..0x1F) {
            val key = "k${Char(code)}z"
            val before = linkedMapOf<String, Any?>(key to 1)
            val after = linkedMapOf<String, Any?>(key to 2)
            val diffs = before.diff(after)
            assertEquals(1, diffs.size, "code=$code")
            val path = diffs[0].path
            assertTrue(path.all { it.code >= 0x20 }, "raw control char leaked in diff path for 0x${code.toString(16)}: '$path'")
            assertEquals(2, after.pick(path), "pick failed for 0x${code.toString(16)}: '$path'")
            assertEquals(2, JsonPath.compile(path).int(after), "JsonPath.compile failed for 0x${code.toString(16)}")
            assertEquals(after, before.deepCopy().applyDiff(diffs), "applyDiff failed for 0x${code.toString(16)}")

            val walked = after.walk().first { it.depth == 1 }
            assertEquals(path, walked.path, "walk path must match diff path for 0x${code.toString(16)}")
        }

        // Verify explicit \b, \f, \uXXXX decoding and invalid \u rejection in readQuotedKey
        val special = linkedMapOf<String, Any?>(
            "\u0000" to "nul",
            "\b" to "bs",
            "\u000C" to "ff",
            "a\\b" to "slash",
            "plain.key" to "dot"
        )
        assertEquals("nul", special.str("\"\\u0000\""))
        assertEquals("bs", special.str("\"\\b\""))
        assertEquals("ff", special.str("\"\\f\""))
        assertEquals("slash", special.str("\"a\\\\b\""))
        assertEquals("dot", special.str("\"plain.key\""))
        assertEquals("dot", special.str("plain\\.key"))
        assertNull(special.pick("\"\\u12\""))
        assertNull(special.pick("\"\\u123G\""))
    }

    @Test
    fun numViewsCanConvertPredicateAndPrettyIndentCacheAndDeepPrimitiveArrays() {
        // 1. numMap / numList membership & size checks match evalNum exactly (including NaN/Inf and huge Number)
        class HugeCustomNumber(private val text: String) : Number() {
            override fun toByte(): Byte = 0
            override fun toDouble(): Double = Double.POSITIVE_INFINITY
            override fun toFloat(): Float = Float.POSITIVE_INFINITY
            override fun toInt(): Int = 0
            override fun toLong(): Long = 0L
            override fun toShort(): Short = 0
            override fun toString(): String = text
        }
        val huge = HugeCustomNumber("1E+400")
        val rawMap = linkedMapOf<String, Any?>(
            "int" to 1,
            "long" to 2L,
            "dbl" to 3.5,
            "num" to JsonNumber("4.25"),
            "nan" to Double.NaN,
            "inf" to Float.POSITIVE_INFINITY,
            "str" to "5",
            "nil" to null
        )
        if ((huge as Any) is Number) rawMap["huge"] = huge

        val doc: JMap = mapOf(
            "m" to rawMap,
            "badList" to listOf(Double.NaN, Float.NEGATIVE_INFINITY, "nope", null),
            "goodList" to listOf(Double.NaN, 42, JsonNumber("1.5"))
        )
        val nm = doc.numMap("m")
        assertFalse(nm.isEmpty())
        assertTrue(nm.containsKey("int"))
        assertTrue(nm.containsKey("dbl"))
        assertTrue(nm.containsKey("num"))
        assertFalse(nm.containsKey("nan"))
        assertFalse(nm.containsKey("inf"))
        assertFalse(nm.containsKey("str"))
        assertFalse(nm.containsKey("nil"))
        val expectedCount = if ((huge as Any) is Number) 5 else 4
        if ((huge as Any) is Number) {
            assertTrue(nm.containsKey("huge"))
            assertEquals(JsonNumber("1E+400"), nm["huge"])
        }
        assertEquals(expectedCount, nm.size)
        assertTrue(doc.numList("badList").isEmpty())
        assertFalse(doc.numList("goodList").isEmpty())
        assertEquals(2, doc.numList("goodList").size)

        // 2. Pretty-print indent cache with short indent, long (>16 chars) indent, and deep (>=64) primitive arrays
        val deepPrimRoot = linkedMapOf<String, Any?>()
        var cur = deepPrimRoot
        repeat(68) {
            val next = linkedMapOf<String, Any?>()
            cur["n"] = next
            cur = next
        }
        cur["ints"] = intArrayOf(1, 2, 3)
        cur["dbls"] = doubleArrayOf(-0.0, 2.5)
        cur["chars"] = charArrayOf('X', '\n')
        cur["empty"] = longArrayOf()

        val compactDeep = deepPrimRoot.toJsonString()
        val prettyDeep = deepPrimRoot.toJsonString(pretty = true, indent = "  ")
        val prettyLongIndent = deepPrimRoot.toJsonString(pretty = true, indent = "                    ") // 20 spaces
        assertEquals(Json.parseObject(compactDeep), Json.parseObject(prettyDeep))
        assertEquals(Json.parseObject(compactDeep), Json.parseObject(prettyLongIndent))
        assertTrue(compactDeep.contains("\"ints\":[1,2,3]"))
        assertTrue(compactDeep.contains("\"dbls\":[-0.0,2.5]"))
        assertTrue(compactDeep.contains("\"chars\":[\"X\",\"\\n\"]"))
        assertTrue(compactDeep.contains("\"empty\":[]"))
    }

    // =========================================================================
    // 18. UTF-8 ByteArray Parser, OrNull, JsonPath.quote/of, Root-Array Mutation,
    //     ExactDecimalAccumulator, Hybrid Merge & Lazy-Setup Boundaries
    // =========================================================================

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
            assertEquals(Json.parseAny(raw, exact), Json.parseAny(utf8, exact), "EXACT parity for $raw")

            // Pooled-buffer non-zero offset slice with surrounding garbage bytes (including invalid UTF-8)
            val padded = ByteArray(utf8.size + 10) { 0xFF.toByte() }
            utf8.copyInto(padded, destinationOffset = 5)
            assertEquals(Json.parseAny(raw), Json.parseAny(padded, 5, utf8.size), "slice STANDARD parity for $raw")
            assertEquals(Json.parseAny(raw, exact), Json.parseAny(padded, 5, utf8.size, exact), "slice EXACT parity for $raw")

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

        // Relative byte offset in JsonParseException.position for slices
        val sliceBad = "XXXX{\"a\":@}YYYY".encodeToByteArray()
        val ex = assertFailsWith<JsonParseException> { Json.parseObject(sliceBad, 4, 7) }
        assertEquals(5, ex.position) // index of '@' within "{\"a\":@}"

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
            // Truncated 2-byte / 3-byte / 4-byte sequences
            wrapStringBytes(0xC2) to 2, // quote byte fails continuation check at index 2
            wrapStringBytes(0xE2, 0x82) to 3,
            wrapStringBytes(0xF0, 0x9F, 0x98) to 4,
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
        val r = rng(18)
        // 1. Round-trip parity on 800 random documents (both direct and offset-sliced)
        repeat(800) {
            val doc = randomJson(r, 4)
            val text = Json.stringify(doc, pretty = r.nextBoolean())
            val bytes = text.encodeToByteArray()
            assertEquals(Json.parseAny(text, exact), Json.parseAny(bytes, exact), "EXACT byte parity")
            assertEquals(Json.parseAny(text), Json.parseAny(bytes), "STANDARD byte parity")

            val padLeft = r.nextInt(0, 7)
            val padded = ByteArray(padLeft + bytes.size + 3) { 0xFF.toByte() }
            bytes.copyInto(padded, padLeft)
            assertEquals(Json.parseAny(text, exact), Json.parseAny(padded, padLeft, bytes.size, exact), "slice parity")
        }

        // 2. 2,000 raw byte mutations must only ever produce a valid value or JsonParseException with in-range position
        repeat(2000) {
            val base = Json.stringify(randomJson(r, 3)).encodeToByteArray()
            val mutated = base.copyOf()
            if (mutated.isNotEmpty()) {
                repeat(r.nextInt(1, 4)) {
                    mutated[r.nextInt(mutated.size)] = r.nextInt(0, 256).toByte()
                }
            }
            try {
                val v = Json.parseAny(mutated, exact)
                val re = Json.stringify(v)
                assertEquals(re, Json.stringify(Json.parseAny(re.encodeToByteArray(), exact)))
            } catch (e: JsonParseException) {
                assertTrue(e.position in 0..mutated.size, "byte position ${e.position} out of range 0..${mutated.size}")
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
    fun jsonPathQuoteAndOfPreventPathInjectionAndRoundTrip() {
        // Simple keys return the exact same String instance (zero allocation)
        val simple = "hostName_1"
        assertSame(simple, JsonPath.quote(simple))
        assertSame(simple, JsonPath.of(simple))

        // Special keys are quoted and escaped identically to diff/walk paths
        assertEquals("\"\"", JsonPath.quote(""))
        assertEquals("\"192.168.1.1\"", JsonPath.quote("192.168.1.1"))
        assertEquals("\"a\\\"b\\\\c\\nd\"", JsonPath.quote("a\"b\\c\nd"))
        assertEquals("\"k\\u0000z\"", JsonPath.quote("k\u0000z"))

        assertEquals("""hosts."192.168.1.1".ports[0]""", JsonPath.of("hosts", "192.168.1.1", "ports", 0))
        assertEquals("""[0]."a.b"[-1]""", JsonPath.of(0, "a.b", -1))
        assertEquals("[2]", JsonPath.of(2))

        // Injection-resistant round-trip: malicious runtime key cannot escape into sibling path
        val hostileKey = """192.168.1.1"].admin."x"""
        val dynamicPath = JsonPath.of("hosts", hostileKey, "ports", 0)
        val doc: JMMap = LinkedHashMap()
        doc.putAt(dynamicPath, 8443)
        assertEquals(8443, doc.int(dynamicPath))
        assertEquals(8443, JsonPath.compile(dynamicPath).int(doc))
        assertNull(doc.pick("hosts.\"192.168.1.1\""))

        doc.removeAt(dynamicPath)
        assertEquals(emptyList<Any?>(), doc.list(JsonPath.of("hosts", hostileKey, "ports")))

        // Invalid JsonPath.of arguments throw IllegalArgumentException
        assertFailsWith<IllegalArgumentException> { JsonPath.of() }
        assertFailsWith<IllegalArgumentException> { JsonPath.of("a", 1L) }
        assertFailsWith<IllegalArgumentException> { JsonPath.of("a", true) }
    }

    @Test
    fun mutableObjectListPutAtAndRemoveAtEnforceStrictRootGuards() {
        val nodes: MutableList<JMMap> = mutableListOf(
            shape { "id" to "n1"; "port" to 8080; "tags" to mutableListOf("a", "b") },
            shape { "id" to "n2"; "port" to 8080 }
        )

        // Nested updates, negative root index, nested list auto-padding, and depth-0 append/replace
        nodes.putAt("[0].port", 8443)
        nodes.putAt("[-1].region", "eu-west-1")
        nodes.putAt("[1].tags[2]", "padded-nested-ok")
        nodes.putAt("[2]", mapOf("id" to "n3", "port" to 443)) // append at size (immutable Map promoted to JMMap)
        nodes.putAt("[-1].port", 9443)

        assertEquals(3, nodes.size)
        assertEquals(8443, nodes[0].int("port"))
        assertEquals("eu-west-1", nodes[1].str("region"))
        assertEquals(listOf<Any?>(null, null, "padded-nested-ok"), nodes[1].list("tags"))
        assertEquals(9443, nodes[2].int("port"))

        // Strict rejections leave list untouched (atomic)
        val snap = nodes.toJsonString()
        assertFailsWith<IllegalStateException> { nodes.putAt("[0]", "not-an-object") }
        assertFailsWith<IllegalStateException> { nodes.putAt("[0]", null) }
        assertFailsWith<IllegalStateException> { nodes.putAt("[3]", 123) }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt("[5]", shape { "id" to "gap" }) }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt("[3].port", 80) }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt("[-5].port", 80) }
        assertFailsWith<IllegalArgumentException> { nodes.putAt("key", 1) }
        assertFailsWith<IllegalArgumentException> { nodes.putAt("[*].port", 80) }
        assertFailsWith<IllegalArgumentException> { nodes.removeAt("key") }
        assertEquals(snap, nodes.toJsonString())

        // Root & nested removeAt
        nodes.removeAt("[0].tags[1]")
        assertEquals(listOf("a"), nodes[0].strList("tags"))
        nodes.removeAt("[-1]")
        assertEquals(2, nodes.size)
        nodes.removeAt("[99]") // out-of-bounds remove is safe no-op
        assertEquals(2, nodes.size)
    }

    @Test
    fun exactDecimalAccumulatorMatchesPairwiseAdditionAcrossAllEdgeCases() {
        // 1. Deterministic fuzz comparing sum() / sumExact() / sumExactOf() against pairwise JsonNumber.plus
        val r = rng(19)
        val tokens = listOf(
            "0", "-0", "0.000", "1", "-1", "19.95", "0.05", "-20.00", "0.425", "1e2", "1e-2",
            "1.50", "-1.50", "9223372036854775807", "-9223372036854775808",
            "9223372036854775808", "-9223372036854775809",
            "999999999999999999999999999999", "0.000000000000000000001", "1e25", "-1e25", "12.3400"
        )
        repeat(500) {
            val seq = List(r.nextInt(0, 12)) { JsonNumber(tokens[r.nextInt(tokens.size)]) }
            var expected = JsonNumber.ZERO
            for (n in seq) expected += n

            assertEquals(expected, seq.sum(), "Iterable.sum mismatch on $seq")
            assertEquals(expected, seq.asSequence().sum(), "Sequence.sum mismatch on $seq")

            val rows: List<JMap> = seq.map { mapOf("v" to it) }
            assertEquals(expected, rows.sumExact("v"), "Iterable.sumExact mismatch on $seq")
            assertEquals(expected, rows.asSequence().sumExact("v"), "Sequence.sumExact mismatch on $seq")
            assertEquals(expected, rows.sumExactOf { it.num("v") }, "sumExactOf mismatch on $seq")
        }

        // 2. Large 6,000-row exact decimal sum stays in scaled-Long fast path with exact scale
        val sixK = List<JMap>(6_000) { mapOf("cpu" to JsonNumber("0.425")) }
        assertEquals(JsonNumber("2550.000"), sixK.sumExact("cpu"))

        // 3. Extreme exponent safety limit still throws IllegalArgumentException
        assertFailsWith<IllegalArgumentException> {
            listOf(JsonNumber("1e999999999"), JsonNumber("1")).sum()
        }
        assertFailsWith<IllegalArgumentException> {
            listOf<JMap>(mapOf("v" to JsonNumber("0e99999999999999999999"))).sumExact("v")
        }
    }

    @Test
    fun hybridMergeWithDepth64HandoffAndDirectViewIteratorContracts() {
        // 1. Hybrid mergeWith across exact depth 0, 1, 2, 63, 64, 65, 128 boundaries (both deepCopy & ignoreNulls modes)
        for (d in listOf(1, 2, 3, 63, 64, 65, 128)) {
            val base = deepMap(d, 1)
            val over = deepMap(d, 2)
            assertEquals(over, base.mergeWith(over, deepCopy = true), "mergeWith(deepCopy=true) at depth $d")
            assertEquals(over, base.mergeWith(over, deepCopy = false), "mergeWith(deepCopy=false) at depth $d")
            assertEquals(base, base.mergeWith(deepMap(d, null), ignoreNulls = true), "ignoreNulls at depth $d")
        }

        // Cross-boundary cycle detection in hybrid mergeWith: ancestor at depth 2 referenced at depth 70
        val baseDeep = deepMap(72, 1)
        val cycOver = linkedMapOf<String, Any?>()
        val lvl2 = linkedMapOf<String, Any?>()
        cycOver["a"] = linkedMapOf<String, Any?>("a" to lvl2)
        var cur = lvl2
        repeat(68) {
            val next = linkedMapOf<String, Any?>()
            cur["a"] = next
            cur = next
        }
        cur["a"] = lvl2
        assertFailsWith<IllegalArgumentException> { baseDeep.mergeWith(cycOver, deepCopy = true) }
        assertFailsWith<IllegalArgumentException> { baseDeep.mergeWith(cycOver, deepCopy = false) }
        assertFailsWith<IllegalArgumentException> { emptyMap<String, Any?>().mergeWith(cycOver, ignoreNulls = true) }

        // 2. Lazy depth-0/1 -> depth-2 transition & unwind in ShallowDiffer / ShallowSerializer / deepCopy
        val shallowDepth2Left = shape { "a.b" to 1 }
        val shallowDepth2Right = shape { "a.b" to 2 }
        assertEquals(listOf(JsonDiff("a.b", DiffKind.CHANGED, 1, 2)), shallowDepth2Left.diff(shallowDepth2Right))

        val mixedDepthLeft = shape {
            "flat" to 1
            "deep.a.b" to 10
            "afterDeep" to 2
            "arr" to listOf(shape { "x" to 1 })
        }
        val mixedDepthRight = shape {
            "flat" to 100
            "deep.a.b" to 20
            "afterDeep" to 200
            "arr" to listOf(shape { "x" to 2 })
        }
        val diffs = mixedDepthLeft.diff(mixedDepthRight, ListDiffMode.INDEX)
        assertEquals(
            setOf("flat", "deep.a.b", "afterDeep", "arr[0].x"),
            diffs.map { it.path }.toSet()
        )
        assertEquals(mixedDepthRight, mixedDepthLeft.deepCopy().applyDiff(diffs))
        assertEquals(mixedDepthRight, Json.parseObject(mixedDepthRight.toJsonString()))

        // 3. Direct view Iterator contracts (next without hasNext, repeated hasNext, NoSuchElementException)
        class SeqList<E>(private val backing: List<E>) : AbstractList<E>() {
            override val size: Int get() = backing.size
            override fun get(index: Int): E = backing[index]
        }
        val doc: JMap = linkedMapOf(
            "raObjs" to listOf(null, mapOf("id" to 1), "skip", mapOf("id" to 2)),
            "seqObjs" to SeqList<Any?>(listOf("skip", mapOf("id" to 3))),
            "raInts" to listOf(null, 10, "x", 20),
            "seqInts" to SeqList<Any?>(listOf("x", 30)),
            "dict" to linkedMapOf("a" to 1, "bad" to "no", "b" to 2)
        )

        fun <T> verifyIterator(it: Iterator<T>, expected: List<T>) {
            val got = ArrayList<T>()
            if (expected.isNotEmpty()) {
                // Calling next() without calling hasNext() first must work
                got += it.next()
            }
            while (it.hasNext()) {
                assertTrue(it.hasNext()) // repeated hasNext() must be idempotent
                got += it.next()
            }
            assertFalse(it.hasNext())
            assertFailsWith<NoSuchElementException> { it.next() }
            assertEquals(expected, got)
        }

        verifyIterator(doc.objs("raObjs").iterator(), listOf(mapOf("id" to 1), mapOf("id" to 2)))
        verifyIterator(doc.objs("seqObjs").iterator(), listOf(mapOf("id" to 3)))
        verifyIterator(doc.intList("raInts").iterator(), listOf(10, 20))
        verifyIterator(doc.intList("seqInts").iterator(), listOf(30))
        verifyIterator(doc.intMap("dict").entries.iterator().let { eIt ->
            object : Iterator<Pair<String, Int>> {
                override fun hasNext() = eIt.hasNext()
                override fun next() = eIt.next().let { it.key to it.value }
            }
        }, listOf("a" to 1, "b" to 2))
    }
}

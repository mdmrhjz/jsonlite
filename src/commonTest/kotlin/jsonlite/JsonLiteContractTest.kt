package jsonlite

import kotlin.math.abs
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
 * - Complements JsonLiteTest (readable example tests); this file holds the fuzzers, oracles and policy-gated
 *   suites. Only the public API is used.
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

    /** diff / join / groupBy treat 1, 1L, 1.0 and JsonNumber("1.00") as the same number. */
    val NUMERIC_EQUALITY_BY_VALUE = true

    /** A join alias that collides with an existing field of the left row is an error. */
    val JOIN_ALIAS_COLLISION_THROWS = true

    /** sumInt / sumLong throw on overflow instead of wrapping. */
    val AGGREGATE_OVERFLOW_THROWS = true

    /** STANDARD mode never turns "-0" into 0 or a non-zero decimal underflow into 0.0. */
    val NO_SILENT_NUMBER_LOSS = true

    /** A leading UTF-8 BOM (U+FEFF) is ignored by the parser (RFC 8259 allows this). */
    val ACCEPT_UTF8_BOM = true

    /** deepCopy also copies arrays and non-List iterables (Set) instead of sharing them with the source. */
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
        assertEquals(0, parseJsonAny("0"))
        assertEquals(Int.MAX_VALUE, parseJsonAny("2147483647"))
        assertEquals(Int.MAX_VALUE.toLong() + 1, parseJsonAny("2147483648"))
        assertEquals(Int.MIN_VALUE, parseJsonAny("-2147483648"))
        assertEquals(Int.MIN_VALUE.toLong() - 1, parseJsonAny("-2147483649"))
        assertEquals(Long.MAX_VALUE, parseJsonAny("9223372036854775807"))
        assertEquals(JsonNumber("9223372036854775808"), parseJsonAny("9223372036854775808"))
        assertEquals(Long.MIN_VALUE, parseJsonAny("-9223372036854775808"))
        assertEquals(JsonNumber("-9223372036854775809"), parseJsonAny("-9223372036854775809"))

        assertEquals(100.0, parseJsonAny("1e2"))
        assertEquals(0.5, parseJsonAny("5E-1"))
        assertEquals(-1.5, parseJsonAny("-1.5"))
        assertEquals(JsonNumber("1e2"), parseJsonAny("1e2", exact))
        assertEquals(JsonNumber("1e999"), parseJsonAny("1e999"))
        assertEquals(JsonNumber("-1e999"), parseJsonAny("-1e999"))
    }

    @Test
    fun negativeZeroAndUnderflowAreNotSilentlyLost() {
        if (!ContractPolicy.NO_SILENT_NUMBER_LOSS) return
        val negZero = parseJsonAny("-0").toJsonString()
        assertTrue(negZero == "-0" || negZero == "-0.0", "-0 must keep its sign when re-serialized, got $negZero")

        for (token in listOf("1e-999", "-1e-999", "123e-999", "0.000001e-400")) {
            val d = parseJsonAny(token) as? Double
            assertFalse(d != null && d == 0.0, "'$token' silently became zero in STANDARD mode")
        }
    }

    @Test
    fun utf8BomIsAccepted() {
        if (!ContractPolicy.ACCEPT_UTF8_BOM) return
        assertEquals(1, parseJsonObject("\uFEFF{\"a\":1}")["a"])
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
            val v = parseJsonAny(s, exact)
            val t = v.toJsonString()
            assertEquals(t, parseJsonAny(t, exact).toJsonString(), "not idempotent for '$s'")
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
            val e = assertFailsWith<JsonParseException>("should reject: ${bad.take(40)}") { parseJsonAny(bad) }
            assertTrue(e.position in 0..bad.length, "position ${e.position} out of range for '${bad.take(40)}'")
        }
        for (notObject in listOf("[]", "1", "null", "\"s\"", "true")) {
            assertFailsWith<JsonParseException> { parseJsonObject(notObject) }
        }
    }

    @Test
    fun duplicateKeysLastWins() {
        val m = parseJsonObject("""{"a":1,"b":0,"a":2}""")
        assertEquals(2, m.size)
        assertEquals(2, m["a"])
    }

    @Test
    fun depthLimitsAreExactAndNeverOverflowTheStack() {
        fun arrays(n: Int) = "[".repeat(n) + "]".repeat(n)
        fun objects(n: Int) = "{\"a\":".repeat(n) + "1" + "}".repeat(n)

        parseJsonAny(arrays(512))
        parseJsonAny(objects(512))
        assertFailsWith<JsonParseException> { parseJsonAny(arrays(513)) }
        assertFailsWith<JsonParseException> { parseJsonAny(objects(513)) }

        parseJsonAny(arrays(3), maxDepth = 3)
        assertFailsWith<JsonParseException> { parseJsonAny(arrays(4), maxDepth = 3) }
        assertFailsWith<JsonParseException> { parseJsonAny("[]", maxDepth = 0) }
        assertEquals(1, parseJsonAny("1", maxDepth = 0))

        assertFailsWith<JsonParseException> { parseJsonAny(arrays(200_000)) }
        assertFailsWith<JsonParseException> { parseJsonAny(objects(200_000)) }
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
        val list = parseJsonAny(bigArray) as List<*>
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
        assertEquals(100_000, parseJsonObject(bigObject).size)

        val longStr = "x".repeat(2_000_000)
        assertEquals(longStr, parseJsonAny(longStr.toJsonString()))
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
            val base = randomJson(r, 3).toJsonString(pretty = r.nextBoolean())
            var m = base
            repeat(r.nextInt(1, 4)) { m = mutateText(m, r) }
            try {
                val v = parseJsonAny(m, exact)
                val t = v.toJsonString()
                assertEquals(t, parseJsonAny(t, exact).toJsonString(), "accepted mutant is not stable: ${m.take(80)}")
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
            val s1 = v.toJsonString()
            assertEquals(s1, parseJsonAny(s1, exact).toJsonString(), "compact EXACT round trip")
            assertEquals(
                s1,
                parseJsonAny(v.toJsonString(pretty = true, indent = "\t"), exact).toJsonString(),
                "pretty EXACT round trip"
            )
            val std = parseJsonAny(s1).toJsonString()
            assertEquals(std, parseJsonAny(std).toJsonString(), "STANDARD mode must be stable after one pass")
        }
    }

    // =========================================================================
    // 2. SERIALIZER
    // =========================================================================

    @Test
    fun serializerShapesAndNumbers() {
        assertEquals("""{"1":"a"}""", mapOf(1 to "a").toJsonString())
        assertEquals("[1,2]", setOf(1, 2).toJsonString())
        assertEquals("{}", emptyMap<String, Any?>().toJsonString())
        assertEquals("[]", emptyList<Any?>().toJsonString())
        assertEquals("\"X\"", object { override fun toString() = "X" }.toJsonString())
        assertEquals("-9223372036854775808", Long.MIN_VALUE.toJsonString())
        assertEquals(1.1f.toString(), 1.1f.toJsonString())
        assertEquals(1.1f, (parseJsonAny(1.1f.toJsonString()) as Number).toFloat())

        val doc = linkedMapOf<String, Any?>(
            "a" to listOf(1, 2), "b" to emptyMap<String, Any?>(), "c" to emptyList<Any?>()
        )
        assertEquals(
            "{\n  \"a\": [\n    1,\n    2\n  ],\n  \"b\": {},\n  \"c\": []\n}",
            doc.toJsonString(pretty = true)
        )

        for (d in listOf(0.1, 1e21, 1e-7, Double.MAX_VALUE, Double.MIN_VALUE, 123456.789)) {
            assertEquals(d, parseJsonAny(d.toJsonString()), "Double $d must round-trip bit-exactly")
        }
    }

    @Test
    fun everyControlCharacterAndSpecialCharacterRoundTrips() {
        for (c in 0..0x1f) {
            val s = c.toChar().toString()
            val json = s.toJsonString()
            assertTrue(json.all { it.code >= 0x20 }, "raw control char 0x${c.toString(16)} leaked into output")
            assertEquals(s, parseJsonAny(json), "control char 0x${c.toString(16)}")
        }
        for (s in listOf("\"", "\\", "/", "\u007f", "\u2028", "\u2029", "\uD83D\uDE00", "é", "漢")) {
            assertEquals(s, parseJsonAny(s.toJsonString()))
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
                lone.toJsonString()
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
        expectException("serialize cyclic list") { l.toJsonString() }
        expectException("deepCopy cyclic list") { mapOf("l" to l).deepCopy() }
    }

    @Test
    fun veryDeepStructuresNeverCrashWithAnError() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        var deep: Any? = 1
        repeat(100_000) { deep = arrayListOf(deep) }
        val d = deep
        neverErrors("serialize 100k-deep structure") { d.toJsonString() }
        neverErrors("deepCopy 100k-deep structure") { d.deepCopy() }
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
    // 4. TYPED ACCESSORS, PATHS, FIND
    // =========================================================================

    @Test
    fun typedAccessorsNeverWrapOrSaturate() {
        val doc = parseJsonObject(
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

        assertTrue(doc.num("d")!!.numericallyEquals(JsonNumber("100000000000000000000")))
        assertEquals(JsonNumber("5"), doc.num("ok"))
        assertTrue(doc.num("big")!!.numericallyEquals(JsonNumber("99999999999999999999")))
    }

    @Test
    fun pathReadSemantics() {
        val doc = parseJsonObject("""{"a":[10,20,30,40],"m":[[1,2],[3,4]],"n":null,"e":[],"o":{"k":"v"}}""")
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
    fun findAllSemantics() {
        val d = parseJsonObject("""{"a":{"a":1},"l":[{"a":2},[{"a":3}]],"x":null}""")
        assertEquals(listOf<Any?>(mapOf("a" to 1), 1, 2, 3), d.findAll("a"))
        assertEquals(listOf<Any?>(null), d.findAll("x"))
        assertEquals(emptyList<Any?>(), d.findAll("zzz"))
        assertEquals(emptyList<Any?>(), withJson { (5 as Any?).findAll("a") })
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
            val ctx = "k1=${k1.toJsonString()} k2=${k2.toJsonString()}"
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

        val doc2 = parseJsonObject("""{"a":{}}""")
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
        val doc = parseJsonObject("""{"a":[1,2,3],"n":null,"o":{"k":1},"l":[{"x":1},{"x":2}]}""")
        doc.removeAt("missing.deep.path")
        doc.removeAt("a[99]")
        doc.removeAt("o.k.z")
        doc.removeAt("a.b")
        assertEquals(3, (doc["a"] as List<*>).size)

        doc.removeAt("a[-1]")
        assertEquals(listOf(1, 2), doc.pick("a"))
        doc.removeAt("n")
        assertFalse(doc.containsKey("n"))
        doc.removeAt("l[1].x")
        assertEquals(parseJsonObject("""{"x":1}"""), (doc["l"] as List<*>)[0])
        assertEquals(emptyMap<String, Any?>(), (doc["l"] as List<*>)[1])
    }

    @Test
    fun deepCopyIsolationAndShape() {
        val src = parseJsonObject("""{"m":{"k":[1,{"z":1}]},"l":[[1],[2]],"n":null}""")
        val c = src.deepCopy()
        assertEquals(src, c)
        assertEquals(src.keys.toList(), c.keys.toList())
        assertTrue(c["m"] !== src["m"])
        (c.pick("m.k") as MutableList<Any?>).add(99)
        (c.pick("l[0]") as MutableList<Any?>).add(99)
        assertEquals(parseJsonObject("""{"m":{"k":[1,{"z":1}]},"l":[[1],[2]],"n":null}"""), src)

        val fromImmutable = mapOf("a" to listOf(1)).deepCopy()
        (fromImmutable["a"] as MutableList<Any?>).add(2)
        assertEquals(listOf(1, 2), fromImmutable["a"])

        val s = shape {
            "a.b" to 1
            "a.c[1]" to 2
            "a.b" to 3
        }
        assertEquals(parseJsonObject("""{"a":{"b":3,"c":[null,2]}}"""), s)
    }

    @Test
    fun mergeWithSemantics() {
        val base = parseJsonObject("""{"a":{"x":1,"y":{"z":1}},"l":[1,2],"s":1,"t":{"u":1},"n":1}""")
        val over = parseJsonObject("""{"a":{"y":{"w":2},"x":null},"l":[3],"s":{"now":"map"},"t":5,"n":null}""")
        val merged = base.mergeWith(over)
        assertEquals(
            parseJsonObject("""{"a":{"x":null,"y":{"z":1,"w":2}},"l":[3],"s":{"now":"map"},"t":5,"n":null}"""),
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
        val a = parseJsonObject("""{"keep":1,"chg":1,"rm":2,"nul":null,"n":{"x":[1,2],"y":"s"}}""")
        val b = parseJsonObject("""{"keep":1,"chg":2,"add":3,"nul":null,"n":{"x":[1,2,3],"y":"t"}}""")
        val d = a.diff(b)
        assertEquals(5, d.size)
        assertEquals(
            setOf(
                MapDiff("chg", DiffKind.CHANGED, 1, 2),
                MapDiff("rm", DiffKind.REMOVED, 2, null),
                MapDiff("add", DiffKind.ADDED, null, 3),
                MapDiff("n.x[2]", DiffKind.ADDED, null, 3),
                MapDiff("n.y", DiffKind.CHANGED, "s", "t")
            ),
            d.toSet()
        )

        val empty = parseJsonObject("{}")
        val withNull = parseJsonObject("""{"a":null}""")
        assertEquals(listOf(MapDiff("a", DiffKind.REMOVED, null, null)), withNull.diff(empty))
        assertEquals(listOf(MapDiff("a", DiffKind.ADDED, null, null)), empty.diff(withNull))
        assertEquals(
            listOf(MapDiff("a", DiffKind.CHANGED, null, 0)),
            withNull.diff(parseJsonObject("""{"a":0}"""))
        )

        for ((l, r) in listOf(
            """{"a":{"x":1}}""" to """{"a":[1]}""",
            """{"a":1}""" to """{"a":"1"}""",
            """{"a":[1]}""" to """{"a":null}"""
        )) {
            val diff = parseJsonObject(l).diff(parseJsonObject(r))
            assertEquals(1, diff.size, "$l -> $r")
            assertEquals(DiffKind.CHANGED, diff[0].kind)
        }
        assertTrue(parseJsonObject(l0).diff(parseJsonObject(l0)).isEmpty())
    }

    private val l0 = """{"a":[1,{"b":[null,"x"]}],"c":{"d":1.5}}"""

    @Test
    fun lcsEmitsMinimalInsertedAndRemoved() {
        val l = parseJsonObject("""{"l":[1,2,3]}""")
        assertEquals(
            listOf(MapDiff("l[1]", DiffKind.INSERTED, null, 9)),
            l.diff(parseJsonObject("""{"l":[1,9,2,3]}"""), ListDiffMode.LCS)
        )
        assertEquals(
            listOf(MapDiff("l[1]", DiffKind.REMOVED, 2, null)),
            l.diff(parseJsonObject("""{"l":[1,3]}"""), ListDiffMode.LCS)
        )
        assertEquals(
            setOf(
                MapDiff("l[1]", DiffKind.CHANGED, 2, 9),
                MapDiff("l[2]", DiffKind.CHANGED, 3, 2),
                MapDiff("l[3]", DiffKind.ADDED, null, 3)
            ),
            l.diff(parseJsonObject("""{"l":[1,9,2,3]}""")).toSet()
        )
    }

    @Test
    fun applyDiffRegressionsAroundRemovedAndShiftedElements() {
        // A removed element at [0] and a nested removal inside the element that shifts into [0].
        assertRoundTrips(
            parseJsonObject("""{"users":[{"id":1,"name":"Temp"},{"id":2,"name":"Ada","roles":["dev","ops"]}]}"""),
            parseJsonObject("""{"users":[{"id":2,"name":"Ada","roles":["dev"]}]}"""),
            "descendant-of-removed"
        )
        assertRoundTrips(
            parseJsonObject("""{"u":[{"id":1},{"id":2,"r":["a","b","c"],"m":{"k":1,"j":2}}]}"""),
            parseJsonObject("""{"u":[{"id":2,"r":["a"],"m":{"k":9}}]}"""),
            "nested list+map under shifted element"
        )
        assertRoundTrips(
            parseJsonObject("""{"u":[{"id":1,"r":[1]},{"id":2,"r":[1,2]},{"id":3,"r":[1,2,3]},{"id":4,"r":[]}]}"""),
            parseJsonObject("""{"u":[{"id":3,"r":[3]},{"id":5,"r":[5]},{"id":4,"r":[4,4]}]}"""),
            "two removals + insertion + nested edits"
        )
        assertRoundTrips(
            parseJsonObject("""{"g":[[1,2],[3,4],[5]]}"""),
            parseJsonObject("""{"g":[[3,4],[5,6]]}"""),
            "lists of lists"
        )
        assertRoundTrips(
            parseJsonObject("""{"l":[1,1,2,1]}"""),
            parseJsonObject("""{"l":[1,2,1,1,3]}"""),
            "duplicates"
        )
        assertRoundTrips(
            parseJsonObject("""{"l":[1,2,3,4]}"""),
            parseJsonObject("""{"l":[2,9,4,5]}"""),
            "interleaved removals and insertions"
        )
        assertRoundTrips(
            parseJsonObject("""{"a":{"b":{"c":[1,2,{"d":[1,2,3]}]}}}"""),
            parseJsonObject("""{"a":{"b":{"c":[{"d":[3]},1]}}}"""),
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
            listOf(MapDiff("l[200]", DiffKind.INSERTED, null, 9999)),
            ints.diff(ints2, ListDiffMode.LCS)
        )
    }

    @Test
    fun diffTreatsNumbersByValue() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        fun same(a: Any?, b: Any?) {
            val x = linkedMapOf<String, Any?>("a" to a, "l" to listOf(a))
            val y = linkedMapOf<String, Any?>("a" to b, "l" to listOf(b))
            assertTrue(x.diff(y).isEmpty(), "INDEX: ${a} vs ${b}")
            assertTrue(x.diff(y, ListDiffMode.LCS).isEmpty(), "LCS: ${a} vs ${b}")
        }
        same(1, 1L)
        same(1, 1.0)
        same(1L, JsonNumber("1"))
        same(JsonNumber("1.0"), JsonNumber("1.00"))
        same(JsonNumber("1e2"), 100)
        assertEquals(1, parseJsonObject("""{"a":1}""").diff(parseJsonObject("""{"a":2}""")).size)
        assertEquals(1, parseJsonObject("""{"a":1}""").diff(parseJsonObject("""{"a":"1"}""")).size)
    }

    @Test
    fun applyDiffIdentityAndIsolation() {
        val t = parseJsonObject("""{"a":1}""")
        assertSame(t, t.applyDiff(emptyList()))
        assertSame(t, t.applyDiff(listOf(MapDiff("a", DiffKind.CHANGED, 1, 2))))
        assertEquals(2, t["a"])

        val a = parseJsonObject("""{"k":1}""")
        val b = parseJsonObject("""{"k":1,"n":{"deep":[1]}}""")
        val res = a.deepCopy().applyDiff(a.diff(b))
        (res.pick("n.deep") as MutableList<Any?>).add(2)
        assertEquals(listOf(1), b.pick("n.deep"), "ADDED value leaked a reference into the target")

        val a2 = parseJsonObject("""{"l":[1]}""")
        val b2 = parseJsonObject("""{"l":[{"k":[1]},1]}""")
        val res2 = a2.deepCopy().applyDiff(a2.diff(b2, ListDiffMode.LCS))
        (res2.pick("l[0].k") as MutableList<Any?>).add(2)
        assertEquals(listOf(1), b2.pick("l[0].k"), "INSERTED value leaked a reference into the target")
    }

    // =========================================================================
    // 7. QUERY: filters, ordering, paging, projection
    // =========================================================================

    private fun company(): JMMap = parseJsonObject(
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
    fun queryFiltersAndBooleanComposition() {
        val doc = company()
        assertEquals(listOf(1, 2, 3, 4, 5, 6), ids(doc.query("users") {}))

        assertEquals(listOf(2), ids(doc.query("users") {
            where { it.str("dept") == "eng" }
            where { (it.int("age") ?: 0) > 40 }
        }))
        assertEquals(listOf(3, 4, 5), ids(doc.query("users") {
            anyOf {
                where { it.str("dept") == "ops" }
                where { (it.int("age") ?: 0) > 50 }
            }
        }))
        assertEquals(listOf(1, 5, 6), ids(doc.query("users") {
            anyOf {
                allOf {
                    where { it.str("dept") == "eng" }
                    where { it.int("age") == 36 }
                }
                where { it.int("id") == 5 }
            }
        }))
        assertEquals(emptyList(), ids(doc.query("users") { anyOf { } ; where { false } }))
    }

    @Test
    fun queryOrderingIsNullsLastStableAndChainable() {
        val doc = company()
        assertEquals(listOf(3, 1, 6, 2, 5, 4), ids(doc.query("users") { orderBy { it.int("age") } }))
        assertEquals(listOf(5, 2, 1, 6, 3, 4), ids(doc.query("users") { orderByDesc { it.int("age") } }))
        assertEquals(listOf(2, 1, 6, 3, 4, 5), ids(doc.query("users") {
            orderBy { it.str("dept") }
            orderByDesc { it.int("age") }
        }))
    }

    @Test
    fun queryDistinctOffsetLimit() {
        val doc = company()
        assertEquals(listOf(3, 1, 2, 5, 4), ids(doc.query("users") {
            orderBy { it.int("age") }
            distinctBy { it.int("age") }
        }))
        assertEquals(listOf(3, 4), ids(doc.query("users") { offset(2); limit(2) }))
        assertEquals(listOf(5, 4), ids(doc.query("users") { orderByDesc { it.int("id") }; offset(1); limit(2) }))
        assertEquals(emptyList(), ids(doc.query("users") { offset(10) }))
        assertEquals(emptyList(), ids(doc.query("users") { limit(0) }))
        assertFailsWith<IllegalArgumentException> { doc.query("users") { offset(-1) } }
        assertFailsWith<IllegalArgumentException> { doc.query("users") { limit(-1) } }
    }

    @Test
    fun queryProjectionAndIsolation() {
        val doc = company()
        val rows = doc.query("users") {
            where { it.int("id") == 1 }
            select {
                "who" alias "name"
                "meta.dept" alias "dept"
                "n" to 1
                "x" toIfNotNull null
                "y" toIfNotNull 2
            }
        }
        assertEquals(1, rows.size)
        assertEquals(parseJsonObject("""{"who":"Ada","meta":{"dept":"eng"},"n":1,"y":2}"""), rows[0])

        val src = parseJsonObject("""{"rows":[{"id":1,"tags":["a"],"o":{"k":1}}]}""")
        val plainRows = src.query("rows") {}
        (plainRows[0]["tags"] as MutableList<Any?>).add("z")
        val tagRows = src.query("rows") { select { "copy" alias "tags" } }
        (tagRows[0]["copy"] as MutableList<Any?>).add("z")
        val objRows = src.query("rows") { select { "copy" alias "o" } }
        (objRows[0]["copy"] as MutableMap<String, Any?>)["k"] = 2
        assertEquals(parseJsonObject("""{"rows":[{"id":1,"tags":["a"],"o":{"k":1}}]}"""), src)
    }

    @Test
    fun queryEdgeInputs() {
        val doc = company()
        assertEquals(emptyList(), doc.query("nope") {})
        assertEquals(emptyList(), doc.query("users[0]") {})
        assertEquals(1, parseJsonObject("""{"r":[1,{"a":1},"x",null,[2]]}""").query("r") {}.size)

        val rootList = parseJsonAny("""[{"a":2},{"a":1},3]""") as List<*>
        assertEquals(listOf(1, 2), rootList.query { orderBy { it.int("a") } }.map { it.int("a") })
    }

    // =========================================================================
    // 8. JOINS
    // =========================================================================

    @Test
    fun innerAndLeftJoinSemantics() {
        val doc = company()

        val inner = doc.query("users") {
            innerJoin(doc, "orders", { it["id"] }, { it["userId"] }, "order")
        }
        assertEquals(listOf(1 to 100, 1 to 101, 2 to 102), inner.map { it.int("id") to it.int("order.id") })

        val bosses = doc.query("users") {
            leftJoin(doc, "users", { it["manager"] }, { it["id"] }, "boss")
        }
        assertEquals(listOf(null, "Ada", "Ada", "Linus", "Grace", null), bosses.map { it.str("boss.name") })
        assertTrue(bosses.all { it.containsKey("boss") })

        val fanOut = doc.query("users") {
            innerJoin(doc, "profiles", { it["id"] }, { it["userId"] }, "p")
        }
        assertEquals(listOf(1 to "first", 3 to "third", 3 to "third-b"), fanOut.map { it.int("id") to it.str("p.bio") })

        val noProfile = doc.query("users") {
            leftJoin(doc, "profiles", { it["id"] }, { it["userId"] }, "profile")
            where { it.pick("profile") == null }
        }
        assertEquals(listOf(2, 4, 5, 6), ids(noProfile))

        assertFailsWith<IllegalArgumentException> {
            doc.query("users") { innerJoin(doc, "orders", { it["id"] }, { it["userId"] }, "") }
        }
    }

    @Test
    fun chainedJoinsMultiplyRowsLikeSql() {
        val doc = company()
        val rows = doc.query("users") {
            leftJoin(doc, "profiles", { it["id"] }, { it["userId"] }, "p")
            leftJoin(doc, "orders", { it["id"] }, { it["userId"] }, "o")
        }
        assertEquals(8, rows.size)
        assertEquals(listOf(1, 1, 2, 3, 3, 4, 5, 6), ids(rows))
    }

    @Test
    fun nullJoinKeysNeverMatch() {
        val l = listOf<JMap>(mapOf("k" to null, "n" to 1))
        val r = listOf<JMap>(mapOf("k" to null, "m" to 2))
        assertEquals(0, l.query { innerJoin(r, { it["k"] }, { it["k"] }, "r") }.size)
        val left = l.query { leftJoin(r, { it["k"] }, { it["k"] }, "r") }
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
        assertEquals(4, lefts.query { innerJoin(rights, { it["k"] }, { it["k"] }, "r") }.size)
    }

    @Test
    fun joinAliasCollisionIsAnError() {
        if (!ContractPolicy.JOIN_ALIAS_COLLISION_THROWS) return
        val l = listOf<JMap>(mapOf("id" to 1, "r" to "keep"))
        val r = listOf<JMap>(mapOf("id" to 1))
        expectException("join alias 'r' collides with existing field") {
            l.query { innerJoin(r, { it["id"] }, { it["id"] }, "r") }
        }
    }

    @Test
    fun joinsDoNotMutateOrAliasTheSource() {
        val doc = company()
        val before = doc.toJsonString()
        val rows = doc.query("users") {
            innerJoin(doc, "orders", { it["id"] }, { it["userId"] }, "order")
        }
        assertEquals(before, doc.toJsonString())
        assertNull(doc.pick("users[0].order"))

        (rows[0]["order"] as MutableMap<String, Any?>)["amount"] = "tampered"
        assertEquals(before, doc.toJsonString(), "joined row aliased the source")
        assertEquals(JsonNumber("20.20"), rows[1].num("order.amount"), "rows sharing a right row must not share state")
    }

    // =========================================================================
    // 9. GROUP BY / AGGREGATES
    // =========================================================================

    @Test
    fun groupByDefaultShapeAndOrder() {
        val doc = company()
        val g = doc.groupBy("users", { it.str("dept") }) {}
        assertEquals(listOf("eng", "ops", null), g.map { it["key"] })
        assertTrue(g[2].containsKey("key"))
        assertEquals(listOf(3, 2, 1), g.map { it.int("count") })
        assertEquals(listOf(1, 2, 6), g[0].pick("items[*].id"))

        (g[0].pick("items[0]") as MutableMap<String, Any?>)["name"] = "tampered"
        assertEquals("Ada", doc.str("users[0].name"), "group items must be deep copies")

        assertEquals(emptyList(), doc.groupBy("nope", { it.str("x") }) {})
        assertEquals(1, doc.objs("users").groupQuery({ it.str("dept") }) { having { it.count > 2 } }.size)
    }

    @Test
    fun groupAggregatesAreNullAwareAndExact() {
        val doc = company()
        val g = doc.groupBy("users", { it.str("dept") }) {
            select {
                "dept" to group.key
                "n" to group.count
                "ageSum" to group.sumInt { it.int("age") }
                "ageAvg" to group.avgOf { it.int("age") }
                "oldest" to group.maxOf { it.int("age") }
                "youngest" to group.minOf { it.int("age") }
                "names" to group.collect { it.str("name") }
                "payroll" to group.sumExact("salary")
            }
        }
        assertEquals(3, g.size)

        fun verify(row: JMap, dept: String?, n: Int, sum: Int, avg: Double, max: Int, min: Int, names: List<String>, payroll: String) {
            assertEquals(dept, row["dept"])
            assertEquals(n, row["n"])
            assertEquals(sum, row["ageSum"])
            assertEquals(avg, row["ageAvg"])
            assertEquals(max, row["oldest"])
            assertEquals(min, row["youngest"])
            assertEquals(names, row["names"])
            val total = row["payroll"] as JsonNumber
            assertTrue(total.numericallyEquals(JsonNumber(payroll)), "payroll ${total.raw} != $payroll")
        }
        verify(g[0], "eng", 3, 117, 39.0, 45, 36, listOf("Ada", "Grace", "Barbara"), "380001.5")
        verify(g[1], "ops", 2, 29, 29.0, 29, 29, listOf("Linus", "Ken"), "185000.1")
        verify(g[2], null, 1, 51, 51.0, 51, 51, listOf("Dennis"), "130000")
    }

    @Test
    fun groupHavingOrderingAndPaging() {
        val doc = company()
        fun depts(rows: List<JMap>) = rows.map { it["d"] }

        assertEquals(listOf<Any?>("eng", "ops"), depts(doc.groupBy("users", { it.str("dept") }) {
            having { it.count >= 2 }
            orderByDesc { it.count }
            select { "d" to group.key }
        }))
        assertEquals(listOf<Any?>("ops", null), depts(doc.groupBy("users", { it.str("dept") }) {
            orderBy { it.key }
            offset(1)
            limit(2)
            select { "d" to group.key }
        }))
        assertEquals(listOf<Any?>("eng"), depts(doc.groupBy("users", { it.str("dept") }) {
            having { grp -> grp.sumInt { it.int("age") } > 100 }
            select { "d" to group.key }
        }))
        assertEquals(listOf<Any?>("eng"), depts(doc.groupBy("users", { it.str("dept") }) {
            having { it.count >= 2 }
            having { it.key == "eng" }
            select { "d" to group.key }
        }))
        assertFailsWith<IllegalArgumentException> { doc.groupBy("users", { it.str("dept") }) { limit(-1) } }
    }

    @Test
    fun groupWithJoinFilterDistinctAndCompositeKeys() {
        val doc = company()

        val perUser = doc.groupBy("users", { it.int("id") }) {
            innerJoin(doc, "orders", { it["id"] }, { it["userId"] }, "o")
            select {
                "uid" to group.key
                "n" to group.count
                "total" to group.sumExact { it.num("o.amount") }
            }
        }
        assertEquals(listOf<Any?>(1, 2), perUser.map { it["uid"] })
        assertEquals(listOf<Any?>(2, 1), perUser.map { it["n"] })
        assertEquals("30.3", plain((perUser[0]["total"] as JsonNumber).raw), "10.10 + 20.20 must be exact")
        assertEquals("0.3", plain((perUser[1]["total"] as JsonNumber).raw))

        val distinctGroups = doc.groupBy("users", { it.str("dept") }) {
            distinctBy { it.int("age") }
            select { "d" to group.key; "n" to group.count }
        }
        assertEquals(listOf<Any?>(2, 2, 1), distinctGroups.map { it["n"] })

        val composite = doc.groupBy("users", { listOf(it.str("dept"), it.int("age")) }) {}
        assertEquals(
            listOf<Any?>(
                listOf("eng", 36), listOf("eng", 45), listOf("ops", 29), listOf("ops", null), listOf(null, 51)
            ),
            composite.map { it["key"] }
        )
        assertEquals(listOf<Any?>(2, 1, 1, 1, 1), composite.map { it["count"] })

        val filtered = doc.groupBy("users", { it.str("dept") }) {
            where { it.str("dept") == "eng" }
            select { "n" to group.count }
        }
        assertEquals(listOf<Any?>(3), filtered.map { it["n"] })
    }

    @Test
    fun groupKeysMatchNumbersByValue() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        val rows = listOf<JMap>(
            mapOf("g" to 1), mapOf("g" to 1L), mapOf("g" to 1.0), mapOf("g" to JsonNumber("1.00"))
        )
        val grouped = rows.groupQuery({ it["g"] }) {}
        assertEquals(1, grouped.size, "1, 1L, 1.0 and 1.00 are one group")
        assertEquals(4, grouped[0].int("count"))
    }

    @Test
    fun aggregatesOverflowAndPrecision() {
        if (ContractPolicy.AGGREGATE_OVERFLOW_THROWS) {
            val ints = QueryGroup("k", listOf<JMap>(mapOf("v" to Int.MAX_VALUE), mapOf("v" to 1)))
            expectException("sumInt overflow") { ints.sumInt { it["v"] as? Int } }
            val longs = QueryGroup("k", listOf<JMap>(mapOf("v" to Long.MAX_VALUE), mapOf("v" to 1L)))
            expectException("sumLong overflow") { longs.sumLong { it["v"] as? Long } }
        }

        val tenths = QueryGroup("k", List<JMap>(10) { mapOf("v" to 0.1) })
        assertTrue(abs(tenths.sumDouble { it.dbl("v") } - 1.0) < 1e-9)
        assertTrue(tenths.sumExact { it.num("v") }.numericallyEquals(JsonNumber("1")), "ten times 0.1 must be exactly 1")

        val empty = QueryGroup("k", emptyList<JMap>())
        assertEquals(0, empty.count)
        assertEquals(0, empty.sumInt { it.int("a") })
        assertEquals(0L, empty.sumLong { it.long("a") })
        assertEquals(0.0, empty.sumDouble { it.dbl("a") })
        assertTrue(empty.sumExact { it.num("a") }.numericallyEquals(JsonNumber.ZERO))
        assertNull(empty.avgOf { it.int("a") })
        assertNull(empty.minOf { it.int("a") })
        assertNull(empty.maxOf { it.int("a") })
        assertEquals(emptyList(), empty.collect { it.str("a") })
    }

    // =========================================================================
    // 10. KMP PORTABILITY
    // =========================================================================

    @Test
    fun serializedFloatingPointNumbersAreValidJsonOnEveryPlatform() {
        val doubles = listOf(
            0.1, 1.0, -1.5, 100.0, 4.35, 1e15, 1e16, 1e21, 1e-7, 1e300, 123456789.125,
            Double.MAX_VALUE, -Double.MAX_VALUE, Double.MIN_VALUE
        )
        for (d in doubles) {
            val s = d.toJsonString()
            JsonNumber(s) // throws if the text is not RFC 8259 number grammar on this platform
            val back = (parseJsonAny(s) as Number).toDouble()
            assertEquals(d, back, "Double $d serialized as $s")
        }
        for (f in listOf(0.1f, 1.5f, -16777216f, 3.4028235E38f, 1.17549435E-38f)) {
            val s = f.toJsonString()
            JsonNumber(s)
            assertEquals(f, (parseJsonAny(s) as Number).toFloat(), "Float $f serialized as $s")
        }
        for (z in listOf<Number>(-0.0, -0.0f)) {
            val s = z.toJsonString()
            JsonNumber(s)
            val x = (parseJsonAny(s) as Number).toDouble()
            assertTrue(x == 0.0 && 1.0 / x < 0.0, "negative zero lost: $s")
        }
    }

    @Test
    fun longsBeyondDoublePrecisionSurviveRoundTrips() {
        for (v in listOf(9007199254740993L, -9007199254740993L, Long.MAX_VALUE, Long.MIN_VALUE, 4611686018427387905L)) {
            val text = v.toString()
            assertEquals(v, parseJsonAny(text), "parse $text")
            assertEquals(text, v.toJsonString())
            assertEquals(v, linkedMapOf<String, Any?>("v" to v).long("v"))
        }
        assertEquals("9007199254740993", parseJsonAny("9007199254740993").toJsonString())
        val big = JsonNumber("9007199254740993")
        assertEquals(9007199254740993L, linkedMapOf<String, Any?>("v" to big).long("v"))
    }

    @Test
    fun bomEdgeCases() {
        if (!ContractPolicy.ACCEPT_UTF8_BOM) return
        assertEquals(listOf<Any?>(1), parseJsonAny("\uFEFF[1]"))
        assertEquals(listOf<Any?>(1), parseJsonAny("\uFEFF \n [1]"))
        assertEquals("\uFEFF", (parseJsonAny("[\"\uFEFF\"]") as List<*>)[0], "a BOM inside a string is data")
        assertEquals("\uFEFF", parseJsonAny("\"\\uFEFF\""))
        for (bad in listOf("\uFEFF", "\uFEFF\uFEFF[1]", "[1]\uFEFF", "[\uFEFF1]", "\uFEFF\u00A0[1]")) {
            assertFailsWith<JsonParseException>("BOM edge case of ${bad.length} chars") { parseJsonAny(bad) }
        }
    }

    @Test
    fun loneSurrogateEscapesParseBackLeniently() {
        for (lone in loneSurrogateSamples()) {
            val out = try {
                lone.toJsonString()
            } catch (e: Exception) {
                continue // rejecting is acceptable
            }
            val back = parseJsonAny(out, JsonParseOptions(strictSurrogates = false)) as String
            assertEquals(lone.length, back.length, "escape for ${lone.length}-char string must stay one unit per surrogate")
            assertTrue(back.none { it.isSurrogate() }, "lenient parse must replace lone surrogates")
        }
        assertEquals("\uD83D\uDE00", parseJsonAny("\uD83D\uDE00".toJsonString()))
    }

    // =========================================================================
    // 11. LIMITS MUST BE CONSISTENT ACROSS PARSER / SERIALIZER / COPY
    // =========================================================================

    @Test
    fun parsedDocumentsCanAlwaysBeSerializedAndCopied() {
        fun nested(n: Int) = "{\"a\":".repeat(n) + "1" + "}".repeat(n)
        for (n in listOf(100, 512, 1000, 2047, 2048, 2049, 2500)) {
            val parsed = try {
                parseJsonAny(nested(n), maxDepth = n)
            } catch (e: JsonParseException) {
                continue // the library may cap maxDepth; whatever it accepts must stay usable
            }
            val json = parsed.toJsonString()
            assertEquals(nested(n), json, "serialize at depth $n")
            assertEquals(json, parsed.deepCopy().toJsonString(), "deepCopy at depth $n")
        }
    }

    @Test
    fun hugeMaxDepthNeverCrashesTheParser() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        val text = "[".repeat(100_000) + "]".repeat(100_000)
        neverErrors("parse 100k-deep arrays with maxDepth = Int.MAX_VALUE") {
            parseJsonAny(text, maxDepth = Int.MAX_VALUE)
        }
    }

    // =========================================================================
    // 12. UNGUARDED RECURSION: deep and cyclic structures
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
    fun deepStructuresNeverCrashDiffFindAllMergeOrKeyNormalization() {
        if (!ContractPolicy.STACK_HOSTILE_TESTS) return
        val n = 12_000
        val a = deepMap(n, 1)
        val b = deepMap(n, 2)
        neverErrors("diff of deep maps (INDEX)") { a.diff(b) }
        neverErrors("diff of deep maps (LCS)") { a.diff(b, ListDiffMode.LCS) }
        neverErrors("findAll on a deep map") { a.findAll("a") }
        neverErrors("mergeWith on deep maps") { a.mergeWith(b) }

        val la = deepList(n, 1)
        val lb = deepList(n, 2)
        val ra = linkedMapOf<String, Any?>("l" to la)
        val rb = linkedMapOf<String, Any?>("l" to lb)
        neverErrors("diff of deep lists (INDEX)") { ra.diff(rb) }
        neverErrors("diff of deep lists (LCS)") { ra.diff(rb, ListDiffMode.LCS) }
        val rows = listOf<JMap>(mapOf("k" to la), mapOf("k" to lb))
        neverErrors("groupBy with a deep key") { rows.groupQuery({ it["k"] }) {} }
        neverErrors("distinctBy with a deep key") { rows.query { distinctBy { it["k"] } } }
        neverErrors("join on a deep key") {
            rows.query { innerJoin(rows, { it["k"] }, { it["k"] }, "r") }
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
        expectException("mergeWith on cyclic maps") { a.mergeWith(b) }

        val la = ArrayList<Any?>()
        la.add(la)
        val lb = ArrayList<Any?>()
        lb.add(lb)
        expectException("LCS diff of cyclic lists") { mapOf("l" to la).diff(mapOf("l" to lb), ListDiffMode.LCS) }
        val rows = listOf<JMap>(mapOf("k" to la))
        expectException("groupBy with a cyclic key") { rows.groupQuery({ it["k"] }) {} }

        val arr = arrayOfNulls<Any?>(1)
        arr[0] = arr
        expectException("serialize a self-containing array") { arr.toJsonString() }
    }

    // =========================================================================
    // 13. LCS OPTIMALITY (reference DP oracle) AND LARGE LISTS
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
    // 14. deepCopy: arrays, sets, empties, odd keys, shared siblings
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
        val src = parseJsonObject("""{"e":{},"l":[],"n":[[],{}],"z":null}""")
        val c = src.deepCopy()
        assertEquals(src, c)
        assertTrue(c["e"] !== src["e"] && c["l"] !== src["l"], "empty containers must be copied too")
        (c["e"] as MutableMap<String, Any?>)["k"] = 1
        (c["l"] as MutableList<Any?>).add(1)
        assertEquals(0, (src["e"] as Map<*, *>).size)
        assertEquals(0, (src["l"] as List<*>).size)
        assertTrue(c.containsKey("z"))

        val odd = mapOf<Any?, Any?>(1 to "a", null to "dropped", "k" to null)
        assertEquals(mapOf<Any?, Any?>("1" to "a", "k" to null), odd.deepCopy() as Map<*, *>)

        val rootList = listOf(1, listOf(2)).deepCopy() as MutableList<Any?>
        rootList.add(3)
        assertEquals(3, rootList.size)
        assertEquals(5, (5 as Any?).deepCopy())
        assertEquals("s", ("s" as Any?).deepCopy())
        assertNull((null as Any?).deepCopy())
        val emptyCopy = emptyMap<String, Any?>().deepCopy()
        emptyCopy["x"] = 1
        assertEquals(1, emptyCopy["x"])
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
    // 15. applyDiff is all-or-nothing
    // =========================================================================

    @Test
    fun applyDiffIsAllOrNothing() {
        if (!ContractPolicy.APPLYDIFF_IS_ATOMIC) return
        fun fresh() = parseJsonObject("""{"a":1,"b":5,"l":[1,2,3]}""")

        val conflicting = listOf(
            MapDiff("a", DiffKind.CHANGED, 1, 2),
            MapDiff("l[1]", DiffKind.REMOVED, 2, null),
            MapDiff("b.c", DiffKind.ADDED, null, 1) // b is a scalar: path conflict
        )
        val hugePadding = listOf(
            MapDiff("a", DiffKind.CHANGED, 1, 2),
            MapDiff("l[5000000]", DiffKind.ADDED, null, 1)
        )
        val badSyntax = listOf(
            MapDiff("a", DiffKind.CHANGED, 1, 2),
            MapDiff("x[", DiffKind.ADDED, null, 1)
        )
        for ((name, diffs) in listOf("conflict" to conflicting, "padding" to hugePadding, "syntax" to badSyntax)) {
            val doc = fresh()
            val before = doc.toJsonString()
            expectException("applyDiff with $name") { doc.applyDiff(diffs) }
            assertEquals(before, doc.toJsonString(), "applyDiff ($name) left the document half-patched")
        }
    }

    // =========================================================================
    // 16. JOIN ALIAS RULES, CANONICAL NUMERIC KEYS
    // =========================================================================

    @Test
    fun joinAliasCollisionRules() {
        if (!ContractPolicy.JOIN_ALIAS_COLLISION_THROWS) return
        val rights = listOf<JMap>(mapOf("id" to 1, "r" to "a right-side field is fine"))

        val users = listOf<JMap>(mapOf("id" to 1), mapOf("id" to 2, "r" to null))
        expectException("collision on one of two rows") {
            users.query { leftJoin(rights, { it["id"] }, { it["id"] }, "r") }
        }

        val ok = listOf<JMap>(mapOf("id" to 1)).query { innerJoin(rights, { it["id"] }, { it["id"] }, "r") }
        assertEquals(1, ok.size)
        assertEquals("a right-side field is fine", ok[0].str("r.r"))

        expectException("second join reuses the alias of the first") {
            listOf<JMap>(mapOf("id" to 1)).query {
                leftJoin(rights, { it["id"] }, { it["id"] }, "j")
                leftJoin(rights, { it["id"] }, { it["id"] }, "j")
            }
        }
    }

    private fun row(v: Any?): JMap = mapOf("g" to v)

    private fun numericMix(): List<JMap> =
        listOf(1L, "1", 1, true, null, JsonNumber("1.0"), 0, -0.0, JsonNumber("-0"), Double.NaN, Double.NaN)
            .map { row(it) }

    @Test
    fun canonicalKeysKeepTypesApartAndPreserveFirstSeenKey() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        val grouped = numericMix().groupQuery({ it["g"] }) {}
        // {1L, 1, 1.0}  "1"  true  null  {0, -0.0, -0}  {NaN, NaN}
        assertEquals(listOf(3, 1, 1, 1, 3, 2), grouped.map { it.int("count") })
        assertEquals(1L, grouped[0]["key"], "the first-seen key instance is kept")
        assertEquals("1", grouped[1]["key"])
        assertEquals(true, grouped[2]["key"])
        assertNull(grouped[3]["key"])
    }

    @Test
    fun distinctByAndJoinsUseTheSameNumericRules() {
        if (!ContractPolicy.NUMERIC_EQUALITY_BY_VALUE) return
        assertEquals(6, numericMix().query { distinctBy { it["g"] } }.size)

        val lefts = numericMix().filterNot { (it["g"] as? Double)?.isNaN() == true }
        val rights = listOf<JMap>(
            mapOf("k" to 1, "tag" to "one"),
            mapOf("k" to JsonNumber("0e7"), "tag" to "zero")
        )
        val joined = lefts.query { innerJoin(rights, { it["g"] }, { it["k"] }, "r") }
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
        val nanGroups = nanRows.groupQuery({ it["k"] }) {}
        assertEquals(1, nanGroups.size, "Double.NaN and Float.NaN must form a single group")
        assertEquals(2, nanGroups[0].int("count"))
        assertEquals(1, nanRows.query { distinctBy { it["k"] } }.size)
        assertTrue(mapOf("k" to Double.NaN).diff(mapOf("k" to Float.NaN)).isEmpty())

        // Positive and negative infinities must match across Float/Double without colliding with each other
        val infRows = listOf<JMap>(
            mapOf("k" to Double.POSITIVE_INFINITY),
            mapOf("k" to Float.POSITIVE_INFINITY),
            mapOf("k" to Double.NEGATIVE_INFINITY),
            mapOf("k" to Float.NEGATIVE_INFINITY)
        )
        val infGroups = infRows.groupQuery({ it["k"] }) {}
        assertEquals(listOf(2, 2), infGroups.map { it.int("count") })
        assertTrue(mapOf("k" to Double.POSITIVE_INFINITY).diff(mapOf("k" to Float.POSITIVE_INFINITY)).isEmpty())
        assertEquals(1, mapOf("k" to Double.POSITIVE_INFINITY).diff(mapOf("k" to Double.NEGATIVE_INFINITY)).size)
    }

    // =========================================================================
    // 17. EXACT CONVERSIONS, putAt BOUNDARIES, DEEP NUMERIC EQUALITY, AGGREGATES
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
        val doc = parseJsonObject("""{"l":[1,2,3]}""")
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
        val a = parseJsonObject("""{"a":[{"x":1,"y":[1,2]}],"m":{"n":2}}""")
        val b = linkedMapOf<String, Any?>(
            "a" to listOf(linkedMapOf<String, Any?>("x" to 1.0, "y" to listOf(JsonNumber("1.0"), 2L))),
            "m" to linkedMapOf<String, Any?>("n" to JsonNumber("2e0"))
        )
        assertTrue(a.diff(b).isEmpty(), "INDEX")
        assertTrue(a.diff(b, ListDiffMode.LCS).isEmpty(), "LCS")
        assertTrue(a.diff(b, ListDiffMode.LCS) { it["x"] }.isEmpty(), "LCS + matchBy")

        val pairs = listOf<Pair<Any?, Any?>>(
            1 to "1", 1 to true, 0 to false, 0 to null, "" to null,
            1 to listOf(1), 1 to mapOf("a" to 1), 1 to Double.NaN
        )
        for ((l, r) in pairs) {
            val d = linkedMapOf<String, Any?>("v" to l).diff(linkedMapOf<String, Any?>("v" to r))
            assertEquals(1, d.size, "$l vs $r must differ")
        }
    }

    @Test
    fun aggregateBoundaries() {
        fun group(vararg v: Any?) = QueryGroup("k", v.map { mapOf<String, Any?>("v" to it) })

        assertEquals(Int.MAX_VALUE, group(Int.MAX_VALUE, 0).sumInt { it["v"] as? Int })
        assertEquals(Int.MAX_VALUE, group(Int.MAX_VALUE - 1, 1).sumInt { it["v"] as? Int })
        assertEquals(Int.MIN_VALUE, group(Int.MIN_VALUE, 0).sumInt { it["v"] as? Int })
        assertEquals(0, group(Int.MAX_VALUE, -Int.MAX_VALUE).sumInt { it["v"] as? Int })
        assertEquals(Long.MAX_VALUE, group(Long.MAX_VALUE, 0L).sumLong { it["v"] as? Long })
        assertEquals(Long.MIN_VALUE, group(Long.MIN_VALUE, 0L).sumLong { it["v"] as? Long })

        if (ContractPolicy.AGGREGATE_OVERFLOW_THROWS) {
            expectException("Int.MAX + 1") { group(Int.MAX_VALUE, 1).sumInt { it["v"] as? Int } }
            expectException("Int.MIN - 1") { group(Int.MIN_VALUE, -1).sumInt { it["v"] as? Int } }
            expectException("Long.MAX + 1") { group(Long.MAX_VALUE, 1L).sumLong { it["v"] as? Long } }
            expectException("Long.MIN - 1") { group(Long.MIN_VALUE, -1L).sumLong { it["v"] as? Long } }
        }

        val mixed = group(1, 0.5, JsonNumber("0.25"), null).sumExact { it.num("v") }
        assertTrue(mixed.numericallyEquals(JsonNumber("1.75")), "1 + 0.5 + 0.25 must be exactly 1.75, got ${mixed.raw}")
    }
}

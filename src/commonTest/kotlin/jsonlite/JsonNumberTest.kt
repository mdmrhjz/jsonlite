package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Contract & cross-target numeric torture suite for JVM, Native, JS, and WasmJS:
 * - `JsonNumber` grammar validation, exact O(N) comparison, arithmetic, `Long` oracle, and digit caps
 * - `ExactDecimalAccumulator`, `sum()`, `sumExact` (`String` & `JsonPath`), spill & scale cancellation
 * - Full IEEE 754 `Double` (`±1e-323..±1e308`) and `Float` (`±1e-45..±1e38`) sweeps, Clinger fast-double
 *   boundaries, `2^53 ± 1` / `Int` / `Long` cliffs, all zero forms, and Kotlin/Wasm 2.1.0 `±1e±k` guards
 * - Arbitrary-precision `Number` subclasses, `Json.equals`, and `Json.key` canonical hash parity
 *
 * Platform-specific notes documented inline in this suite:
 * 1. **Kotlin/Wasm 2.1.0 `Double.toString()` bug:** Emits corrupted lead chars (`'0'`, `'/'`, `'.'`, `'\''`,
 *    `'\u001B'`) before `'e'` for 280 powers of ten (`±1e±k`, both negative and positive exponents such as
 *    `±1e-320`, `±1e-308`, `±1e-7`, `±1e31`, `±1e52`); repaired in `sanitizeFloatString` (`JsonNumber.kt`)
 *    and `fixMalformedWasmFloatInPlace` (`JsonSerializer.kt`) by restoring `'1'` whenever `ch !in '1'..'9'`
 *    immediately precedes `'e'`/`'E'`.
 * 2. **Kotlin/Wasm 2.1.0 `String.toDouble()` subnormal drift:** For subnormals (`exp < -307`), Kotlin 2.1.0
 *    Wasm `String.toDouble()` can drift by 1 ULP (e.g., `2e-321` -> `1.996e-321` -> `1.99e-321`), so subnormal
 *    round-trips verify RFC 8259 validity plus parity against `serialized.toDouble()` rather than exact `d`.
 * 3. **IEEE 754 `(2^53, 2^63)` exact-integer `Double`s:** `Json.num(d)` emits `d.toLong().toString()` so
 *    `Json.num`, `Json.long`, `Json.equals`, and `Json.key` all agree on the exact binary64 integer value.
 * 4. **JDK 17 `5e22` boundary:** Hand-written `JsonNumber` parity sweep covers `exp in -21..21` because
 *    `5e22 = 5^23 * 2^22` exceeds 53-bit exactness (`Double.toString(5e22) == "4.9999999999999996E22"` on JDK 17).
 * 5. **Kotlin/JS number semantics:** Uses `Json.dbl(...)` (JS formats `1e19`/`1e20` without `e`, parsing as
 *    `JsonNumber` rather than `Number`) and checks `FloatArray` against `floatArr[0]` (standalone JS `Float`
 *    erases to 64-bit JS `number`, while `FloatArray` is backed by a 32-bit `Float32Array`).
 */
class JsonNumberTest {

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

    private fun hasExponent(raw: String): Boolean = raw.contains('e') || raw.contains('E')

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

    private fun row(v: Any?): JMap = mapOf("g" to v)

    private fun numericMix(): List<JMap> =
        listOf(1L, "1", 1, true, null, JsonNumber("1.0"), 0, -0.0, JsonNumber("-0"), Double.NaN, Double.NaN)
            .map { row(it) }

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

    @Test
    fun jsonNumberAgainstLongOracle() {
        val r = seededRng(3)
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
        // Exact MAX_EXACT_DIGITS (100,000) boundary: 1e99998 + 1 (99,999 digits) succeeds; 1e100000 + 1 (100,001) throws
        val withinCap = JsonNumber("1e99998") + JsonNumber("1")
        assertEquals(99_999, withinCap.raw.length)
        assertTrue(withinCap.raw.startsWith("1000") && withinCap.raw.endsWith("0001"))
        assertFailsWith<IllegalArgumentException> { JsonNumber("1e100000") + JsonNumber("1") }

        expectException("1e999999999 + 1") { JsonNumber("1e999999999") + JsonNumber("1") }
        expectException("1e-999999999 + 1") { JsonNumber("1e-999999999") + JsonNumber("1") }
        assertEquals(1, sgn(JsonNumber("1e999999999").compareTo(JsonNumber("1e999999998"))))
        assertEquals(-1, sgn(JsonNumber("-1e999999999999999999999").compareTo(JsonNumber("0"))))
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
            "1e999999999999" to null,
            "100000000000000000000e-20" to 1L,
            "1e-999999999999999999999" to null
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

        // JsonNumber.toDoubleOrNull() returns finite Doubles and null on overflow
        assertEquals(19.95, JsonNumber("19.95").toDoubleOrNull())
        assertEquals(0.0, JsonNumber("0").toDoubleOrNull())
        assertNull(JsonNumber("1e999").toDoubleOrNull())
        assertNull(JsonNumber("-1e999").toDoubleOrNull())
    }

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

        // Non-finite custom Number subclasses fall back to toDouble() in Json.equals & Json.key
        val nanCustom = ExactCustomNumber("NaN")
        val posInfCustom = ExactCustomNumber("Infinity")
        val negInfCustom = object : Number() {
            override fun toByte(): Byte = 0
            override fun toDouble(): Double = Double.NEGATIVE_INFINITY
            override fun toFloat(): Float = Float.NEGATIVE_INFINITY
            override fun toInt(): Int = 0
            override fun toLong(): Long = 0L
            override fun toShort(): Short = 0
            override fun toString(): String = "-Infinity"
        }
        assertTrue(Json.equals(nanCustom, Double.NaN))
        assertEquals(Json.key(nanCustom), Json.key(Double.NaN))
        assertTrue(Json.equals(posInfCustom, Double.POSITIVE_INFINITY))
        assertEquals(Json.key(posInfCustom), Json.key(Double.POSITIVE_INFINITY))
        assertTrue(Json.equals(negInfCustom, Double.NEGATIVE_INFINITY))
        assertEquals(Json.key(negInfCustom), Json.key(Double.NEGATIVE_INFINITY))

        // Custom Number subclasses inside typed list & map views (intList, longList, dblList, intMap, dblMap)
        val viewDoc: JMap = mapOf(
            "list" to listOf(ExactCustomNumber("42"), preciseLong, price, huge400, nanCustom, "skip"),
            "map" to linkedMapOf(
                "okInt" to ExactCustomNumber("7.00"),
                "bigLong" to preciseLong,
                "price" to price,
                "huge" to huge400,
                "nan" to nanCustom
            )
        )
        assertEquals(listOf(42), viewDoc.intList("list"))
        assertEquals(listOf(42L, 9007199254740993L), viewDoc.longList("list"))
        assertEquals(listOf(42.0, 9007199254740993.0, 19.95), viewDoc.dblList("list"))
        assertEquals(mapOf("okInt" to 7), viewDoc.intMap("map"))
        assertEquals(mapOf("okInt" to 7.0, "bigLong" to 9007199254740993.0, "price" to 19.95), viewDoc.dblMap("map"))
    }

    @Test
    fun floatAndDoubleCanonicalEqualityMatchesRuntimeValue() {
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
    fun canonicalKeysKeepTypesApartAndWorkWithStdlibCollections() {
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

    @Test
    fun numericEqualityIsDeepAndTypeStrict() {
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

        // Non-RandomAccess SequentialOnlyList parity in Json.equals and Json.key (equal, value diff, length diff)
        val seqA = SequentialOnlyList<Any?>(listOf(1, JsonNumber("2.00"), "x"))
        val seqB = SequentialOnlyList<Any?>(listOf(1L, 2.0, "x"))
        val seqShort = SequentialOnlyList<Any?>(listOf(1, 2))
        val seqDiff = SequentialOnlyList<Any?>(listOf(1, 3, "x"))
        assertTrue(Json.equals(seqA, seqB))
        assertEquals(Json.key(seqA), Json.key(seqB))
        assertEquals(Json.key(seqA).hashCode(), Json.key(seqB).hashCode())
        assertFalse(Json.equals(seqA, seqShort))
        assertFalse(Json.equals(seqA, seqDiff))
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
    fun exactSumsAreLosslessAndNullSafe() {
        val doc = companyFixture()
        val totalPayroll = doc.objList("users").sumExact("salary")
        assertTrue(totalPayroll.numericallyEquals(JsonNumber("695001.6")), "got ${totalPayroll.raw}")

        val orderTotalSeq = doc.objList("orders").asSequence().sumExactOf { it.num("amount") }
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

    @Test
    fun exactDecimalAccumulatorMatchesPairwiseAdditionAcrossAllEdgeCases() {
        // 1. Deterministic fuzz comparing sum() / sumExact() / sumExactOf() against pairwise JsonNumber.plus
        val r = seededRng(19)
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
    fun sumExactSupportsCompiledJsonPathOnIterableAndSequence() {
        val rows = Json.parseObjectLines(
            "{\"price\":19.95,\"meta\":{\"tax.usd\":1.05}}\n" +
                "{\"price\":0.05,\"meta\":{\"tax.usd\":0.95}}\n" +
                "{\"price\":null,\"meta\":{}}",
            JsonParseOptions(numberMode = NumberMode.EXACT)
        ).toList()

        val simplePath = JsonPath.compile("price")
        val quotedPath = JsonPath.compile("""meta."tax.usd"""")

        assertEquals(JsonNumber("20.00"), rows.sumExact(simplePath))
        assertEquals(JsonNumber("20.00"), rows.asSequence().sumExact(simplePath))
        assertEquals(JsonNumber("2.00"), rows.sumExact(quotedPath))
        assertEquals(JsonNumber("2.00"), rows.asSequence().sumExact(quotedPath))
    }

    @Test
    fun powerOfTenSweepForDoubleAndFloatAcrossAllExponents() {
        val doubleMantissas = listOf("1", "-1", "2", "-2", "5", "1.5", "-9.9", "1.23456789012345")

        for (exp in -323..308) {
            for (m in doubleMantissas) {
                val literal = "${m}e$exp"
                val d = literal.toDouble()
                if (!d.isFinite() || d == 0.0) continue

                // 1. Stringify must always produce strictly valid RFC 8259 JSON and non-zero mantissa
                //    (catches all 280 Kotlin/Wasm 2.1.0 ±1e±k corruptions: "0e-308", ".e-7", "/e-320", "0e+52", "\u001Be+31", etc.)
                val serialized = Json.stringify(d)
                JsonNumber(serialized)

                // 2. Round-trip through both String and UTF-8 ByteArray parsers must recover exact Double.
                //    - Uses Json.dbl(...) instead of `as Number` because Kotlin/JS formats 1e19/1e20 as
                //      plain integer strings (e.g., "10000000000000000000"), which parse as JsonNumber.
                //    - For subnormals (exp < -307), Kotlin/Wasm 2.1.0's own String.toDouble() can drift
                //      by 1 ULP (e.g., 2e-321 -> 1.996e-321 -> 1.99e-321), so compare against
                //      serialized.toDouble() while still requiring exact match for all normal Doubles.
                val platformRoundTrip = serialized.toDouble()
                val expectedParsed = if (exp >= -307) d else platformRoundTrip
                val parsedStr = Json.parseAny(serialized)
                val parsedBytes = Json.parseAny(serialized.encodeToByteArray())
                assertEquals(expectedParsed, Json.dbl(parsedStr), "String round-trip failed for $literal (serialized=$serialized)")
                assertEquals(expectedParsed, Json.dbl(parsedBytes), "ByteArray round-trip failed for $literal (serialized=$serialized)")

                // 3. DoubleArray serialization must apply the exact same finite-double formatting
                val arrSerialized = Json.stringify(doubleArrayOf(d))
                val arrParsed = Json.parseArray(arrSerialized)
                assertEquals(1, arrParsed.size)
                assertEquals(expectedParsed, Json.dbl(arrParsed[0]), "DoubleArray round-trip failed for $literal (serialized=$arrSerialized)")

                // 4. Json.num(d), Json.long(d), Json.equals, and Json.key must stay mutually consistent on every target
                //    (including exact binary64 integers in (2^53, 2^63) where Double.toString() emits a shorter rounded decimal;
                //    skip Json.equals/key only when Kotlin/Wasm 2.1.0 subnormal toDouble() drifts from d)
                val converted = Json.num(d)!!
                assertEquals(Json.long(d), converted.toLongOrNull(), "Json.long vs Json.num.toLongOrNull mismatch for $literal")
                if (exp >= -307 || platformRoundTrip == d) {
                    assertTrue(Json.equals(d, converted), "Json.equals($d, $converted) failed for $literal")
                    assertEquals(Json.key(d), Json.key(converted), "Json.key parity failed for $literal")
                    assertEquals(Json.key(d).hashCode(), Json.key(converted).hashCode(), "Json.key hashCode parity failed for $literal")
                }
            }
        }

        // Exact decimal parity against hand-written JsonNumber across exact-IEEE-754 power-of-10 exponents.
        // Bounded to -21..21 so all 5 mantissas fit within 5^22 < 2^53 (5e22 = 5^23 * 2^22 is not exact in
        // binary64 and formats as "4.9999999999999996E22" on JDK 17 prior to JDK 19 Schubfach).
        for (exp in -21..21) {
            for (m in listOf("1", "-1", "2", "5", "1.5")) {
                val literal = "${m}e$exp"
                val d = literal.toDouble()
                val jn = JsonNumber(literal)
                assertTrue(Json.equals(d, jn), "Json.equals($d, $jn) failed for $literal")
                assertEquals(Json.key(d), Json.key(jn), "Json.key($d) == Json.key($jn) failed for $literal")
                assertEquals(Json.key(d).hashCode(), Json.key(jn).hashCode(), "hashCode mismatch for $literal")
            }
        }

        // Full Float exponent sweep (-45..38)
        val floatMantissas = listOf("1", "-1", "2", "1.5")
        for (exp in -45..38) {
            for (m in floatMantissas) {
                val literal = "${m}e$exp"
                val f = literal.toFloat()
                if (!f.isFinite() || f == 0.0f) continue

                val serialized = Json.stringify(f)
                JsonNumber(serialized) // must be valid RFC 8259 grammar
                val parsedStr = Json.parseAny(serialized)
                val parsedBytes = Json.parseAny(serialized.encodeToByteArray())
                assertEquals(f, Json.dbl(parsedStr)?.toFloat(), "Float String round-trip failed for $literal (serialized=$serialized)")
                assertEquals(f, Json.dbl(parsedBytes)?.toFloat(), "Float ByteArray round-trip failed for $literal (serialized=$serialized)")

                // Compare against floatArr[0] (not standalone f) because on Kotlin/JS standalone Float
                // erases to 64-bit JS number (1e-45), whereas FloatArray is a real 32-bit Float32Array
                // that rounds 1e-45 on store to Float.MIN_VALUE (1.401298464324817e-45).
                val floatArr = floatArrayOf(f)
                val arrSerialized = Json.stringify(floatArr)
                val arrParsed = Json.parseArray(arrSerialized)
                assertEquals(floatArr[0], Json.dbl(arrParsed[0])?.toFloat(), "FloatArray round-trip failed for $literal")

                assertTrue(Json.num(f) != null, "Json.num($literal) returned null")
                assertTrue(Json.equals(f, f.toDouble()), "Float/Double equality failed for $literal")
                assertEquals(Json.key(f), Json.key(f.toDouble()), "Float/Double key parity failed for $literal")
            }
        }
    }

    @Test
    fun ieee754CliffsIntegerBoundariesAndAllZeroForms() {
        // 1. All zero representations must compare equal and hash identically
        val zeros: List<Any> = listOf(
            0.toByte(),
            0.toShort(),
            0,
            0L,
            0.0,
            -0.0,
            0.0f,
            -0.0f,
            JsonNumber("0"),
            JsonNumber("-0"),
            JsonNumber("0.0"),
            JsonNumber("-0.000"),
            JsonNumber("0e0"),
            JsonNumber("-0.00e9"),
            JsonNumber("0e-500")
        )
        val expectedZeroKey = Json.key(0)
        for (a in zeros) {
            assertEquals(expectedZeroKey, Json.key(a), "Json.key mismatch for zero form $a")
            assertEquals(expectedZeroKey.hashCode(), Json.key(a).hashCode(), "hashCode mismatch for zero form $a")
            for (b in zeros) {
                assertTrue(Json.equals(a, b), "Json.equals($a, $b) must be true")
            }
        }

        // Negative zeros must preserve their sign on serialization and String/ByteArray round-trips
        for (negZeroToken in listOf("-0", "-0.0", "-0e0", "-0.00e5")) {
            val fromStr = Json.parseAny(negZeroToken)
            val fromBytes = Json.parseAny(negZeroToken.encodeToByteArray())
            val outStr = Json.stringify(fromStr)
            val outBytes = Json.stringify(fromBytes)
            assertTrue(outStr.startsWith("-"), "String parse lost negative zero sign for '$negZeroToken': '$outStr'")
            assertTrue(outBytes.startsWith("-"), "ByteArray parse lost negative zero sign for '$negZeroToken': '$outBytes'")
        }
        assertEquals("-0.0", Json.stringify(-0.0))
        assertEquals("-0.0", Json.stringify(-0.0f))
        assertEquals("[-0.0]", Json.stringify(doubleArrayOf(-0.0)))
        assertEquals("[-0.0]", Json.stringify(floatArrayOf(-0.0f)))

        // 2. Int / 2^53 / Long boundaries across String & UTF-8 ByteArray parsers
        val exactIntStrings = listOf(
            "-2147483648" to Int.MIN_VALUE,
            "0" to 0,
            "2147483647" to Int.MAX_VALUE
        )
        for ((lit, expVal) in exactIntStrings) {
            assertEquals(expVal, Json.parseAny(lit))
            assertEquals(expVal, Json.parseAny(lit.encodeToByteArray()))
            assertEquals(expVal, Json.int(Json.parseAny(lit)))
            assertEquals(expVal.toLong(), Json.long(Json.parseAny(lit)))
        }

        val exactLongStrings = listOf(
            "-9223372036854775808" to Long.MIN_VALUE,
            "-9007199254740993" to -9007199254740993L,
            "-9007199254740992" to -9007199254740992L,
            "-9007199254740991" to -9007199254740991L,
            "-2147483649" to -2147483649L,
            "2147483648" to 2147483648L,
            "9007199254740991" to 9007199254740991L,
            "9007199254740992" to 9007199254740992L,
            "9007199254740993" to 9007199254740993L,
            "9223372036854775807" to Long.MAX_VALUE
        )
        for ((lit, expVal) in exactLongStrings) {
            assertEquals(expVal, Json.parseAny(lit), "String parse Long failed for $lit")
            assertEquals(expVal, Json.parseAny(lit.encodeToByteArray()), "ByteArray parse Long failed for $lit")
            assertNull(Json.int(expVal), "Json.int must reject out-of-Int-range $lit")
            assertEquals(expVal, Json.long(expVal), "Json.long failed for $lit")
            assertEquals(lit, Json.stringify(expVal))
        }

        // Beyond Long.MIN_VALUE / Long.MAX_VALUE must stay lossless JsonNumber on String & ByteArray
        for (hugeInt in listOf("-9223372036854775809", "9223372036854775808", "999999999999999999999999999999")) {
            val expected = JsonNumber(hugeInt)
            assertEquals(expected, Json.parseAny(hugeInt))
            assertEquals(expected, Json.parseAny(hugeInt.encodeToByteArray()))
            assertEquals(expected, Json.parseAny(hugeInt, EXACT_OPTIONS))
            assertEquals(expected, Json.parseAny(hugeInt.encodeToByteArray(), EXACT_OPTIONS))
            assertNull(Json.long(expected))
            assertNull(Json.int(expected))
        }

        // Doubles in [-2^63, 2^63) with |d| > 2^53 have exact Long values in Json.num/Json.long/Json.equals
        val minLongDbl = Long.MIN_VALUE.toDouble()
        assertEquals(Long.MIN_VALUE, Json.long(minLongDbl))
        assertEquals(JsonNumber("-9223372036854775808"), Json.num(minLongDbl))
        assertTrue(Json.equals(minLongDbl, Json.num(minLongDbl)))
        assertTrue(Json.equals(minLongDbl, Long.MIN_VALUE))
        val ulpDbl = 1.23456789012345e18
        assertEquals(1234567890123450112L, Json.long(ulpDbl))
        assertEquals(JsonNumber("1234567890123450112"), Json.num(ulpDbl))
        assertTrue(Json.equals(ulpDbl, Json.num(ulpDbl)))
        assertTrue(Json.equals(ulpDbl, 1234567890123450112L))

        // 3. IEEE 754 subnormals, overflow, and underflow
        val extremeFinals = listOf(
            Double.MIN_VALUE,
            -Double.MIN_VALUE,
            2.225073858507201e-308,  // max subnormal
            2.2250738585072014e-308, // min normal
            Double.MAX_VALUE,
            -Double.MAX_VALUE
        )
        for (d in extremeFinals) {
            val s = Json.stringify(d)
            JsonNumber(s)
            // Kotlin/Wasm 2.1.0 String.toDouble() can drift by 1 ULP on subnormals (< 2.2250738585072014e-308)
            val isSubnormal = d == 2.225073858507201e-308 || d == Double.MIN_VALUE || d == -Double.MIN_VALUE
            val expectedDbl = if (isSubnormal) s.toDouble() else d
            assertEquals(expectedDbl, Json.dbl(Json.parseAny(s)), "String extreme Double $d")
            assertEquals(expectedDbl, Json.dbl(Json.parseAny(s.encodeToByteArray())), "ByteArray extreme Double $d")
        }

        val overflowOrUnderflow = listOf(
            "1e309", "-1e309", "1.7976931348623159e308",
            "1e-325", "-1e-325", "1e-999", "-1e-999", "0.000001e-400"
        )
        for (tok in overflowOrUnderflow) {
            val expected = JsonNumber(tok)
            assertEquals(expected, Json.parseAny(tok), "STANDARD String must preserve overflow/underflow '$tok'")
            assertEquals(expected, Json.parseAny(tok.encodeToByteArray()), "STANDARD ByteArray must preserve overflow/underflow '$tok'")
        }
    }

    @Test
    fun clingerFastDoubleBoundariesStringAndUtf8Parity() {
        val boundaryTokens = listOf(
            // Exact 15-digit vs. 16-digit & 17-digit mantissas
            "123456789012345e-5",
            "1234567890123456e-5",
            "12345678901234567e-5",
            "999999999999999e-22",
            "999999999999999e22",
            "9999999999999999e-22",
            "-999999999999999e-22",
            "-999999999999999e22",
            // Exact net exponent boundaries (-23, -22, -1, 0, 1, 22, 23)
            "1e-23", "1e-22", "1e-7", "-1e-7", "0.0000001", "-0.0000001",
            "1e-1", "1.0", "1e0", "1e1", "1e22", "1e23",
            "-1e-23", "-1e-22", "-1e22", "-1e23",
            // Leading-zero fractions with <=15 sig digits
            "0.0000000000000000000123456789012345e20",
            "0.0000000000000000000001",
            "0.00000000000000000000001",
            // Long fractional zero run exceeding fracCount > 1000 fast-path guard
            "0." + "0".repeat(1005) + "1",
            "1." + "0".repeat(1005) + "5",
            // Exponent exceeding expVal > 1000 guard with zero mantissa & leading-zero exponent
            "0.0e1005",
            "-0.0e1005",
            "0.0e-1005",
            "1e000000000000000000000005"
        )

        for (tok in boundaryTokens) {
            val bytes = tok.encodeToByteArray()
            val padded = ByteArray(bytes.size + 6) { 0xFF.toByte() }
            bytes.copyInto(padded, destinationOffset = 3)

            val stdStr = Json.parseAny(tok)
            val stdBytes = Json.parseAny(bytes)
            val stdSlice = Json.parseAny(padded, 3, bytes.size)

            assertEquals(stdStr, stdBytes, "STANDARD String vs ByteArray mismatch for '$tok'")
            assertEquals(stdStr, stdSlice, "STANDARD String vs slice mismatch for '$tok'")

            // Check against platform Double.toDouble() when not underflowing/overflowing
            val ref = tok.toDouble()
            if (ref.isFinite() && (ref != 0.0 || tok.startsWith("0.0e") || tok.startsWith("-0.0e"))) {
                assertEquals(ref, Json.dbl(stdStr), "Double value mismatch for '$tok'")
            }

            // EXACT mode preserves every token losslessly across String, ByteArray, and slice
            val expectedExact = JsonNumber(tok)
            assertEquals(expectedExact, Json.parseAny(tok, EXACT_OPTIONS), "EXACT String mismatch for '$tok'")
            assertEquals(expectedExact, Json.parseAny(bytes, EXACT_OPTIONS), "EXACT ByteArray mismatch for '$tok'")
            assertEquals(expectedExact, Json.parseAny(padded, 3, bytes.size, EXACT_OPTIONS), "EXACT slice mismatch for '$tok'")
        }
    }

    @Test
    fun exactDecimalAccumulatorSpillAndCancellationEdges() {
        // 1. Long fast-path boundaries without spill
        assertEquals(
            JsonNumber("9223372036854775807"),
            listOf(JsonNumber("9223372036854775807"), JsonNumber("0")).sum()
        )
        assertEquals(
            JsonNumber("-9223372036854775808"),
            listOf(JsonNumber("-9223372036854775808"), JsonNumber("0")).sum()
        )

        // 2. 64-bit Long addition overflow -> seamless spill to arbitrary precision
        assertEquals(
            JsonNumber("9223372036854775808"),
            listOf(JsonNumber("9223372036854775807"), JsonNumber("1")).sum()
        )
        assertEquals(
            JsonNumber("-9223372036854775809"),
            listOf(JsonNumber("-9223372036854775808"), JsonNumber("-1")).sum()
        )
        assertEquals(
            JsonNumber("18446744073709551614"),
            listOf(JsonNumber("9223372036854775807"), JsonNumber("9223372036854775807")).sum()
        )

        // 3. Scale-alignment multiplication overflow (1e17 * 100 > Long.MAX_VALUE) -> spill
        val alignedSpill = listOf(JsonNumber("100000000000000000"), JsonNumber("0.01")).sum()
        assertEquals(JsonNumber("100000000000000000.01"), alignedSpill)
        val alignedSpillRev = listOf(JsonNumber("0.01"), JsonNumber("100000000000000000")).sum()
        assertEquals(JsonNumber("100000000000000000.01"), alignedSpillRev)

        // 4. Scale == 18 (fast path) vs scale == 19 (spill)
        assertEquals(
            JsonNumber("0.000000000000000002"),
            listOf(JsonNumber("0.000000000000000001"), JsonNumber("0.000000000000000001")).sum()
        )
        assertEquals(
            JsonNumber("0.0000000000000000010"),
            listOf(JsonNumber("0.0000000000000000001"), JsonNumber("0.0000000000000000009")).sum()
        )

        // 5. Exact cancellation resets scale to 0 (matches pairwise JsonNumber.plus)
        assertEquals(JsonNumber("0"), listOf(JsonNumber("1.50"), JsonNumber("-1.50")).sum())
        assertEquals(JsonNumber("0.2"), listOf(JsonNumber("1.50"), JsonNumber("-1.50"), JsonNumber("0.2")).sum())

        // 6. Exponent scaling including ±1e-7 Double rows in sumExact (exercises Wasm sanitizeFloatString)
        val expSum = listOf(JsonNumber("1e18"), JsonNumber("1e18")).sum()
        assertTrue(expSum.numericallyEquals(JsonNumber("2000000000000000000")))

        val tinyDoubleRows: List<JMap> = listOf(
            mapOf("v" to 1e-7),
            mapOf("v" to 2e-7),
            mapOf("v" to -1e-7)
        )
        assertTrue(
            tinyDoubleRows.sumExact("v").numericallyEquals(JsonNumber("2e-7")),
            "sumExact with ±1e-7 Doubles failed: ${tinyDoubleRows.sumExact("v")}"
        )

        // 7. Mixed Kotlin numeric & non-numeric types in sumExact
        val mixedRows: List<JMap> = listOf(
            mapOf("v" to 1.toByte()),
            mapOf("v" to 2.toShort()),
            mapOf("v" to 3),
            mapOf("v" to 4L),
            mapOf("v" to 0.5),
            mapOf("v" to -0.0),
            mapOf("v" to 0.25f),
            mapOf("v" to JsonNumber("0.25")),
            mapOf("v" to Double.NaN),
            mapOf("v" to Double.POSITIVE_INFINITY),
            mapOf("v" to Float.NEGATIVE_INFINITY),
            mapOf("v" to null),
            mapOf("v" to "999")
        )
        assertTrue(
            mixedRows.sumExact("v").numericallyEquals(JsonNumber("11")),
            "mixed sumExact failed: ${mixedRows.sumExact("v")}"
        )
    }
}

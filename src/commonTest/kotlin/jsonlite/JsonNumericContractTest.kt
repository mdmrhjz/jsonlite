package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Cross-target numeric torture suite for JVM, Native, JS, and WasmJS:
 * - Full power-of-10 sweeps for `Double` (`±1e-323..±1e308`) and `Float` (`±1e-45..±1e38`)
 * - IEEE 754 subnormals, `2^53 ± 1`, `Int`/`Long` min/max cliffs, and all zero forms
 * - Clinger bit-exact fast-double boundaries across both `JsonParser` (`String`) and `Utf8JsonParser` (`ByteArray`)
 * - `ExactDecimalAccumulator` fast-path vs. spill transitions, scale cancellation, and Wasm `±1e±k` handling
 * - `JsonParser` vs. `Utf8JsonParser` diagnostic parity on invalid escapes and numbers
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
class JsonNumericContractTest {

    private val exact = JsonParseOptions(numberMode = NumberMode.EXACT)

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
            assertEquals(expected, Json.parseAny(hugeInt, exact))
            assertEquals(expected, Json.parseAny(hugeInt.encodeToByteArray(), exact))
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
            // Exponent exceeding expVal > 1000 guard with zero mantissa
            "0.0e1005",
            "-0.0e1005",
            "0.0e-1005"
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
            assertEquals(expectedExact, Json.parseAny(tok, exact), "EXACT String mismatch for '$tok'")
            assertEquals(expectedExact, Json.parseAny(bytes, exact), "EXACT ByteArray mismatch for '$tok'")
            assertEquals(expectedExact, Json.parseAny(padded, 3, bytes.size, exact), "EXACT slice mismatch for '$tok'")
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
}

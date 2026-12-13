package jsonlite

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Cross-platform RFC 8259 / RFC 3629 conformance suite powered by Nicolas Seriot's `JSONTestSuite`
 * (`conformance/jsontestsuite/`).
 *
 * Executes identically on JVM, Native (`mingwX64`, `linuxX64`, `macosArm64`, `ios*`), JS, and
 * WasmJS without filesystem access, covering both `Utf8JsonParser` (`ByteArray` + slices) and
 * `JsonParser` (`String`), `NumberMode.STANDARD`/`EXACT`, `strictSurrogates`, `allowDuplicateKeys`,
 * and serializer round-trip parity.
 */
class JsonTestSuiteConformanceTest {

    private val exactOptions = JsonParseOptions(numberMode = NumberMode.EXACT)
    private val lenientSurrogates = JsonParseOptions(strictSurrogates = false)
    private val noDuplicateKeys = JsonParseOptions(allowDuplicateKeys = false)

    @Test
    fun yMustAcceptAllValidDocuments() {
        val yFiles = GeneratedJsonTestSuiteFixtures.testParsing.filter { it.name.startsWith("y_") }
        assertTrue(yFiles.size >= 90, "Expected >= 90 y_* fixtures, found ${yFiles.size}")

        val failures = mutableListOf<String>()
        for (fixture in yFiles) {
            val bytes = fixture.bytes()
            val text = decodeStrictUtf8OrNull(bytes)
            if (text == null) {
                failures += "${fixture.name}: y_* fixture is not valid UTF-8"
                continue
            }

            try {
                // 1. Cross-engine parity in STANDARD and EXACT modes (String, ByteArray, padded slice)
                val std = parseWithParity(bytes, text, JsonParseOptions())
                val exact = parseWithParity(bytes, text, exactOptions)

                // 2. Serializer parity (String == ByteArray == 4 KB sink) and round-trip stability
                verifyRoundTrip(exact, exactOptions)
                verifyRoundTrip(std, JsonParseOptions())

                // 3. Duplicate-key fixtures reject cleanly when allowDuplicateKeys = false
                if (fixture.name.contains("duplicated_key")) {
                    assertFailsWith<JsonParseException> { Json.parseAny(bytes, noDuplicateKeys) }
                    assertFailsWith<JsonParseException> { Json.parseAny(text, noDuplicateKeys) }
                }
            } catch (t: Throwable) {
                failures += "${fixture.name}: ${t::class.simpleName}: ${t.message}"
            }
        }

        println("JSONTestSuite y_*: ${yFiles.size - failures.size}/${yFiles.size} passed (ByteArray + String + round-trip)")
        if (failures.isNotEmpty()) fail("y_* failures:\n${failures.joinToString("\n")}")
    }

    @Test
    fun nMustRejectAllInvalidDocuments() {
        val nFiles = GeneratedJsonTestSuiteFixtures.testParsing.filter { it.name.startsWith("n_") }
        assertTrue(nFiles.size >= 180, "Expected >= 180 n_* fixtures, found ${nFiles.size}")

        val failures = mutableListOf<String>()
        var stringTestedCount = 0

        for (fixture in nFiles) {
            val bytes = fixture.bytes()
            val padded = padSlice(bytes)

            try {
                val ex = assertFailsWith<JsonParseException> { Json.parseAny(bytes) }
                assertTrue(ex.position in 0..bytes.size, "byte offset ${ex.position} out of 0..${bytes.size}")

                val sliceEx = assertFailsWith<JsonParseException> { Json.parseAny(padded, SLICE_PAD, bytes.size) }
                assertEquals(ex.position, sliceEx.position, "slice offset mismatch")

                assertNull(Json.parseObjectOrNull(bytes))
                assertNull(Json.parseArrayOrNull(bytes))
            } catch (t: Throwable) {
                failures += "[bytes] ${fixture.name}: ${t::class.simpleName}: ${t.message}"
            }

            val text = decodeStrictUtf8OrNull(bytes)
            if (text != null) {
                stringTestedCount++
                try {
                    val strEx = assertFailsWith<JsonParseException> { Json.parseAny(text) }
                    assertTrue(strEx.position in 0..text.length, "char offset ${strEx.position} out of 0..${text.length}")
                    assertNull(Json.parseObjectOrNull(text))
                    assertNull(Json.parseArrayOrNull(text))
                } catch (t: Throwable) {
                    failures += "[string] ${fixture.name}: ${t::class.simpleName}: ${t.message}"
                }
            }
        }

        assertTrue(
            stringTestedCount >= 150,
            "Expected >= 150 UTF-8-valid n_* fixtures to exercise String parser, got $stringTestedCount"
        )
        println("JSONTestSuite n_*: ${nFiles.size - failures.size}/${nFiles.size} rejected cleanly (String tested: $stringTestedCount)")
        if (failures.isNotEmpty()) fail("n_* failures:\n${failures.joinToString("\n")}")
    }

    @Test
    fun iImplementationDefinedCasesMatchContracts() {
        val iFiles = GeneratedJsonTestSuiteFixtures.testParsing.filter { it.name.startsWith("i_") }
        assertTrue(iFiles.size >= 30, "Expected >= 30 i_* fixtures, found ${iFiles.size}")

        val failures = mutableListOf<String>()
        var accepted = 0
        var rejected = 0

        for (fixture in iFiles) {
            val name = fixture.name
            val bytes = fixture.bytes()
            val text = decodeStrictUtf8OrNull(bytes)

            try {
                when {
                    // Huge numbers, 500 nested arrays (<= 512 default maxDepth), and UTF-8 BOM empty object
                    name.startsWith("i_number_") ||
                        name == "i_structure_500_nested_arrays.json" ||
                        name == "i_structure_UTF-8_BOM_empty_object.json" -> {
                        val value = parseWithParity(bytes, text!!, JsonParseOptions())
                        verifyRoundTrip(value, JsonParseOptions())
                        accepted++
                    }

                    // Malformed UTF-8, UTF-16, overlong, or out-of-range byte sequences
                    text == null || name.contains("utf16", ignoreCase = true) || name.contains("UTF-16", ignoreCase = true) -> {
                        val ex = assertFailsWith<JsonParseException> { Json.parseAny(bytes) }
                        assertTrue(ex.position in 0..bytes.size)
                        assertFailsWith<JsonParseException> { Json.parseAny(padSlice(bytes), SLICE_PAD, bytes.size) }
                        rejected++
                    }

                    // Lone UTF-16 surrogates: reject under default strictSurrogates=true, accept when false
                    name.contains("surrogate", ignoreCase = true) -> {
                        assertFailsWith<JsonParseException> { Json.parseAny(bytes) }
                        assertFailsWith<JsonParseException> { Json.parseAny(text) }
                        parseWithParity(bytes, text, lenientSurrogates)
                        rejected++
                    }

                    else -> fail("Unclassified i_* fixture: $name")
                }
            } catch (t: Throwable) {
                failures += "$name: ${t::class.simpleName}: ${t.message}"
            }
        }

        println("JSONTestSuite i_*: $accepted accepted, $rejected rejected (${iFiles.size} total, 0 crashes)")
        if (failures.isNotEmpty()) fail("i_* failures:\n${failures.joinToString("\n")}")
    }

    @Test
    fun transformSuiteMatchesContracts() {
        val transformFiles = GeneratedJsonTestSuiteFixtures.testTransform
        assertTrue(transformFiles.size >= 15, "Expected >= 15 test_transform fixtures, found ${transformFiles.size}")

        for (fixture in transformFiles) {
            val name = fixture.name
            val bytes = fixture.bytes()
            val text = decodeStrictUtf8OrNull(bytes)

            when {
                name.startsWith("number_") -> {
                    val s = text ?: fail("$name should be valid UTF-8")
                    val exact = parseWithParity(bytes, s, exactOptions)
                    parseWithParity(bytes, s, JsonParseOptions())
                    verifyRoundTrip(exact, exactOptions)
                }

                name == "object_key_nfc_nfd.json" || name == "object_key_nfd_nfc.json" -> {
                    val objStr = Json.parseObject(text!!, noDuplicateKeys)
                    val objBytes = Json.parseObject(bytes, noDuplicateKeys)
                    assertEquals(2, objStr.size, "$name must not collapse NFC/NFD keys")
                    assertEquals(objStr, objBytes)
                }

                name.startsWith("object_same_key_") -> {
                    val objStr = Json.parseObject(text!!)
                    val objBytes = Json.parseObject(bytes)
                    assertEquals(1, objStr.size)
                    assertEquals(objStr, objBytes)
                    assertFailsWith<JsonParseException> { Json.parseObject(text, noDuplicateKeys) }
                    assertFailsWith<JsonParseException> { Json.parseObject(bytes, noDuplicateKeys) }
                }

                name == "string_with_escaped_NULL.json" -> {
                    val value = parseWithParity(bytes, text!!, JsonParseOptions())
                    verifyRoundTrip(value, JsonParseOptions())
                }

                text == null -> {
                    assertFailsWith<JsonParseException> { Json.parseAny(bytes) }
                }

                name.contains("escaped_invalid_codepoint") -> {
                    assertFailsWith<JsonParseException> { Json.parseAny(bytes) }
                    assertFailsWith<JsonParseException> { Json.parseAny(text) }
                    parseWithParity(bytes, text, lenientSurrogates)
                }

                else -> fail("Unclassified test_transform fixture: $name")
            }
        }

        println("JSONTestSuite test_transform: ${transformFiles.size}/${transformFiles.size} passed")
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun parseWithParity(bytes: ByteArray, text: String, options: JsonParseOptions): Any? {
        val fromStr = Json.parseAny(text, options)
        val fromBytes = Json.parseAny(bytes, options)
        val fromSlice = Json.parseAny(padSlice(bytes), SLICE_PAD, bytes.size, options)
        assertTrue(Json.equals(fromStr, fromBytes), "String vs ByteArray mismatch")
        assertTrue(Json.equals(fromStr, fromSlice), "String vs slice mismatch")
        return fromBytes
    }

    private fun verifyRoundTrip(value: Any?, options: JsonParseOptions) {
        val asStr = Json.stringify(value)
        val asBytes = Json.stringifyToBytes(value)
        val asSink = streamToBytes(value)
        assertContentEquals(asStr.encodeToByteArray(), asBytes, "stringify vs stringifyToBytes mismatch")
        assertContentEquals(asBytes, asSink, "stringifyToBytes vs writeBytesTo sink mismatch")
        assertTrue(Json.equals(value, Json.parseAny(asBytes, options)), "round-trip drift")
    }

    private fun decodeStrictUtf8OrNull(bytes: ByteArray): String? =
        try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }

    private fun padSlice(bytes: ByteArray): ByteArray =
        ByteArray(SLICE_PAD + bytes.size + SLICE_PAD) { 0xFF.toByte() }.also {
            bytes.copyInto(it, destinationOffset = SLICE_PAD)
        }

    private fun streamToBytes(value: Any?): ByteArray {
        val chunks = mutableListOf<ByteArray>()
        Json.writeBytesTo(value) { buf, off, len ->
            assertTrue(off == 0 && len in 1..4096 && off + len <= buf.size)
            chunks += buf.copyOfRange(off, off + len)
        }
        val out = ByteArray(chunks.sumOf { it.size })
        var pos = 0
        for (c in chunks) {
            c.copyInto(out, destinationOffset = pos)
            pos += c.size
        }
        return out
    }

    private companion object {
        private const val SLICE_PAD = 5
    }
}

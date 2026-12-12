package jsonlite

import java.io.File
import java.nio.charset.CharacterCodingException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * RFC 8259 / RFC 3629 conformance suite powered by Nicolas Seriot's `JSONTestSuite`
 * (`conformance/src/test/resources/jsontestsuite/`).
 *
 * Exercises only the public `jsonlite` API across:
 * - `JsonParser` (`String`) and `Utf8JsonParser` (`ByteArray` + non-zero-offset slices)
 * - `NumberMode.STANDARD` and `NumberMode.EXACT`
 * - `strictSurrogates = true` (default) vs `false`
 * - `allowDuplicateKeys = true` (default) vs `false`
 * - `JsonSerializer` (`String`) vs `Utf8JsonSerializer` (`ByteArray` + 4 KB streaming sink) parity
 */
class JsonTestSuiteConformanceTest {

    private fun suiteDir(subDir: String): File {
        val url = javaClass.classLoader.getResource("jsontestsuite/$subDir")
            ?: fail(
                "Missing JSONTestSuite fixtures at conformance/src/test/resources/jsontestsuite/$subDir. " +
                    "Copy test_parsing, test_transform, and LICENSE from https://github.com/nst/JSONTestSuite."
            )
        val dir = File(url.toURI())
        assertTrue(dir.isDirectory, "Expected directory: $dir")
        return dir
    }

    private fun listJsonFiles(subDir: String, prefix: String? = null): List<File> =
        suiteDir(subDir)
            .listFiles { f -> f.isFile && f.name.endsWith(".json") && (prefix == null || f.name.startsWith(prefix)) }
            ?.sortedBy { it.name }
            ?: emptyList()

    private fun decodeStrictUtf8OrNull(bytes: ByteArray): String? =
        try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }

    /** Wraps [bytes] inside a pooled buffer padded with invalid UTF-8 (`0xFF`) to verify slice isolation. */
    private fun padSlice(bytes: ByteArray, padLeft: Int = 5, padRight: Int = 5): ByteArray {
        val out = ByteArray(padLeft + bytes.size + padRight) { 0xFF.toByte() }
        bytes.copyInto(out, destinationOffset = padLeft)
        return out
    }

    private fun streamToBytes(value: Any?, sortKeys: Boolean = false): ByteArray {
        val chunks = ArrayList<ByteArray>()
        Json.writeBytesTo(value, sortKeys = sortKeys) { b, o, l ->
            assertTrue(o == 0 && l in 1..4096 && o + l <= b.size)
            chunks.add(b.copyOfRange(o, o + l))
        }
        val total = chunks.sumOf { it.size }
        val result = ByteArray(total)
        var pos = 0
        for (c in chunks) {
            c.copyInto(result, destinationOffset = pos)
            pos += c.size
        }
        return result
    }

    @Test
    fun yMustAcceptAllValidDocumentsWithCrossEngineAndSerializerParity() {
        val yFiles = listJsonFiles("test_parsing", "y_")
        assertTrue(yFiles.size >= 90, "Expected >= 90 y_* JSONTestSuite files, found ${yFiles.size}")

        val failures = ArrayList<String>()
        val exactOptions = JsonParseOptions(numberMode = NumberMode.EXACT)
        val noDupOptions = JsonParseOptions(allowDuplicateKeys = false)

        for (file in yFiles) {
            val bytes = file.readBytes()
            val text = decodeStrictUtf8OrNull(bytes)
            if (text == null) {
                failures += "${file.name}: y_* fixture was not valid UTF-8"
                continue
            }
            val padded = padSlice(bytes)

            try {
                // 1. STANDARD mode: String, ByteArray, and slice must all succeed and match via Json.equals
                val stdStr = Json.parseAny(text)
                val stdBytes = Json.parseAny(bytes)
                val stdSlice = Json.parseAny(padded, 5, bytes.size)
                assertTrue(Json.equals(stdStr, stdBytes), "STANDARD String vs ByteArray mismatch")
                assertTrue(Json.equals(stdStr, stdSlice), "STANDARD String vs slice mismatch")

                // 2. EXACT mode: String, ByteArray, and slice must all succeed and match via Json.equals
                val exactStr = Json.parseAny(text, exactOptions)
                val exactBytes = Json.parseAny(bytes, exactOptions)
                val exactSlice = Json.parseAny(padded, 5, bytes.size, exactOptions)
                assertTrue(Json.equals(exactStr, exactBytes), "EXACT String vs ByteArray mismatch")
                assertTrue(Json.equals(exactStr, exactSlice), "EXACT String vs slice mismatch")

                // 3. Serializer parity & idempotent round-trip (String, ByteArray, 4 KB sink)
                val outStr = Json.stringify(exactStr)
                val outBytes = Json.stringifyToBytes(exactBytes)
                val outSink = streamToBytes(exactBytes)
                assertContentEquals(outStr.encodeToByteArray(), outBytes, "stringify vs stringifyToBytes mismatch")
                assertContentEquals(outBytes, outSink, "stringifyToBytes vs writeBytesTo sink mismatch")
                assertTrue(Json.equals(exactStr, Json.parseAny(outBytes, exactOptions)), "EXACT round-trip drift")
                assertTrue(Json.equals(stdStr, Json.parseAny(Json.stringifyToBytes(stdBytes))), "STANDARD round-trip drift")

                // 4. Duplicate-key y_* fixtures must reject cleanly when allowDuplicateKeys = false
                if (file.name.contains("duplicated_key")) {
                    assertFailsWith<JsonParseException>("String allowDuplicateKeys=false should reject ${file.name}") {
                        Json.parseAny(text, noDupOptions)
                    }
                    assertFailsWith<JsonParseException>("ByteArray allowDuplicateKeys=false should reject ${file.name}") {
                        Json.parseAny(bytes, noDupOptions)
                    }
                }
            } catch (t: Throwable) {
                failures += "${file.name}: ${t::class.simpleName}: ${t.message}"
            }
        }

        if (failures.isNotEmpty()) {
            fail("JSONTestSuite y_* failures (${failures.size}/${yFiles.size}):\n" + failures.joinToString("\n"))
        }
    }

    @Test
    fun nMustRejectAllInvalidDocumentsWithJsonParseExceptionOnly() {
        val nFiles = listJsonFiles("test_parsing", "n_")
        assertTrue(nFiles.size >= 180, "Expected >= 180 n_* JSONTestSuite files, found ${nFiles.size}")

        val failures = ArrayList<String>()

        for (file in nFiles) {
            val bytes = file.readBytes()
            val padded = padSlice(bytes)

            // 1. ByteArray & slice MUST reject every single n_* file with JsonParseException (never Error/NPE/SOE)
            try {
                val ex = assertFailsWith<JsonParseException> { Json.parseAny(bytes) }
                assertTrue(ex.position in 0..bytes.size, "byte position ${ex.position} out of 0..${bytes.size}")

                val sliceEx = assertFailsWith<JsonParseException> { Json.parseAny(padded, 5, bytes.size) }
                assertEquals(ex.position, sliceEx.position, "slice position mismatch")

                assertNull(Json.parseObjectOrNull(bytes))
                assertNull(Json.parseArrayOrNull(bytes))
            } catch (t: Throwable) {
                failures += "[bytes] ${file.name}: ${t::class.simpleName}: ${t.message}"
            }

            // 2. String parser MUST reject every n_* file whose raw bytes are valid UTF-8
            val validUtf8Text = decodeStrictUtf8OrNull(bytes)
            if (validUtf8Text != null) {
                try {
                    val strEx = assertFailsWith<JsonParseException> { Json.parseAny(validUtf8Text) }
                    assertTrue(
                        strEx.position in 0..validUtf8Text.length,
                        "char position ${strEx.position} out of 0..${validUtf8Text.length}"
                    )
                    assertNull(Json.parseObjectOrNull(validUtf8Text))
                    assertNull(Json.parseArrayOrNull(validUtf8Text))
                } catch (t: Throwable) {
                    failures += "[string] ${file.name}: ${t::class.simpleName}: ${t.message}"
                }
            }
        }

        if (failures.isNotEmpty()) {
            fail("JSONTestSuite n_* failures (${failures.size}/${nFiles.size}):\n" + failures.joinToString("\n"))
        }
    }

    @Test
    fun iImplementationDefinedCasesMatchDocumentedJsonliteContracts() {
        val iFiles = listJsonFiles("test_parsing", "i_")
        assertTrue(iFiles.size >= 30, "Expected >= 30 i_* JSONTestSuite files, found ${iFiles.size}")

        val failures = ArrayList<String>()
        val lenientSurrogates = JsonParseOptions(strictSurrogates = false)

        for (file in iFiles) {
            val name = file.name
            val bytes = file.readBytes()
            val padded = padSlice(bytes)
            val validUtf8Text = decodeStrictUtf8OrNull(bytes)

            try {
                when {
                    // 1. Huge exponents, underflows, and >64-bit integers MUST succeed losslessly
                    name.startsWith("i_number_") -> {
                        val bVal = Json.parseAny(bytes)
                        val sVal = Json.parseAny(validUtf8Text!!)
                        val sliceVal = Json.parseAny(padded, 5, bytes.size)
                        assertTrue(Json.equals(sVal, bVal), "i_number String vs ByteArray mismatch")
                        assertTrue(Json.equals(sVal, sliceVal), "i_number String vs slice mismatch")
                        assertContentEquals(
                            Json.stringify(sVal).encodeToByteArray(),
                            Json.stringifyToBytes(bVal)
                        )
                    }

                    // 2. 500 nested arrays (<= 512 default maxDepth) & UTF-8 BOM empty object MUST succeed
                    name == "i_structure_500_nested_arrays.json" ||
                        name == "i_structure_UTF-8_BOM_empty_object.json" -> {
                        val bVal = Json.parseAny(bytes)
                        val sVal = Json.parseAny(validUtf8Text!!)
                        assertTrue(Json.equals(sVal, bVal), "i_structure String vs ByteArray mismatch")
                        assertContentEquals(
                            Json.stringify(sVal).encodeToByteArray(),
                            Json.stringifyToBytes(bVal)
                        )
                    }

                    // 3. Malformed UTF-8 / UTF-16 / overlong / non-Unicode byte sequences MUST be rejected strictly
                    validUtf8Text == null ||
                        name.contains("utf16", ignoreCase = true) ||
                        name.contains("UTF-16", ignoreCase = true) -> {
                        val ex = assertFailsWith<JsonParseException> { Json.parseAny(bytes) }
                        assertTrue(ex.position in 0..bytes.size)
                        assertFailsWith<JsonParseException> { Json.parseAny(padded, 5, bytes.size) }
                    }

                    // 4. Valid UTF-8 containing lone UTF-16 surrogate escapes:
                    //    MUST reject under default strictSurrogates = true and MUST succeed under strictSurrogates = false
                    name.contains("surrogate", ignoreCase = true) -> {
                        assertFailsWith<JsonParseException>("strict ByteArray should reject $name") {
                            Json.parseAny(bytes)
                        }
                        assertFailsWith<JsonParseException>("strict String should reject $name") {
                            Json.parseAny(validUtf8Text)
                        }
                        val bLenient = Json.parseAny(bytes, lenientSurrogates)
                        val sLenient = Json.parseAny(validUtf8Text, lenientSurrogates)
                        assertTrue(Json.equals(sLenient, bLenient), "lenient surrogate String vs ByteArray mismatch")
                    }

                    else -> fail("Unclassified JSONTestSuite i_* fixture: $name (update explicit contract mapping)")
                }
            } catch (t: Throwable) {
                failures += "$name: ${t::class.simpleName}: ${t.message}"
            }
        }

        if (failures.isNotEmpty()) {
            fail("JSONTestSuite i_* failures (${failures.size}/${iFiles.size}):\n" + failures.joinToString("\n"))
        }
    }

    @Test
    fun transformSuiteVerifiesExactNumbersDuplicateKeysUnicodeNormalizationAndSurrogates() {
        val transformFiles = listJsonFiles("test_transform")
        assertTrue(transformFiles.size >= 15, "Expected >= 15 test_transform files, found ${transformFiles.size}")

        val exactOptions = JsonParseOptions(numberMode = NumberMode.EXACT)
        val noDupOptions = JsonParseOptions(allowDuplicateKeys = false)
        val lenientSurrogates = JsonParseOptions(strictSurrogates = false)

        for (file in transformFiles) {
            val name = file.name
            val bytes = file.readBytes()
            val text = decodeStrictUtf8OrNull(bytes)

            when {
                // Exact numeric precision vectors (e.g., 1.000000000000000005, 1e-999, -9223372036854775808/-9)
                name.startsWith("number_") -> {
                    val s = text ?: fail("$name should be valid UTF-8")
                    val exactStr = Json.parseAny(s, exactOptions)
                    val exactBytes = Json.parseAny(bytes, exactOptions)
                    assertTrue(Json.equals(exactStr, exactBytes), "EXACT mismatch on $name")
                    val stdStr = Json.parseAny(s)
                    val stdBytes = Json.parseAny(bytes)
                    assertTrue(Json.equals(stdStr, stdBytes), "STANDARD mismatch on $name")
                    assertContentEquals(
                        Json.stringify(exactStr).encodeToByteArray(),
                        Json.stringifyToBytes(exactBytes)
                    )
                }

                // NFC vs NFD keys must NOT be destructively normalized into the same key
                name == "object_key_nfc_nfd.json" || name == "object_key_nfd_nfc.json" -> {
                    val objStr = Json.parseObject(text!!, noDupOptions)
                    val objBytes = Json.parseObject(bytes, noDupOptions)
                    assertEquals(2, objStr.size, "$name must preserve both NFC and NFD keys")
                    assertEquals(objStr, objBytes)
                }

                // Duplicate keys: default last-wins succeeds, strict allowDuplicateKeys = false rejects
                name.startsWith("object_same_key_") -> {
                    val objStr = Json.parseObject(text!!)
                    val objBytes = Json.parseObject(bytes)
                    assertEquals(1, objStr.size, "$name default last-wins should have size 1")
                    assertEquals(objStr, objBytes)
                    assertFailsWith<JsonParseException>("String allowDuplicateKeys=false should reject $name") {
                        Json.parseObject(text, noDupOptions)
                    }
                    assertFailsWith<JsonParseException>("ByteArray allowDuplicateKeys=false should reject $name") {
                        Json.parseObject(bytes, noDupOptions)
                    }
                }

                // Escaped NUL character inside string
                name == "string_with_escaped_NULL.json" -> {
                    val sVal = Json.parseAny(text!!)
                    val bVal = Json.parseAny(bytes)
                    assertEquals(sVal, bVal)
                    assertContentEquals(
                        Json.stringify(sVal).encodeToByteArray(),
                        Json.stringifyToBytes(bVal)
                    )
                }

                // Raw invalid UTF-8 bytes in string
                text == null -> {
                    assertFailsWith<JsonParseException>("ByteArray should reject malformed UTF-8 in $name") {
                        Json.parseAny(bytes)
                    }
                }

                // Valid UTF-8 with escaped invalid surrogate codepoints
                name.contains("escaped_invalid_codepoint") -> {
                    assertFailsWith<JsonParseException>("strict ByteArray should reject $name") {
                        Json.parseAny(bytes)
                    }
                    assertFailsWith<JsonParseException>("strict String should reject $name") {
                        Json.parseAny(text)
                    }
                    val bLenient = Json.parseAny(bytes, lenientSurrogates)
                    val sLenient = Json.parseAny(text, lenientSurrogates)
                    assertEquals(sLenient, bLenient)
                }

                else -> fail("Unclassified test_transform fixture: $name")
            }
        }
    }
}

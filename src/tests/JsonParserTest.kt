package tests

import jsonlite.JsonParseException
import jsonlite.parseJsonAny
import jsonlite.parseJsonObject

/**
 * Sample runnable tests for `JsonParser.kt`:
 * - Object and root-value parsing (`parseJsonObject`, `parseJsonAny`)
 * - Strings, escape sequences, and Unicode (`\uXXXX`)
 * - Integer, Long, Double, and scientific notation numbers
 * - RFC 8259 validation errors and nesting depth limits
 */
fun main() = runJsonParserTests()

fun runJsonParserTests() {
    println("=== JsonParser Tests ===")

    // 1. Parse a complete nested JSON object
    val raw = """
        {
          "app": "JsonLite",
          "version": 2,
          "bigId": 9000000000,
          "ratio": 1.25e-2,
          "active": true,
          "note": null,
          "escaped": "line1\n\t\"quoted\" \u2713",
          "tags": ["kotlin", "json", "lightweight"]
        }
    """.trimIndent()

    val obj = parseJsonObject(raw)
    println("Parsed object  : $obj")
    println("Escaped string : ${obj["escaped"]}")
    check(obj["app"] == "JsonLite")
    check(obj["version"] == 2)
    check(obj["bigId"] == 9000000000L)
    check(obj["ratio"] == 0.0125)
    check(obj["active"] == true)
    check(obj.containsKey("note") && obj["note"] == null)
    check(obj["escaped"] == "line1\n\t\"quoted\" \u2713")

    // 2. Parse non-object top-level values via parseJsonAny
    val rootArray = parseJsonAny("""[1, "two", false, null]""")
    val rootNumber = parseJsonAny("  -42.5  ")
    val rootNull = parseJsonAny("null")
    println("Root array     : $rootArray")
    println("Root number    : $rootNumber")
    println("Root null      : $rootNull")
    check(rootArray == listOf(1, "two", false, null))
    check(rootNumber == -42.5)
    check(rootNull == null)

    // 3. Reject non-object root in parseJsonObject
    val nonObjError = expectParseError { parseJsonObject("[1, 2, 3]") }
    println("Non-object err : ${nonObjError.message}")

    // 4. Reject invalid RFC 8259 inputs
    val invalidSamples = listOf(
        "leading zero" to """{"n": 012}""",
        "trailing dot" to """{"n": 1.}""",
        "bad exponent" to """{"n": 1e+}""",
        "control char" to "{\"s\": \"hello\nworld\"}",
        "bad unicode" to """{"s": "\u+041"}""",
        "trailing junk" to """{"a": 1} extra"""
    )

    for ((label, badJson) in invalidSamples) {
        val err = expectParseError { parseJsonAny(badJson) }
        println("Rejected [$label] -> pos=${err.position}, msg=${err.message}")
    }

    // 5. Enforce maxDepth limit on deeply nested arrays
    val deepJson = "[[[1]]]"
    val depthErr = expectParseError { parseJsonAny(deepJson, maxDepth = 2) }
    println("Depth limit err: ${depthErr.message}")

    println("[PASS] JsonParser tests completed\n")
}

private fun expectParseError(block: () -> Unit): JsonParseException {
    try {
        block()
    } catch (e: JsonParseException) {
        return e
    }
    error("Expected JsonParseException, but parsing succeeded")
}

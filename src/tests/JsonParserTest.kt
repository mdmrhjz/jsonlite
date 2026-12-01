package tests

import jsonlite.JsonParseException
import jsonlite.JsonParseOptions
import jsonlite.NumberMode
import jsonlite.bigDecimal
import jsonlite.bigInt
import jsonlite.parseJsonAny
import jsonlite.parseJsonObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Sample runnable tests for `JsonParser.kt`:
 * - Standard parsing, strings, escapes, and valid UTF-16 surrogate pairs (emojis)
 * - Unpaired surrogate rejection (strict mode) and replacement (`\uFFFD`, lenient mode)
 * - Huge integer `BigInteger` preservation and `NumberMode.EXACT` (`BigDecimal`)
 * - RFC 8259 validation errors and `maxDepth` limits
 */
fun main() = runJsonParserTests()

fun runJsonParserTests() {
    println("=== JsonParser Tests ===")

    // 1. Complete object with valid emoji surrogate pair (U+1F600 = \uD83D\uDE00)
    val raw = """
        {
          "app": "JsonLite",
          "version": 2,
          "bigId": 9000000000,
          "hugeInt": 999999999999999999999999999999,
          "price": 19.95,
          "emoji": "\uD83D\uDE00",
          "note": null
        }
    """.trimIndent()

    val stdObj = parseJsonObject(raw)
    println("Standard parse : $stdObj")
    check(stdObj["version"] == 2)
    check(stdObj["bigId"] == 9000000000L)
    check(stdObj["hugeInt"] == BigInteger("999999999999999999999999999999"))
    check(stdObj["price"] == 19.95)
    check(stdObj["emoji"] == "\uD83D\uDE00")

    // 2. Exact number precision mode (BigDecimal for financial data)
    val exactObj = parseJsonObject(raw, JsonParseOptions(numberMode = NumberMode.EXACT))
    println("Exact price    : ${exactObj["price"]} (${exactObj["price"]!!::class.simpleName})")
    println("Exact hugeInt  : ${exactObj.bigInt("hugeInt")}")
    check(exactObj["price"] == BigDecimal("19.95"))
    check(exactObj.bigDecimal("price") == BigDecimal("19.95"))
    check(exactObj.bigInt("hugeInt") == BigInteger("999999999999999999999999999999"))

    // 3. Strict vs lenient unpaired UTF-16 surrogate handling
    val loneHigh = """{"bad": "\uD83D"}"""
    val loneLow = """{"bad": "\uDE00"}"""
    val highFollowedByNormal = """{"bad": "\uD83D\u0041"}"""

    val highErr = expectParseError { parseJsonObject(loneHigh) }
    val lowErr = expectParseError { parseJsonObject(loneLow) }
    val pairErr = expectParseError { parseJsonObject(highFollowedByNormal) }
    println("Strict unpaired high : ${highErr.message}")
    println("Strict unpaired low  : ${lowErr.message}")
    println("Strict broken pair   : ${pairErr.message}")

    val lenient = parseJsonObject(
        highFollowedByNormal,
        JsonParseOptions(strictSurrogates = false)
    )
    println("Lenient replacement  : ${lenient["bad"]}")
    check(lenient["bad"] == "\uFFFDA")

    // 4. Reject invalid RFC 8259 inputs and enforce maxDepth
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

    val depthErr = expectParseError { parseJsonAny("[[[1]]]", maxDepth = 2) }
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

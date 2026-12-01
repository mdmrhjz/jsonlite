package tests

import jsonlite.JsonParseOptions
import jsonlite.NumberMode
import jsonlite.parseJsonObject
import jsonlite.toJsonString
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Sample runnable tests for `JsonSerializer.kt`:
 * - Compact and pretty-printed formatting (with custom indentation)
 * - Escaping special and control characters
 * - Kotlin primitive arrays, `BigInteger`, and `BigDecimal`
 * - Null-key map handling and non-finite number rejection (`NaN`/`Infinity`)
 */
fun main() = runJsonSerializerTests()

fun runJsonSerializerTests() {
    println("=== JsonSerializer Tests ===")

    // 1. Compact vs pretty serialization (including BigInteger & BigDecimal)
    val payload = linkedMapOf<String, Any?>(
        "service" to "billing",
        "amount" to BigDecimal("1499.99"),
        "traceId" to BigInteger("123456789012345678901234567890"),
        "enabled" to true,
        "meta" to linkedMapOf("region" to "us-1", "note" to null)
    )

    val compact = payload.toJsonString()
    val pretty = payload.toJsonString(pretty = true, indent = "    ")
    println("Compact JSON:\n$compact")
    println("Pretty JSON:\n$pretty")

    // 2. Exact round-trip parse verification
    val reparsed = parseJsonObject(pretty, JsonParseOptions(numberMode = NumberMode.EXACT))
    println("Exact round-trip match: ${reparsed == payload}")
    check(reparsed == payload)

    // 3. String escaping
    val trickyText = "Quote: \" | Slash: \\ | Tab:\t| Ctrl:\u0007"
    val escapedJson = trickyText.toJsonString()
    println("Escaped string JSON: $escapedJson")
    val expectedEscaped = "\"Quote: \\\" | Slash: \\\\ | Tab:\\t| Ctrl:\\u0007\""
    check(escapedJson == expectedEscaped)

    // 4. Kotlin primitive arrays and null-key map
    val arraysDoc = linkedMapOf<String, Any?>(
        "ints" to intArrayOf(10, 20, 30),
        "flags" to booleanArrayOf(true, false),
        "chars" to charArrayOf('A', 'B'),
        "onlyNullKey" to mapOf<String?, Any?>(null to "ignored")
    )
    val arraysJson = arraysDoc.toJsonString()
    println("Primitive arrays JSON: $arraysJson")
    check(arraysJson == """{"ints":[10,20,30],"flags":[true,false],"chars":["A","B"],"onlyNullKey":{}}""")

    // 5. Reject non-finite Double/Float values
    for (badNum in listOf<Any>(Double.NaN, Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
        val failed = runCatching { badNum.toJsonString() }.exceptionOrNull()
        println("Rejected non-finite [$badNum] -> ${failed?.message}")
        check(failed is IllegalArgumentException)
    }

    println("[PASS] JsonSerializer tests completed\n")
}

package tests

import jsonlite.parseJsonObject
import jsonlite.toJsonString

/**
 * Sample runnable tests for `JsonSerializer.kt`:
 * - Compact and pretty-printed formatting (with custom indentation)
 * - Escaping special and control characters
 * - Kotlin primitive arrays (`IntArray`, `BooleanArray`, `CharArray`)
 * - Null-key map handling and non-finite number rejection (`NaN`/`Infinity`)
 * - Serialize -> parse round-trip consistency
 */
fun main() = runJsonSerializerTests()

fun runJsonSerializerTests() {
    println("=== JsonSerializer Tests ===")

    // 1. Compact vs pretty serialization
    val payload = linkedMapOf<String, Any?>(
        "service" to "billing",
        "retries" to 3,
        "enabled" to true,
        "meta" to linkedMapOf("region" to "kw-1", "note" to null),
        "ports" to listOf(80, 443)
    )

    val compact = payload.toJsonString()
    val pretty = payload.toJsonString(pretty = true, indent = "    ")
    println("Compact JSON:\n$compact")
    println("Pretty JSON (4-space indent):\n$pretty")
    check(compact == """{"service":"billing","retries":3,"enabled":true,"meta":{"region":"kw-1","note":null},"ports":[80,443]}""")

    // 2. Round-trip parse verification
    val reparsed = parseJsonObject(pretty)
    println("Round-trip match: ${reparsed == payload}")
    check(reparsed == payload)

    // 3. String escaping (quotes, backslashes, tabs, newlines, control chars)
    val trickyText = "Quote: \" | Slash: \\ | Tab:\t| Ctrl:\u0007"
    val escapedJson = trickyText.toJsonString()
    println("Escaped string JSON: $escapedJson")
    val expectedEscaped = "\"Quote: \\\" | Slash: \\\\ | Tab:\\t| Ctrl:\\u0007\""
    check(escapedJson == expectedEscaped)

    // 4. Kotlin primitive arrays and empty containers
    val arraysDoc = linkedMapOf<String, Any?>(
        "ints" to intArrayOf(10, 20, 30),
        "flags" to booleanArrayOf(true, false),
        "chars" to charArrayOf('A', 'B'),
        "emptyObj" to emptyMap<String, Any?>(),
        "emptyArr" to emptyList<Any?>(),
        "onlyNullKey" to mapOf<String?, Any?>(null to "ignored")
    )
    val arraysJson = arraysDoc.toJsonString()
    println("Primitive arrays JSON: $arraysJson")
    check(arraysJson == """{"ints":[10,20,30],"flags":[true,false],"chars":["A","B"],"emptyObj":{},"emptyArr":[],"onlyNullKey":{}}""")

    // 5. Reject non-finite Double/Float values
    for (badNum in listOf<Any>(Double.NaN, Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
        val failed = runCatching { badNum.toJsonString() }.exceptionOrNull()
        println("Rejected non-finite [$badNum] -> ${failed?.message}")
        check(failed is IllegalArgumentException)
    }

    println("[PASS] JsonSerializer tests completed\n")
}

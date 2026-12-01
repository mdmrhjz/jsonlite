package tests

import jsonlite.JMMap
import jsonlite.mergeWith
import jsonlite.pick
import jsonlite.putAt
import jsonlite.removeAt
import jsonlite.toJsonString

/**
 * Sample runnable tests for `JsonMutate.kt`:
 * - `putAt`: nested map creation, list auto-padding, negative indices, 2D arrays
 * - `removeAt`: removing map keys, list items, negative indices, missing path no-ops
 * - `mergeWith`: recursive map merging without mutating the source map
 */
fun main() = runJsonMutateTests()

fun runJsonMutateTests() {
    println("=== JsonMutate Tests ===")

    // 1. Build nested objects and lists dynamically using putAt
    val doc: JMMap = LinkedHashMap()
    doc.putAt("user.profile.name", "Ada")
    doc.putAt("user.tags[0]", "dev")
    doc.putAt("user.tags[2]", "lead")       // index 1 padded with null
    doc.putAt("user.tags[-1]", "principal") // overwrites last element
    doc.putAt("matrix[1][2]", 99)

    println("After putAt:\n${doc.toJsonString(pretty = true)}")
    check(doc.pick("user.profile.name") == "Ada")
    check(doc.pick("user.tags") == listOf("dev", null, "principal"))
    check(doc.pick("matrix[1][2]") == 99)

    // 2. Remove map entries and list elements using removeAt
    doc.removeAt("user.tags[1]")        // removes the padded null
    doc.removeAt("user.profile.name")   // removes map key
    doc.removeAt("non.existent.path")   // safe no-op
    println("After removeAt: ${doc.toJsonString()}")
    check(doc.pick("user.tags") == listOf("dev", "principal"))
    check(doc.pick("user.profile.name") == null)

    // 3. Reject invalid write paths cleanly
    val badPathErr = runCatching { doc.putAt("user[abc]", 1) }.exceptionOrNull()
    println("Invalid write path error: ${badPathErr?.message}")
    check(badPathErr is IllegalArgumentException)

    // 4. Deep merge two maps using mergeWith (source stays intact)
    val defaults = linkedMapOf<String, Any?>(
        "host" to "localhost",
        "db" to linkedMapOf("port" to 5432, "pool" to 5),
        "features" to listOf("auth")
    )
    val envOverride = linkedMapOf<String, Any?>(
        "db" to linkedMapOf("pool" to 20, "ssl" to true),
        "features" to listOf("auth", "metrics")
    )

    val merged = defaults.mergeWith(envOverride)
    println("Merged config  : ${merged.toJsonString()}")
    println("Original intact: ${defaults.toJsonString()}")
    check(merged.pick("host") == "localhost")
    check(merged.pick("db.port") == 5432)
    check(merged.pick("db.pool") == 20)
    check(merged.pick("db.ssl") == true)
    check(merged.pick("features") == listOf("auth", "metrics"))
    check(defaults.pick("db.pool") == 5) // original unchanged

    println("[PASS] JsonMutate tests completed\n")
}

package tests

import jsonlite.JMMap
import jsonlite.deepCopy
import jsonlite.mergeWith
import jsonlite.pick
import jsonlite.putAt
import jsonlite.removeAt
import jsonlite.toJsonString

/**
 * Sample runnable tests for `JsonMutate.kt`:
 * - `putAt` and `removeAt` with quoted/escaped keys containing dots
 * - Strict `IndexOutOfBoundsException` on negative index underflow (no silent clamping)
 * - Deep-copy isolation in `mergeWith` and `deepCopy`
 */
fun main() = runJsonMutateTests()

fun runJsonMutateTests() {
    println("=== JsonMutate Tests ===")

    // 1. Write and remove keys containing dots and brackets
    val doc: JMMap = LinkedHashMap()
    doc.putAt("""hosts."192.168.1.1".port""", 8080)
    doc.putAt("hosts['192.168.1.1'].tags[0]", "edge")
    doc.putAt("""hosts.192\.168\.1\.1.tags[1]""", "tls")
    doc.putAt("hosts['192.168.1.1'].tags[-1]", "mtls") // valid negative index

    println("After putAt with dotted keys:\n${doc.toJsonString(pretty = true)}")
    check(doc.pick("""hosts["192.168.1.1"].port""") == 8080)
    check(doc.pick("""hosts["192.168.1.1"].tags""") == listOf("edge", "mtls"))

    // 2. Negative index underflow now throws IndexOutOfBoundsException instead of clamping to 0
    val underflowErr = runCatching {
        doc.putAt("hosts['192.168.1.1'].tags[-5]", "oops")
    }.exceptionOrNull()
    println("Negative underflow error: ${underflowErr?.javaClass?.simpleName}: ${underflowErr?.message}")
    check(underflowErr is IndexOutOfBoundsException)
    check(doc.pick("""hosts["192.168.1.1"].tags[0]""") == "edge") // index 0 untouched!

    // 3. Remove dotted key cleanly
    doc.removeAt("""hosts."192.168.1.1".port""")
    println("After removeAt dotted key: ${doc.toJsonString()}")
    check(doc.pick("""hosts["192.168.1.1"].port""") == null)

    // 4. Deep-copy isolation in mergeWith (mutating merged lists/maps does NOT leak back)
    val base = linkedMapOf<String, Any?>(
        "db" to linkedMapOf("port" to 5432, "replicas" to mutableListOf("r1")),
        "tags" to mutableListOf("core")
    )
    val override = linkedMapOf<String, Any?>(
        "db" to linkedMapOf("ssl" to true),
        "extra" to mutableListOf("x1")
    )

    val merged = base.mergeWith(override)
    merged.putAt("db.replicas[0]", "r1-mutated")
    merged.putAt("extra[0]", "x1-mutated")

    println("Merged mutated   : ${merged.toJsonString()}")
    println("Base untouched   : ${base.toJsonString()}")
    println("Override intact  : ${override.toJsonString()}")
    check(base.pick("db.replicas[0]") == "r1")
    check(override.pick("extra[0]") == "x1")

    // 5. Standalone deepCopy()
    val clone = base.deepCopy()
    clone.putAt("tags[0]", "cloned")
    check(base.pick("tags[0]") == "core")

    println("[PASS] JsonMutate tests completed\n")
}

package tests

import jsonlite.findAll
import jsonlite.int
import jsonlite.objs
import jsonlite.parseJsonAny
import jsonlite.parseJsonObject
import jsonlite.pick
import jsonlite.str

/**
 * Sample runnable tests for `JsonQuery.kt` and `JsonPath.kt`:
 * - Keys containing literal dots, brackets, or empty strings via:
 *   dot-quoted (`"a.b"`), bracket-quoted (`['a.b']`), and backslash-escaped (`a\.b`) paths
 * - Wildcard fan-out (`[*]`), slices (`[0..1]`), multi-index (`[0,2]`), and root lists
 * - Recursive key search (`findAll`)
 */
fun main() = runJsonQueryTests()

fun runJsonQueryTests() {
    println("=== JsonQuery Tests ===")

    val doc = parseJsonObject(
        """
        {
          "hosts": {
            "192.168.1.1": {"port": 8080, "tag[0]": "primary"},
            "10.0.0.1": {"port": 443}
          },
          "users": [
            {"first.name": "Ada",   "role": "admin"},
            {"first.name": "Grace", "role": "staff"},
            {"first.name": "Linus", "role": "staff"}
          ],
          "": {"secret": "empty-key-works"}
        }
        """.trimIndent()
    )

    // 1. All three syntaxes for keys containing literal dots
    val viaDotQuote = doc.int("""hosts."192.168.1.1".port""")
    val viaBracketSingle = doc.int("hosts['192.168.1.1'].port")
    val viaBracketDouble = doc.int("""hosts["192.168.1.1"].port""")
    val viaBackslash = doc.int("""hosts.192\.168\.1\.1.port""")
    val bracketInKey = doc.str("""hosts["192.168.1.1"]["tag[0]"]""")
    val emptyKey = doc.str("\"\".secret")

    println("Dot-quoted key      : $viaDotQuote")
    println("Bracket-quoted key  : $viaBracketSingle / $viaBracketDouble")
    println("Backslash-escaped   : $viaBackslash")
    println("Key with brackets   : $bracketInKey")
    println("Empty string key    : $emptyKey")

    check(viaDotQuote == 8080)
    check(viaBracketSingle == 8080)
    check(viaBracketDouble == 8080)
    check(viaBackslash == 8080)
    check(bracketInKey == "primary")
    check(emptyKey == "empty-key-works")

    // 2. Wildcard & slice fan-out into dotted keys
    val allFirstNames = doc.pick("users[*].\"first.name\"")
    val slicedNames = doc.pick("users[0..1]['first.name']")
    val multiPicked = doc.pick("""users[0,2].role""")
    val chained = doc.pick("users[1..2][0]['first.name']")

    println("Wildcard dotted key : $allFirstNames")
    println("Slice dotted key    : $slicedNames")
    println("Multi-index [0,2]   : $multiPicked")
    println("Chained [1..2][0]   : $chained")

    check(allFirstNames == listOf("Ada", "Grace", "Linus"))
    check(slicedNames == listOf("Ada", "Grace"))
    check(multiPicked == listOf("admin", "staff"))
    check(chained == "Grace")

    // 3. Root list, objs(), findAll(), and invalid paths
    val rootList = parseJsonAny("""[{"a.b": "hello"}]""")
    val rootVal = rootList.str("[0].\"a.b\"")
    println("Root list dotted    : $rootVal")
    check(rootVal == "hello")
    check(doc.objs("users").size == 3)
    check(doc.findAll("port") == listOf(8080, 443))
    check(doc.pick("hosts..port") == null)
    check(doc.pick("hosts.\"unterminated") == null)

    println("[PASS] JsonQuery tests completed\n")
}

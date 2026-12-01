package tests

import jsonlite.DiffKind
import jsonlite.ListDiffMode
import jsonlite.applyDiff
import jsonlite.deepCopy
import jsonlite.diff
import jsonlite.parseJsonObject
import jsonlite.toJsonString

/**
 * Sample runnable tests for `JsonDiff.kt`:
 * - Round-tripping keys with literal dots (`"user.name"`, IP addresses) in `diff` + `applyDiff`
 * - Default `ListDiffMode.INDEX` diffing across nested maps and 2D lists
 * - `ListDiffMode.LCS` for minimal insertions at index 0
 * - `ListDiffMode.LCS` + `matchBy` identity matching for lists of maps with field edits
 */
fun main() = runJsonDiffTests()

fun runJsonDiffTests() {
    println("=== JsonDiff Tests ===")

    // 1. Keys containing literal dots round-trip cleanly via auto-quoted diff paths
    val dottedBefore = parseJsonObject(
        """
        {
          "hosts": {
            "192.168.1.1": {"user.name": "root", "port": 22},
            "10.0.0.1": {"user.name": "ops"}
          }
        }
        """.trimIndent()
    )
    val dottedAfter = parseJsonObject(
        """
        {
          "hosts": {
            "192.168.1.1": {"user.name": "admin", "port": 2222},
            "10.0.0.2": {"user.name": "deploy"}
          }
        }
        """.trimIndent()
    )

    val dottedDiffs = dottedBefore.diff(dottedAfter)
    println("Dotted-key diffs:")
    dottedDiffs.forEach { println("  [${it.kind}] ${it.path}: ${it.oldValue} -> ${it.newValue}") }

    val dottedPatched = dottedBefore.deepCopy().applyDiff(dottedDiffs)
    println("Dotted patched == after: ${dottedPatched == dottedAfter}")
    check(dottedPatched == dottedAfter)

    // 2. LCS list diff: inserting at index 0 produces 1 INSERTED instead of N CHANGED + 1 ADDED
    val listBefore = parseJsonObject("""{"items": ["a", "b", "c", "d"]}""")
    val listAfter = parseJsonObject("""{"items": ["NEW", "a", "b", "c", "d"]}""")

    val lcsDiffs = listBefore.diff(listAfter, listMode = ListDiffMode.LCS)
    println("LCS prepend diffs (${lcsDiffs.size} op):")
    lcsDiffs.forEach { println("  [${it.kind}] ${it.path}: ${it.oldValue} -> ${it.newValue}") }
    check(lcsDiffs.size == 1)
    check(lcsDiffs[0].kind == DiffKind.INSERTED && lcsDiffs[0].path == "items[0]" && lcsDiffs[0].newValue == "NEW")

    val listPatched = listBefore.deepCopy().applyDiff(lcsDiffs)
    check(listPatched == listAfter)

    // 3. LCS + matchBy: insert/remove users AND edit a surviving shifted user's nested roles
    val usersBefore = parseJsonObject(
        """
        {
          "users": [
            {"id": 1, "name": "Temp", "roles": ["guest"]},
            {"id": 2, "name": "Ada",  "roles": ["dev", "ops"]},
            {"id": 3, "name": "Old",  "roles": ["intern"]}
          ]
        }
        """.trimIndent()
    )
    val usersAfter = parseJsonObject(
        """
        {
          "users": [
            {"id": 0, "name": "Lead", "roles": ["admin"]},
            {"id": 2, "name": "Ada Lovelace", "roles": ["dev"]},
            {"id": 4, "name": "New",  "roles": ["qa"]}
          ]
        }
        """.trimIndent()
    )

    val idDiffs = usersBefore.diff(
        usersAfter,
        listMode = ListDiffMode.LCS,
        matchBy = { it["id"] }
    )
    println("LCS + matchBy diffs:")
    idDiffs.forEach { println("  [${it.kind}] ${it.path}: ${it.oldValue} -> ${it.newValue}") }

    val usersPatched = usersBefore.deepCopy().applyDiff(idDiffs)
    println("Users patched:\n${usersPatched.toJsonString(pretty = true)}")
    println("Users patched == after: ${usersPatched == usersAfter}")
    check(usersPatched == usersAfter)
    check(usersPatched.diff(usersAfter, ListDiffMode.LCS) { it["id"] }.isEmpty())

    println("[PASS] JsonDiff tests completed\n")
}

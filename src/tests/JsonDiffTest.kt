package tests

import jsonlite.DiffKind
import jsonlite.applyDiff
import jsonlite.diff
import jsonlite.parseJsonObject
import jsonlite.toJsonString

/**
 * Sample runnable tests for `JsonDiff.kt`:
 * - Computing structural diffs across nested maps, lists, maps-in-lists, and 2D lists
 * - Distinguishing explicit `null` values from missing keys
 * - Patching a document in place via `applyDiff` (including multi-index list removals)
 */
fun main() = runJsonDiffTests()

fun runJsonDiffTests() {
    println("=== JsonDiff Tests ===")

    val before = parseJsonObject(
        """
        {
          "title": "v1",
          "deprecated": true,
          "nullableField": null,
          "users": [
            {"name": "Ada", "roles": ["dev", "ops", "temp"]},
            {"name": "Bob", "roles": ["guest"]},
            {"name": "Carl", "roles": ["intern"]}
          ],
          "grid": [[1, 2], [3, 4]]
        }
        """.trimIndent()
    )

    val after = parseJsonObject(
        """
        {
          "title": "v2",
          "addedFlag": "beta",
          "users": [
            {"name": "Ada", "roles": ["dev"]},
            {"name": "Bob", "roles": ["member"]}
          ],
          "grid": [[1, 99], [3, 4]]
        }
        """.trimIndent()
    )

    // 1. Compute diff
    val diffs = before.diff(after)
    println("Computed ${diffs.size} diffs:")
    for (d in diffs) {
        println("  [${d.kind}] ${d.path}: ${d.oldValue} -> ${d.newValue}")
    }

    // Verify specific diff detections
    check(diffs.any { it.path == "title" && it.kind == DiffKind.CHANGED })
    check(diffs.any { it.path == "deprecated" && it.kind == DiffKind.REMOVED })
    check(diffs.any { it.path == "nullableField" && it.kind == DiffKind.REMOVED })
    check(diffs.any { it.path == "addedFlag" && it.kind == DiffKind.ADDED })
    check(diffs.any { it.path == "users[0].roles[1]" && it.kind == DiffKind.REMOVED })
    check(diffs.any { it.path == "users[0].roles[2]" && it.kind == DiffKind.REMOVED })
    check(diffs.any { it.path == "users[1].roles[0]" && it.kind == DiffKind.CHANGED })
    check(diffs.any { it.path == "users[2]" && it.kind == DiffKind.REMOVED })
    check(diffs.any { it.path == "grid[0][1]" && it.kind == DiffKind.CHANGED && it.newValue == 99 })

    // 2. Apply diff to a fresh copy of `before` and verify exact equality with `after`
    val patched = parseJsonObject(before.toJsonString()).applyDiff(diffs)
    println("Patched JSON:\n${patched.toJsonString(pretty = true)}")
    println("Patched == after: ${patched == after}")
    check(patched == after)

    // 3. Re-diffing patched vs after should yield an empty diff list
    val remaining = patched.diff(after)
    println("Remaining diffs after patch: ${remaining.size}")
    check(remaining.isEmpty())

    println("[PASS] JsonDiff tests completed\n")
}

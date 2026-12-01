package tests

import jsonlite.bool
import jsonlite.dbl
import jsonlite.findAll
import jsonlite.int
import jsonlite.long
import jsonlite.objs
import jsonlite.parseJsonAny
import jsonlite.parseJsonObject
import jsonlite.pick
import jsonlite.str

/**
 * Sample runnable tests for `JsonQuery.kt` (and `JsonPath.kt` read expressions):
 * - Dot paths, single & negative list indices, 2D matrix lookups
 * - Wildcard fan-out (`[*]`), inclusive slices (`[a..b]`), multi-index (`[0,2]`)
 * - Root-level array paths (`[0].title`)
 * - Typed readers (`str`, `int`, `long`, `dbl`, `bool`, `objs`)
 * - Recursive key discovery (`findAll`)
 */
fun main() = runJsonQueryTests()

fun runJsonQueryTests() {
    println("=== JsonQuery Tests ===")

    val doc = parseJsonObject(
        """
        {
          "org": {
            "name": "Acme Corp",
            "founded": 1998,
            "revenue": 12500000000,
            "rating": 4.8,
            "public": true,
            "users": [
              {"id": 1, "name": "Ada",   "role": "admin"},
              {"id": 2, "name": "Grace", "role": "staff"},
              {"id": 3, "name": "Linus", "role": "staff"},
              {"id": 4, "name": "Ken",   "role": "guest"}
            ]
          },
          "matrix": [
            [10, 20],
            [30, 40]
          ]
        }
        """.trimIndent()
    )

    // 1. Typed scalar readers
    val orgName = doc.str("org.name")
    val founded = doc.int("org.founded")
    val revenue = doc.long("org.revenue")
    val rating = doc.dbl("org.rating")
    val isPublic = doc.bool("org.public")
    println("Typed reads -> name=$orgName, founded=$founded, revenue=$revenue, rating=$rating, public=$isPublic")
    check(orgName == "Acme Corp")
    check(founded == 1998)
    check(revenue == 12500000000L)
    check(rating == 4.8)
    check(isPublic == true)

    // 2. Single index, negative index, and 2D matrix indexing
    val firstUser = doc.str("org.users[0].name")
    val lastUser = doc.str("org.users[-1].name")
    val cell = doc.int("matrix[1][0]")
    println("Indexed reads -> first=$firstUser, last=$lastUser, matrix[1][0]=$cell")
    check(firstUser == "Ada")
    check(lastUser == "Ken")
    check(cell == 30)

    // 3. Wildcard projection, inclusive slices, and multi-index selection
    val allNames = doc.pick("org.users[*].name")
    val firstTwoNames = doc.pick("org.users[0..1].name")
    val lastTwoNames = doc.pick("org.users[-2..-1].name")
    val pickedNames = doc.pick("org.users[0,2].name")
    val chainedBracket = doc.pick("org.users[1..3][0].name")
    println("Wildcard [*]      : $allNames")
    println("Slice [0..1]      : $firstTwoNames")
    println("Slice [-2..-1]    : $lastTwoNames")
    println("Multi-index [0,2] : $pickedNames")
    println("Chained [1..3][0] : $chainedBracket")
    check(allNames == listOf("Ada", "Grace", "Linus", "Ken"))
    check(firstTwoNames == listOf("Ada", "Grace"))
    check(lastTwoNames == listOf("Linus", "Ken"))
    check(pickedNames == listOf("Ada", "Linus"))
    check(chainedBracket == "Grace")

    // 4. Typed list-of-objects reader & root-level list query
    val users = doc.objs("org.users")
    val rootList = parseJsonAny("""[{"title":"Alpha"},{"title":"Beta"}]""")
    val secondTitle = rootList.str("[1].title")
    println("objs() count      : ${users.size}")
    println("Root list [1]     : $secondTitle")
    check(users.size == 4)
    check(secondTitle == "Beta")

    // 5. Recursive findAll and safe null handling for missing/invalid paths
    val everyName = doc.findAll("name")
    val missing = doc.pick("org.users[99].name")
    val malformed = doc.pick("org..users[bad]")
    println("findAll('name')   : $everyName")
    println("Missing/malformed : missing=$missing, malformed=$malformed")
    check(everyName == listOf("Acme Corp", "Ada", "Grace", "Linus", "Ken"))
    check(missing == null)
    check(malformed == null)

    println("[PASS] JsonQuery tests completed\n")
}

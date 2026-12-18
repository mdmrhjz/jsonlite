package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract test suite for eager (`Iterable<JMap>`) and lazy (`Sequence<JMap>`) hash joins:
 * - `innerJoin` & `leftJoin` semantics, SQL `NULL != NULL`, 1-to-many fan-out, and chained joins
 * - Canonical numeric value matching, alias collision guards, `JoinedRowView` overlays, and isolation
 */
@Suppress("UNCHECKED_CAST")
class JsonJoinTest {

    private fun ids(rows: List<JMap>): List<Int?> = rows.map { it.int("id") }

    @Test
    fun innerAndLeftJoinSemantics() {
        val doc = companyFixture()

        val inner = doc.objList("users").innerJoin(doc.objList("orders"), "id", "userId", "order")
        assertEquals(listOf(1 to 100, 1 to 101, 2 to 102), inner.map { it.int("id") to it.int("order.id") })

        val bosses = doc.objList("users").leftJoin(doc.objList("users"), "manager", "id", "boss")
        assertEquals(listOf(null, "Ada", "Ada", "Linus", "Grace", null), bosses.map { it.str("boss.name") })
        assertTrue(bosses.all { it.containsKey("boss") })

        val fanOut = doc.objList("users").innerJoin(doc.objList("profiles"), { it["id"] }, { it["userId"] }, "p")
        assertEquals(listOf(1 to "first", 3 to "third", 3 to "third-b"), fanOut.map { it.int("id") to it.str("p.bio") })

        val noProfile = doc.objList("users")
            .leftJoin(doc.objList("profiles"), "id", "userId", "profile")
            .filter { it["profile"] == null }
        assertEquals(listOf(2, 4, 5, 6), ids(noProfile))

        assertFailsWith<IllegalArgumentException> {
            doc.objList("users").innerJoin(doc.objList("orders"), "id", "userId", "")
        }

        // Nested dot/quoted paths as join keys, invalid join path (no matches), and non-Collection Iterable right
        val nestedLeft: List<JMap> = listOf(
            buildJsonObject { "orderId" set 1; "meta.userId" set 10 },
            buildJsonObject { "orderId" set 2; "meta.userId" set 20 }
        )
        val nestedRightList: List<JMap> = listOf(
            buildJsonObject { "user.id" set 10; "name" set "Ada" }
        )
        val nonCollectionRight = object : Iterable<JMap> {
            override fun iterator(): Iterator<JMap> = nestedRightList.iterator()
        }
        val nestedInner = nestedLeft.innerJoin(nonCollectionRight, "meta.userId", "user.id", "u")
        assertEquals(listOf(1 to "Ada"), nestedInner.map { it.int("orderId") to it.str("u.name") })
        val nestedLeftJoin = nestedLeft.asSequence()
            .leftJoin(nonCollectionRight, "meta.userId", "user.id", "u")
            .toList()
        assertEquals(listOf("Ada", null), nestedLeftJoin.map { it.str("u.name") })

        // Malformed read path in join yields null keys (SQL NULL != NULL)
        assertEquals(emptyList(), nestedLeft.innerJoin(nestedRightList, "a[", "user.id", "u"))
        assertTrue(nestedLeft.leftJoin(nestedRightList, "a[", "user.id", "u").all { it["u"] == null })
    }

    @Test
    fun chainedLazyJoinsMultiplyRowsLikeSql() {
        val doc = companyFixture()
        val rows = doc.objList("users").asSequence()
            .leftJoin(doc.objList("profiles").asSequence(), "id", "userId", "p")
            .leftJoin(doc.objList("orders").asSequence(), "id", "userId", "o")
            .toList()
        assertEquals(8, rows.size)
        assertEquals(listOf(1, 1, 2, 3, 3, 4, 5, 6), ids(rows))
    }

    @Test
    fun nullJoinKeysNeverMatch() {
        val l = listOf<JMap>(mapOf("k" to null, "n" to 1))
        val r = listOf<JMap>(mapOf("k" to null, "m" to 2))
        assertEquals(0, l.innerJoin(r, "k", "k", "r").size)
        val left = l.leftJoin(r, "k", "k", "r")
        assertEquals(1, left.size)
        assertNull(left[0]["r"])
    }

    @Test
    fun joinsMatchNumbersByValue() {
        val lefts = listOf<JMap>(
            mapOf("k" to 1), mapOf("k" to 1L), mapOf("k" to 1.0), mapOf("k" to JsonNumber("1.00"))
        )
        val rights = listOf<JMap>(mapOf("k" to 1))
        assertEquals(4, lefts.innerJoin(rights, "k", "k", "r").size)
    }

    @Test
    fun joinAliasCollisionRules() {
        val rights = listOf<JMap>(mapOf("id" to 1, "r" to "a right-side field is fine"))

        val users = listOf<JMap>(mapOf("id" to 1), mapOf("id" to 2, "r" to null))
        expectException("collision on one of two rows") {
            users.leftJoin(rights, "id", "id", "r")
        }
        assertFailsWith<IllegalArgumentException> {
            listOf<JMap>(mapOf("id" to 1, "r" to "existing")).innerJoin(rights, "id", "id", "r")
        }

        val ok = listOf<JMap>(mapOf("id" to 1)).innerJoin(rights, "id", "id", "r")
        assertEquals(1, ok.size)
        assertEquals("a right-side field is fine", ok[0].str("r.r"))

        expectException("second join reuses the alias of the first") {
            listOf<JMap>(mapOf("id" to 1)).asSequence()
                .leftJoin(rights, "id", "id", "j")
                .leftJoin(rights, "id", "id", "j")
                .toList()
        }
    }

    @Test
    fun eagerJoinsDoNotMutateOrAliasTheSource() {
        val doc = companyFixture()
        val before = doc.toJsonString()
        val rows = doc.objList("users").innerJoin(doc.objList("orders"), "id", "userId", "order")
        assertEquals(before, doc.toJsonString())
        assertNull(doc.pick("users[0].order"))

        (rows[0]["order"] as MutableMap<String, Any?>)["amount"] = "tampered"
        assertEquals(before, doc.toJsonString(), "joined row aliased the source")

        // Many-to-1 join: orders 100 and 101 share the same right-side user (Ada) and must get independent copies
        val orderRows = doc.objList("orders").innerJoin(doc.objList("users"), "userId", "id", "user")
        (orderRows[0]["user"] as MutableMap<String, Any?>)["name"] = "tampered"
        assertEquals("Ada", orderRows[1].str("user.name"), "rows sharing a right row must not share state")
        assertEquals(before, doc.toJsonString(), "many-to-1 joined row aliased the source")
    }

    @Test
    fun lazyObjsSequenceAndJoinsShortCircuitWithoutCopying() {
        val users = (1..10_000).map { i ->
            linkedMapOf<String, Any?>("id" to i, "active" to (i % 2 == 0))
        }
        val profiles = (1..10_000).map { i ->
            linkedMapOf<String, Any?>("userId" to i, "badge" to "b-$i")
        }
        val doc = linkedMapOf<String, Any?>("users" to users, "profiles" to profiles)

        var filterChecks = 0
        val top3 = doc.objList("users").asSequence()
            .innerJoin(doc.objList("profiles").asSequence(), leftPath = "id", rightPath = "userId", asKey = "profile")
            .filter {
                filterChecks++
                it.bool("active") == true
            }
            .take(3)
            .map { buildJsonObject(deepCopy = true) { "id" set it.int("id"); "badge" set it.str("profile.badge") } }
            .toList()

        assertEquals(listOf(2, 4, 6), top3.map { it.int("id") })
        assertEquals(listOf("b-2", "b-4", "b-6"), top3.map { it.str("badge") })
        assertEquals(6, filterChecks) // Stopped at id == 6 out of 10,000 rows!

        // Direct Sequence<JMap>.toJsonString() streams without intermediate list or deepCopy
        val json = doc.objList("users").asSequence()
            .filter { it.int("id") == 2 }
            .innerJoin(doc.objList("profiles").asSequence(), "id", "userId", "p")
            .toJsonString()
        assertEquals("""[{"id":2,"active":true,"p":{"userId":2,"badge":"b-2"}}]""", json)
    }

    @Test
    fun fluentJoinsAndExactSumsWorkIdiomaticKotlinStyle() {
        val db = Json.parseObject(
            """
            {
              "customers": [
                { "id": 1, "name": "Ada",   "tier": "pro" },
                { "id": 2, "name": "Grace", "tier": "free" },
                { "id": 3, "name": "Linus", "tier": "pro" }
              ],
              "orders": [
                { "id": 10, "cid": 1, "amount": 19.95, "status": "paid" },
                { "id": 11, "cid": 1, "amount": 0.05,  "status": "paid" },
                { "id": 12, "cid": 2, "amount": 50.00, "status": "paid" },
                { "id": 13, "cid": 9, "amount": 7.00,  "status": "paid" },
                { "id": 14, "cid": 3, "amount": 99.00, "status": "refunded" }
              ]
            }
            """.trimIndent(),
            JsonParseOptions(numberMode = NumberMode.EXACT)
        )

        // 1. Eager isolated innerJoin + Kotlin stdlib groupBy + sumExact
        val revenueByTier = db.objList("orders")
            .filter { it.str("status") == "paid" }
            .innerJoin(db.objList("customers"), leftPath = "cid", rightPath = "id", asKey = "cust")
            .groupBy { it.str("cust.tier")!! }
            .map { (tier, rows) ->
                buildJsonObject {
                    "tier" set tier
                    "count" set rows.size
                    "revenue" set rows.sumExact("amount")
                }
            }

        assertEquals(2, revenueByTier.size)
        assertEquals("pro", revenueByTier[0].str("tier"))
        assertTrue(revenueByTier[0].num("revenue")!!.numericallyEquals(JsonNumber("20")))
        assertEquals("free", revenueByTier[1].str("tier"))
        assertTrue(revenueByTier[1].num("revenue")!!.numericallyEquals(JsonNumber("50")))

        // 2. Anti-join via leftJoin + standard Kotlin filter
        val orphans = db.objList("orders")
            .leftJoin(db.objList("customers"), "cid", "id", "cust")
            .filter { it["cust"] == null }
            .map { it.int("id") }
        assertEquals(listOf(13), orphans)

        // 3. sumExactOf & Iterable<JsonNumber>.sum()
        val exactTotal = db.objList("orders").asSequence()
            .filter { it.str("status") == "paid" }
            .sumExactOf { it.num("amount") }
        assertTrue(exactTotal.numericallyEquals(JsonNumber("77")))
        assertTrue(listOf(JsonNumber("0.1"), JsonNumber("0.2")).sum().numericallyEquals(JsonNumber("0.3")))
    }

    @Test
    fun joinedEntrySetContainsAndWriteJsonToWorkCleanly() {
        val db = Json.parseObject(
            """
            {
              "users": [{"id": 1, "name": "Ada"}],
              "orders": [{"id": 10, "uid": 1, "amount": 19.95}]
            }
            """.trimIndent(),
            JsonParseOptions(numberMode = NumberMode.EXACT)
        )

        val joined = db.objList("orders").asSequence()
            .innerJoin(db.objList("users").asSequence(), "uid", "id", "user")
            .first()
        val userObj = db.objList("users").first()
        assertTrue(joined.entries.contains(mapOf<String, Any?>("user" to userObj).entries.first()))
        assertFalse(joined.entries.contains(mapOf<String, Any?>("user" to null).entries.first()))
        assertTrue(joined.entries.contains(mapOf<String, Any?>("id" to 10).entries.first()))

        val out = StringBuilder()
        db.objList("orders").asSequence()
            .innerJoin(db.objList("users").asSequence(), "uid", "id", "user")
            .writeJsonTo(out)
        assertEquals("""[{"id":10,"uid":1,"amount":19.95,"user":{"id":1,"name":"Ada"}}]""", out.toString())
    }

    @Test
    fun joinLongObjHashMapEdgeKeysRehashAndIteratorContracts() {
        // 1. Edge Long keys (0L, -0.0, Long.MIN_VALUE, Long.MAX_VALUE), mixed Int/Long/Double/JsonNumber/String/NaN,
        //    1-to-many fan-out, and rehashing across >100 unique numeric keys
        val rightRows = ArrayList<JMap>()
        rightRows += mapOf("k" to 0L, "tag" to "zero-a")
        rightRows += mapOf("k" to JsonNumber("-0"), "tag" to "zero-b")
        rightRows += mapOf("k" to Long.MIN_VALUE, "tag" to "min")
        rightRows += mapOf("k" to Long.MAX_VALUE, "tag" to "max")
        rightRows += mapOf("k" to "1", "tag" to "str-one")
        rightRows += mapOf("k" to 19.95, "tag" to "dec")
        rightRows += mapOf("k" to Double.NaN, "tag" to "nan")
        for (i in 1..150) {
            rightRows += mapOf("k" to i, "tag" to "num-$i")
        }

        val leftRows: List<JMap> = listOf(
            mapOf("k" to -0.0, "l" to 1),
            mapOf("k" to JsonNumber("-9223372036854775808"), "l" to 2),
            mapOf("k" to Long.MAX_VALUE, "l" to 3),
            mapOf("k" to "1", "l" to 4),
            mapOf("k" to JsonNumber("19.950"), "l" to 5),
            mapOf("k" to Float.NaN, "l" to 6),
            mapOf("k" to 150L, "l" to 7),
            mapOf("k" to 1.0, "l" to 8),
            mapOf("k" to 9999, "l" to 9)
        )

        val seq = leftRows.asSequence().innerJoin(rightRows.asSequence(), "k", "k", "r")

        // Direct Iterator contract: next() without hasNext(), repeated hasNext(), NoSuchElementException, re-iterability
        val it1 = seq.iterator()
        val first = it1.next()
        assertEquals(1, first.int("l"))
        assertEquals("zero-a", first.str("r.tag"))
        val collected = ArrayList<Pair<Int?, String?>>()
        collected += first.int("l") to first.str("r.tag")
        while (it1.hasNext()) {
            assertTrue(it1.hasNext())
            val row = it1.next()
            collected += row.int("l") to row.str("r.tag")
        }
        assertFalse(it1.hasNext())
        assertFailsWith<NoSuchElementException> { it1.next() }

        assertEquals(
            listOf<Pair<Int?, String?>>(
                1 to "zero-a",
                1 to "zero-b",
                2 to "min",
                3 to "max",
                4 to "str-one",
                5 to "dec",
                6 to "nan",
                7 to "num-150",
                8 to "num-1"
            ),
            collected
        )
        // Re-iterating the same Sequence produces identical output
        assertEquals(collected, seq.map { it.int("l") to it.str("r.tag") }.toList())

        // Empty left short-circuits without ever iterating right
        var rightTouched = false
        val guardedRight = sequence<JMap> {
            rightTouched = true
            yield(mapOf("k" to 1))
        }
        assertEquals(emptyList(), emptySequence<JMap>().innerJoin(guardedRight, "k", "k", "r").toList())
        assertFalse(rightTouched, "Right sequence must not be consumed when left is empty")
    }
}

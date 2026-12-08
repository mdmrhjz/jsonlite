package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("UNCHECKED_CAST")
class JsonJoinAndLazyTest {

    @Test
    fun jsonNamespaceHandlesArbitraryAnyValuesCleanly() {
        val raw: Any? = Json.parseAny("""[{"id":1,"name":"Ada"},{"id":2,"name":"Grace"}]""")
        assertEquals("""[{"id":1,"name":"Ada"},{"id":2,"name":"Grace"}]""", Json.stringify(raw))
        assertEquals("Ada", withJson { raw.str("[0].name") })

        val copied = Json.copy(raw) as MutableList<JMMap>
        copied[0]["name"] = "Mutated"
        assertEquals("Ada", withJson { raw.str("[0].name") })

        assertTrue(Json.equals(1, 1L))
        assertTrue(Json.equals(1, JsonNumber("1.00")))
        assertFalse(Json.equals(1, "1"))
        assertEquals(Json.key(1), Json.key(JsonNumber("1.0")))
        assertEquals(Json.key(Double.NaN), Json.key(Float.NaN))
    }

    @Test
    fun shapeSupportsDeepCopyAndImplicitJsonScope() {
        val untypedRoot: Any? = Json.parseAny(
            """{"meta":{"source":"webhook"},"tags":["a","b"],"items":[{"id":1,"hot":true},{"id":2,"hot":false}]}"""
        )

        val built = shape(deepCopy = true) {
            "source" to untypedRoot.str("meta.source")
            "tags" to untypedRoot.list("tags")
            "missing" toIfNotNull untypedRoot.str("nope")
            "hotIds" to untypedRoot.objs("items").asSequence()
                .filter { it.bool("hot") == true }
                .map { it.int("id") }
                .toList()
        }

        assertEquals("webhook", built.str("source"))
        assertEquals(listOf("a", "b"), built.list("tags"))
        assertEquals(listOf(1), built.list("hotIds"))
        assertFalse(built.containsKey("missing"))

        // Mutating built["tags"] must not mutate untypedRoot["tags"]
        (built["tags"] as MutableList<Any?>).add("c")
        assertEquals(listOf("a", "b"), withJson { untypedRoot.list("tags") })

        // Default deepCopy = false keeps zero-overhead reference sharing when desired
        val sharedList = arrayListOf<Any?>("x")
        val fast = shape { "list" to sharedList }
        assertTrue(fast["list"] === sharedList)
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
        val top3 = doc.objs("users").asSequence()
            .innerJoin(doc.objs("profiles").asSequence(), leftPath = "id", rightPath = "userId", asKey = "profile")
            .filter {
                filterChecks++
                it.bool("active") == true
            }
            .take(3)
            .map { shape(deepCopy = true) { "id" to it.int("id"); "badge" to it.str("profile.badge") } }
            .toList()

        assertEquals(listOf(2, 4, 6), top3.map { it.int("id") })
        assertEquals(listOf("b-2", "b-4", "b-6"), top3.map { it.str("badge") })
        assertEquals(6, filterChecks) // Stopped at id == 6 out of 10,000 rows!

        // Direct Sequence<JMap>.toJsonString() streams without intermediate list or deepCopy
        val json = doc.objs("users").asSequence()
            .filter { it.int("id") == 2 }
            .innerJoin(doc.objs("profiles").asSequence(), "id", "userId", "p")
            .toJsonString()
        assertEquals("""[{"id":2,"active":true,"p":{"userId":2,"badge":"b-2"}}]""", json)
    }

    @Test
    fun nestedArraysMatchPickParityAndFlattenLazilyViaFlatMap() {
        val doc = Json.parseObject(
            """
            {
              "depts": [
                { "employees": [{ "id": 1, "lead": false }, { "id": 2, "lead": true }] },
                { "employees": [{ "id": 3, "lead": true  }, { "id": 4, "lead": true }] }
              ],
              "mixed": [null, {"id": 1}, "skip", {"id": 2}, 42]
            }
            """.trimIndent()
        )

        // Strict pick parity: depts[*].employees[*] resolves to List<List<JMap>>, so direct elements are Lists, not JMaps
        assertEquals(emptyList(), doc.objs("depts[*].employees[*]"))

        // Flatten across nested arrays lazily using standard Kotlin flatMap
        var visited = 0
        val leads = doc.objs("depts").asSequence()
            .flatMap { it.objs("employees").asSequence() }
            .filter {
                visited++
                it.bool("lead") == true
            }
            .take(2)
            .map { it.int("id") }
            .toList()

        assertEquals(listOf(2, 3), leads)
        assertEquals(3, visited) // Employee 4 was never touched!

        // FilteredObjList indexed & sequential parity on mixed arrays
        val mixedObjs = doc.objs("mixed")
        assertFalse(mixedObjs.isEmpty())
        assertEquals(2, mixedObjs.size)
        assertEquals(1, mixedObjs[0].int("id"))
        assertEquals(2, mixedObjs[1].int("id"))
        assertEquals(listOf(1, 2), mixedObjs.asSequence().map { it.int("id") }.toList())
        assertFailsWith<IndexOutOfBoundsException> { mixedObjs[-1] }
        assertFailsWith<IndexOutOfBoundsException> { mixedObjs[2] }
        assertFailsWith<IndexOutOfBoundsException> { doc.objs("depts")[-1] }
        assertFailsWith<IndexOutOfBoundsException> { doc.objs("depts")[2] }

        val nonMapOnly = mapOf<String, Any?>("onlyScalars" to listOf(1, "two", null, true))
        assertTrue(nonMapOnly.objs("onlyScalars").isEmpty())
        assertEquals(0, nonMapOnly.objs("onlyScalars").size)

        // Root list "" / "[*]" / slices and simple wildcard "depts[*]" fast paths
        val rootList = Json.parseAny("""[{"id":10},{"id":20}]""")
        withJson {
            assertEquals(listOf(10, 20), rootList.objs("").map { it.int("id") })
            assertEquals(listOf(10, 20), rootList.objs("").asSequence().map { it.int("id") }.toList())
            assertEquals(listOf(10, 20), rootList.objs("[*]").map { it.int("id") })
            assertEquals(listOf(10), rootList.objs("[0..0]").map { it.int("id") })
            assertEquals(listOf(20, 10), rootList.objs("[1, 0]").map { it.int("id") })
        }
        assertEquals(2, doc.objs("depts[*]").size)
        assertEquals(emptyList(), doc.objs(""))
    }

    @Test
    fun walkAndFindAllSeqAreLazyWithOnDemandPaths() {
        val doc = Json.parseObject(
            """
            {
              "a.b": {
                "logs": [
                  { "level": "info",  "msg": "boot" },
                  { "level": "error", "msg": "disk full" },
                  { "level": "error", "msg": "unreachable" }
                ]
              }
            }
            """.trimIndent()
        )

        val firstError = doc.walk().firstOrNull { it.key == "level" && it.value == "error" }
        assertEquals("\"a.b\".logs[1].level", firstError?.path)
        assertEquals("error", doc.pick(firstError!!.path))
        assertEquals("boot", doc.findAllSeq("msg").firstOrNull())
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
        val revenueByTier = db.objs("orders")
            .filter { it.str("status") == "paid" }
            .innerJoin(db.objs("customers"), leftPath = "cid", rightPath = "id", asKey = "cust")
            .groupBy { it.str("cust.tier")!! }
            .map { (tier, rows) ->
                shape {
                    "tier" to tier
                    "count" to rows.size
                    "revenue" to rows.sumExact("amount")
                }
            }

        assertEquals(2, revenueByTier.size)
        assertEquals("pro", revenueByTier[0].str("tier"))
        assertTrue(revenueByTier[0].num("revenue")!!.numericallyEquals(JsonNumber("20")))
        assertEquals("free", revenueByTier[1].str("tier"))
        assertTrue(revenueByTier[1].num("revenue")!!.numericallyEquals(JsonNumber("50")))

        // 2. Anti-join via leftJoin + standard Kotlin filter
        val orphans = db.objs("orders")
            .leftJoin(db.objs("customers"), "cid", "id", "cust")
            .filter { it["cust"] == null }
            .map { it.int("id") }
        assertEquals(listOf(13), orphans)

        // 3. sumExactOf & Iterable<JsonNumber>.sum()
        val exactTotal = db.objs("orders").asSequence()
            .filter { it.str("status") == "paid" }
            .sumExactOf { it.num("amount") }
        assertTrue(exactTotal.numericallyEquals(JsonNumber("77")))
        assertTrue(listOf(JsonNumber("0.1"), JsonNumber("0.2")).sum().numericallyEquals(JsonNumber("0.3")))

        // 4. Isolation & collision checks on eager joins
        val before = db.toJsonString()
        val joined = db.objs("orders").innerJoin(db.objs("customers"), "cid", "id", "cust")
        (joined[0]["cust"] as MutableMap<String, Any?>)["name"] = "Tampered"
        assertEquals(before, db.toJsonString())
        assertEquals("Ada", joined[1].str("cust.name"))

        assertFailsWith<IllegalArgumentException> {
            db.objs("orders").innerJoin(db.objs("customers"), "cid", "id", "")
        }
        assertFailsWith<IllegalArgumentException> {
            db.objs("orders").innerJoin(db.objs("customers"), "cid", "id", "status")
        }
        assertNull(db.objs("missing").asSequence().firstOrNull())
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

        val joined = db.objs("orders").asSequence()
            .innerJoin(db.objs("users").asSequence(), "uid", "id", "user")
            .first()
        val userObj = db.objs("users").first()
        assertTrue(joined.entries.contains(mapOf<String, Any?>("user" to userObj).entries.first()))
        assertFalse(joined.entries.contains(mapOf<String, Any?>("user" to null).entries.first()))
        assertTrue(joined.entries.contains(mapOf<String, Any?>("id" to 10).entries.first()))

        val out = StringBuilder()
        db.objs("orders").asSequence()
            .innerJoin(db.objs("users").asSequence(), "uid", "id", "user")
            .writeJsonTo(out)
        assertEquals("""[{"id":10,"uid":1,"amount":19.95,"user":{"id":1,"name":"Ada"}}]""", out.toString())
    }
}

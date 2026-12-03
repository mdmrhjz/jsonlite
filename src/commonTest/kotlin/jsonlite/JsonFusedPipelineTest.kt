package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonFusedPipelineTest {

    @Test
    fun dslsProvideJsonScopeAutomaticallyWithoutWithJson() {
        val untypedRoot: Any? = parseJsonAny(
            """
            {
              "meta": { "source": "webhook", "priority": 2 },
              "items": [
                { "sku": "A", "meta": { "tag": "hot" },  "qty": 3 },
                { "sku": "B", "meta": { "tag": "cold" }, "qty": 1 }
              ]
            }
            """.trimIndent()
        )

        // Inside shape { }, untyped Any? accessors work directly without withJson { }
        val built = shape {
            "src" to untypedRoot.str("meta.source")
            "priority" to untypedRoot.int("meta.priority")
            "hotItems" to untypedRoot.stream("items") {
                where { it.pick("meta").str("tag") == "hot" }
                select {
                    "code" alias "sku"
                    "tag" to item.pick("meta").str("tag")
                    "qty" alias "qty"
                }
            }
        }

        assertEquals("webhook", built.str("src"))
        assertEquals(2, built.int("priority"))
        assertEquals(1, built.objs("hotItems").size)
        assertEquals("A", built.str("hotItems[0].code"))
        assertEquals("hot", built.str("hotItems[0].tag"))
    }

    @Test
    fun streamShortCircuitsLazilyAcrossJoinFilterAndLimit() {
        val users = (1..10_000).map { i ->
            linkedMapOf<String, Any?>("id" to i, "active" to (i % 2 == 0))
        }
        val profiles = (1..10_000).map { i ->
            linkedMapOf<String, Any?>("userId" to i, "badge" to "b-$i")
        }
        val doc = linkedMapOf<String, Any?>("users" to users, "profiles" to profiles)

        var predicateChecks = 0
        var projections = 0

        val stream = doc.stream("users") {
            innerJoin(doc, "profiles", { it.int("id") }, { it.int("userId") }, "profile")
            where {
                predicateChecks++
                it.bool("active") == true
            }
            limit(3)
            select {
                projections++
                "id" alias "id"
                "badge" alias "profile.badge"
            }
        }

        // Lazy: nothing evaluated yet before terminal call!
        assertEquals(0, predicateChecks)
        assertEquals(0, projections)

        val top3 = stream.toList()
        assertEquals(listOf(2, 4, 6), top3.map { it.int("id") })
        assertEquals(listOf("b-2", "b-4", "b-6"), top3.map { it.str("badge") })

        // Stopped at id == 6 (only 6 rows checked out of 10,000, only 3 rows projected!)
        assertEquals(6, predicateChecks)
        assertEquals(3, projections)
    }

    @Test
    fun walkAndFindAllSeqAreLazyAndComputePathsOnDemand() {
        val doc = parseJsonObject(
            """
            {
              "a.b": {
                "logs": [
                  { "level": "info",  "msg": "boot" },
                  { "level": "error", "msg": "disk full" },
                  { "level": "error", "msg": "should not be reached" }
                ]
              }
            }
            """.trimIndent()
        )

        val firstError = doc.walk()
            .firstOrNull { it.key == "level" && it.value == "error" }
        assertEquals(""" "a.b".logs[1].level """.trim(), firstError?.path)
        assertEquals("error", doc.pick(firstError!!.path))

        val firstMsg = doc.findAllSeq("msg").firstOrNull()
        assertEquals("boot", firstMsg)

        // streamAll fuses recursive tree search with relational query + short-circuiting
        val firstErrObj = doc.streamAll("logs") {
            where { it.str("level") == "error" }
            limit(1)
        }.firstOrNull()
        assertEquals("disk full", firstErrObj?.str("msg"))
    }

    @Test
    fun fusedEndToEndStreamJoinGroupAndDirectJsonSerialization() {
        val db = parseJsonObject(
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
                { "id": 13, "cid": 3, "amount": 99.00, "status": "refunded" }
              ]
            }
            """.trimIndent(),
            JsonParseOptions(numberMode = NumberMode.EXACT)
        )

        // Join against another lazy JsonStream (only pro customers)
        val proCustomers = db.stream("customers") {
            where { it.str("tier") == "pro" }
        }

        val summaryStream = db.stream("orders") {
            where { it.str("status") == "paid" }
            innerJoin(proCustomers, { it.int("cid") }, { it.int("id") }, "cust")
        }.groupBy({ it.str("cust.name")!! }) {
            select {
                "name" to group.key
                "count" to group.count
                "total" to group.sumExact("amount")
            }
        }

        // Stream directly to JSON without intermediate List<JMMap> or deepCopy
        assertEquals("""[{"name":"Ada","count":2,"total":20.00}]""", summaryStream.toJsonString())
        assertEquals(1, summaryStream.count())
        assertTrue(summaryStream.any())
        assertFalse(summaryStream.any { it.str("name") == "Grace" })
    }

    @Test
    fun wildcardPathStreamingShortCircuitsAcrossNestedBranches() {
        val doc = parseJsonObject(
            """
            {
              "depts": [
                { "employees": [{ "id": 1, "lead": false }, { "id": 2, "lead": true }] },
                { "employees": [{ "id": 3, "lead": true  }, { "id": 4, "lead": true }] }
              ]
            }
            """.trimIndent()
        )

        var seen = 0
        val leads = doc.stream("depts[*].employees[*]") {
            where {
                seen++
                it.bool("lead") == true
            }
            limit(2)
        }.toList()

        assertEquals(listOf(2, 3), leads.map { it.int("id") })
        assertEquals(3, seen) // Employee 4 was never touched!
        assertNull(doc.stream("depts[*].employees[*]") { where { false } }.firstOrNull())
    }
}

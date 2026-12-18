package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract test suite for `buildJsonObject`/`Json.buildObject`, atomic `putAt`/`removeAt`, `deepCopy`/`Json.copy`, and `mergeWith`:
 * - Pre-validated atomic `putAt`/`removeAt` on `JMMap` & `MutableList<JMMap>` (`String` and compiled `JsonPath`)
 * - Container conflict guards, list-padding caps, negative indices, and nested read-only container promotion
 * - Isolated `deepCopy` / `Json.copy` across arrays, sets, shared siblings, and depth-64 handoffs
 * - Hybrid `mergeWith` (`ignoreNulls`, `deepCopy`, cycle & depth protection) and `JsonObjectBuilder` DSL (`put`/`set`)
 */
@Suppress("UNCHECKED_CAST")
class JsonMutateAndBuilderTest {

    @Test
    fun putAtRejectsInvalidPaths() {
        for (p in listOf("", "[0]", "a[*]", "a[0..1]", "a[0,1]", "a.", ".a", "a[x]", "a[")) {
            assertFailsWith<IllegalArgumentException>("putAt('$p')") { LinkedHashMap<String, Any?>().putAt(p, 1) }
            assertFailsWith<IllegalArgumentException>("removeAt('$p')") { LinkedHashMap<String, Any?>().removeAt(p) }
        }
    }

    @Test
    fun putAtIsAtomicWhenItFails() {
        val doc: JMMap = LinkedHashMap()
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("x.y[-1]", 1) }
        assertTrue(doc.isEmpty(), "failed putAt left debris: ${doc.toJsonString()}")

        val doc2 = Json.parseObject("""{"a":{}}""")
        val snapshot = doc2.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> { doc2.putAt("a.b.c[-2]", 1) }
        assertEquals(snapshot, doc2.toJsonString(), "failed putAt left debris")
    }

    @Test
    fun putAtCapsListPadding() {
        val doc: JMMap = LinkedHashMap()
        doc.putAt("ok[10]", 1)
        assertEquals(11, (doc["ok"] as List<*>).size)
        assertNull(doc.pick("ok[3]"))

        val victim: JMMap = LinkedHashMap()
        expectException("putAt a[10_000_000]") { victim.putAt("a[10000000]", 1) }
        expectException("putAt a[10_000_000].b") { victim.putAt("a[10000000].b", 1) }
        assertTrue(victim.isEmpty(), "failed padding left debris")
    }

    @Test
    fun putAtDoesNotSilentlyDestroyExistingData() {

        fun assertConflict(existing: Any?, path: String) {
            val doc = linkedMapOf<String, Any?>("a" to existing)
            val before = doc.toJsonString()
            expectException("putAt('$path') over $before") { doc.putAt(path, 1) }
            assertEquals(before, doc.toJsonString(), "data modified despite failure for '$path' over $before")
        }
        assertConflict(5, "a.b")
        assertConflict("str", "a.b")
        assertConflict(5, "a[0]")
        assertConflict(linkedMapOf<String, Any?>(), "a[0]")
        assertConflict(arrayListOf<Any?>(1), "a.b")
        assertConflict(arrayListOf<Any?>(5), "a[0].b")

        val nullSlot = linkedMapOf<String, Any?>("a" to null)
        nullSlot.putAt("a.b", 1)
        assertEquals(1, nullSlot.pick("a.b"), "null counts as absent")

        val overwriteLeaf = linkedMapOf<String, Any?>("a" to 5)
        overwriteLeaf.putAt("a", 7)
        assertEquals(7, overwriteLeaf["a"])
    }

    @Test
    fun putAtBoundariesAndNegativeIndices() {
        val doc = Json.parseObject("""{"l":[1,2,3]}""")
        doc.putAt("l[-1]", 9)
        assertEquals(listOf(1, 2, 9), doc.pick("l"))

        val snapshot = doc.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("l[-4]", 0) }
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("l[-9].x", 0) }
        expectException("padding behind an existing list") { doc.putAt("l[5].deep[5000000]", 1) }
        expectException("padding of the list itself") { doc.putAt("l[5000000]", 1) }
        assertEquals(snapshot, doc.toJsonString(), "failed writes must not modify the document")

        doc.putAt("l[5]", 6)
        assertEquals(listOf<Any?>(1, 2, 9, null, null, 6), doc.pick("l"))
        doc.putAt("grid[2][1]", 1)
        assertEquals(listOf<Any?>(null, null, listOf<Any?>(null, 1)), doc.pick("grid"))
    }

    @Test
    fun removeAtEdgeCases() {
        val doc = Json.parseObject("""{"a":[1,2,3],"n":null,"o":{"k":1},"l":[{"x":1},{"x":2}]}""")
        doc.removeAt("missing.deep.path")
        doc.removeAt("missingSimple")
        doc.removeAt("a[99]")
        doc.removeAt("o.k.z")
        doc.removeAt("a.b")
        assertEquals(3, (doc["a"] as List<*>).size)

        doc.removeAt("a[-1]")
        assertEquals(listOf(1, 2), doc.pick("a"))
        doc.removeAt("n")
        assertFalse(doc.containsKey("n"))
        doc.removeAt("l[1].x")
        assertEquals(Json.parseObject("""{"x":1}"""), (doc["l"] as List<*>)[0])
        assertEquals(emptyMap<String, Any?>(), (doc["l"] as List<*>)[1])
    }

    @Test
    fun putAtAndRemoveAtHandleReadOnlyNestedContainersAtomically() {
        val readOnlyNested = mapOf("m" to mapOf("items" to listOf("x")))
        val doc = buildJsonObject {
            "tags" set listOf("a")
            "nested" set readOnlyNested
        }

        // Failed writes against read-only containers must still fail atomically before any mutation
        val snap = doc.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("tags[-5]", "bad") }
        assertFailsWith<IllegalStateException> { doc.putAt("tags.bad", 1) }
        assertFailsWith<IllegalArgumentException> { doc.putAt("tags[5000000]", 1) }
        assertEquals(snap, doc.toJsonString())

        // Valid writes transparently promote nested read-only listOf / mapOf to mutable copies
        doc.putAt("tags[1]", "b")
        assertEquals(listOf("a", "b"), doc.strList("tags"))

        doc.putAt("nested.m.items[1]", "y")
        assertEquals(listOf("x", "y"), doc.strList("nested.m.items"))

        doc.removeAt("tags[0]")
        assertEquals(listOf("b"), doc.strList("tags"))

        // Read-only root JMMap & MutableList<JMMap> reject top-level writes with IllegalStateException
        val readOnlyRootMap: JMMap = object : AbstractMutableMap<String, Any?>() {
            private val backing = mutableMapOf<String, Any?>("a" to 1)
            override val entries: MutableSet<MutableMap.MutableEntry<String, Any?>> get() = backing.entries
            override fun put(key: String, value: Any?): Any? = throw UnsupportedOperationException("read-only")
            override fun remove(key: String): Any? = throw UnsupportedOperationException("read-only")
        }
        assertFailsWith<IllegalStateException> { readOnlyRootMap.putAt("b", 2) }
        assertFailsWith<IllegalStateException> { readOnlyRootMap.removeAt("a") }

        val readOnlyRootList: MutableList<JMMap> = object : AbstractMutableList<JMMap>() {
            private val backing = listOf(buildJsonObject { "id" set "n1" })
            override val size: Int get() = backing.size
            override fun get(index: Int): JMMap = backing[index]
            override fun add(index: Int, element: JMMap) = throw UnsupportedOperationException("read-only")
            override fun removeAt(index: Int): JMMap = throw UnsupportedOperationException("read-only")
            override fun set(index: Int, element: JMMap): JMMap = throw UnsupportedOperationException("read-only")
        }
        assertFailsWith<IllegalStateException> { readOnlyRootList.putAt("[0]", buildJsonObject { "id" set "n2" }) }
        assertFailsWith<IllegalStateException> { readOnlyRootList.putAt("[1]", buildJsonObject { "id" set "n2" }) }
        assertFailsWith<IllegalStateException> { readOnlyRootList.removeAt("[0]") }

        // Mutable Kotlin AbstractMutableList<JMMap> subclass appends via add(value) without hitting add(null) NPE
        val customMutableRootList: MutableList<JMMap> = object : AbstractMutableList<JMMap>() {
            private val backing = mutableListOf(buildJsonObject { "id" set "n1" })
            override val size: Int get() = backing.size
            override fun get(index: Int): JMMap = backing[index]
            override fun add(index: Int, element: JMMap) = backing.add(index, element)
            override fun removeAt(index: Int): JMMap = backing.removeAt(index)
            override fun set(index: Int, element: JMMap): JMMap = backing.set(index, element)
        }
        customMutableRootList.putAt("[1]", buildJsonObject { "id" set "n2" })
        assertEquals(listOf("n1", "n2"), customMutableRootList.map { it.str("id") })
    }

    @Test
    fun mutableObjectListPutAtAndRemoveAtEnforceStrictRootGuards() {
        val nodes: MutableList<JMMap> = mutableListOf(
            buildJsonObject { "id" set "n1"; "port" set 8080; "tags" set mutableListOf("a", "b") },
            buildJsonObject { "id" set "n2"; "port" set 8080 }
        )

        // Nested updates, negative root index, nested list auto-padding, and depth-0 append/replace
        nodes.putAt("[0].port", 8443)
        nodes.putAt("[-1].region", "eu-west-1")
        nodes.putAt("[1].tags[2]", "padded-nested-ok")
        nodes.putAt("[2]", mapOf("id" to "n3", "port" to 443)) // append at size (immutable Map promoted to JMMap)
        nodes.putAt("[-1].port", 9443)

        assertEquals(3, nodes.size)
        assertEquals(8443, nodes[0].int("port"))
        assertEquals("eu-west-1", nodes[1].str("region"))
        assertEquals(listOf<Any?>(null, null, "padded-nested-ok"), nodes[1].list("tags"))
        assertEquals(9443, nodes[2].int("port"))

        // Strict rejections leave list untouched (atomic)
        val snap = nodes.toJsonString()
        assertFailsWith<IllegalStateException> { nodes.putAt("[0]", "not-an-object") }
        assertFailsWith<IllegalStateException> { nodes.putAt("[0]", null) }
        assertFailsWith<IllegalStateException> { nodes.putAt("[3]", 123) }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt("[5]", buildJsonObject { "id" set "gap" }) }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt("[3].port", 80) }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt("[-5].port", 80) }
        assertFailsWith<IllegalArgumentException> { nodes.putAt("key", 1) }
        assertFailsWith<IllegalArgumentException> { nodes.putAt("[*].port", 80) }
        assertFailsWith<IllegalArgumentException> { nodes.removeAt("key") }
        assertEquals(snap, nodes.toJsonString())

        // Depth-0 negative index replacement & nested/missing removeAt no-op
        nodes.putAt("[-1]", buildJsonObject { "id" set "n3-replaced"; "port" set 8443 })
        assertEquals("n3-replaced", nodes[2].str("id"))
        nodes.removeAt("[0].missing") // missing nested key is a safe no-op
        assertEquals(8443, nodes[0].int("port"))
        nodes.removeAt("[0].tags[1]")
        assertEquals(listOf("a"), nodes[0].strList("tags"))
        nodes.removeAt("[-1]")
        assertEquals(2, nodes.size)
        nodes.removeAt("[99]") // out-of-bounds remove is safe no-op
        assertEquals(2, nodes.size)
    }

    @Test
    fun compiledJsonPathWorksInPutAtRemoveAtAndBuildJsonObject() {
        val hostPort = JsonPath.compile("""hosts."192.168.1.1".port""")
        val firstTag = JsonPath.compile("tags[0]")
        val lastTag = JsonPath.compile("tags[-1]")
        val simpleKey = JsonPath.compile("service")
        val wildcard = JsonPath.compile("tags[*]")
        val rootIdx = JsonPath.compile("[0].port")
        val rootElem = JsonPath.compile("[1]")

        // 1. buildJsonObject { } with compiled JsonPath (infix set/setIfNotNull + regular put/putIfNotNull)
        val sharedList = mutableListOf("a", "b")
        val doc = buildJsonObject(deepCopy = true) {
            simpleKey set "gateway"
            hostPort set 8080
            firstTag set "edge"
            JsonPath.compile("optional") setIfNotNull null
            putIfNotNull(JsonPath.compile("optionalPut"), null)
            put(JsonPath.compile("copied"), sharedList)
            putIfNotNull(JsonPath.compile("kept"), "yes")
        }
        sharedList.add("mutated")
        assertEquals("gateway", doc.str("service"))
        assertEquals(8080, hostPort.int(doc))
        assertEquals(listOf("edge"), doc.strList("tags"))
        assertFalse(doc.containsPath("optional"))
        assertFalse(doc.containsPath("optionalPut"))
        assertEquals("yes", doc.str("kept"))
        assertEquals(listOf("a", "b"), doc.strList("copied"))

        // 2. JMMap.putAt & removeAt with compiled JsonPath
        doc.putAt(simpleKey, "edge-gw")
        doc.putAt(hostPort, 8443)
        doc.putAt(lastTag, "mtls")
        assertEquals("edge-gw", doc.str("service"))
        assertEquals(8443, hostPort.int(doc))
        assertEquals(listOf("mtls"), doc.strList("tags"))

        doc.removeAt(hostPort)
        assertFalse(hostPort.exists(doc))
        doc.removeAt(simpleKey)
        assertFalse(simpleKey.exists(doc))

        // Rejects read-only projections and index-leading paths on JMMap
        assertFailsWith<IllegalArgumentException> { doc.putAt(wildcard, "x") }
        assertFailsWith<IllegalArgumentException> { doc.removeAt(wildcard) }
        assertFailsWith<IllegalArgumentException> { doc.putAt(rootIdx, 1) }
        assertFailsWith<IllegalArgumentException> { doc.removeAt(rootIdx) }

        // 3. MutableList<JMMap>.putAt & removeAt with compiled JsonPath
        val nodes = mutableListOf(buildJsonObject { "id" set "n1"; "port" set 8080 })
        nodes.putAt(rootIdx, 9443)
        nodes.putAt(rootElem, buildJsonObject { "id" set "n2"; "port" set 443 })
        assertEquals(9443, nodes[0].int("port"))
        assertEquals("n2", nodes[1].str("id"))

        // Rejects non-map root write, null-padding gap, and key-leading paths on MutableList<JMMap>
        assertFailsWith<IllegalStateException> { nodes.putAt(rootElem, "not-a-map") }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt(JsonPath.compile("[5]"), buildJsonObject { "id" set "n5" }) }
        assertFailsWith<IllegalArgumentException> { nodes.putAt(simpleKey, "x") }
        assertFailsWith<IllegalArgumentException> { nodes.removeAt(simpleKey) }
        assertFailsWith<IllegalArgumentException> { nodes.removeAt(wildcard) }

        nodes.removeAt(JsonPath.compile("[-1]"))
        assertEquals(1, nodes.size)
        nodes.removeAt(rootIdx)
        assertFalse(nodes[0].containsPath("port"))
    }

    @Test
    fun deepCopyIsolationAndBuildJsonObject() {
        val src = Json.parseObject("""{"m":{"k":[1,{"z":1}]},"l":[[1],[2]],"n":null}""")
        val c = src.deepCopy()
        assertEquals(src, c)
        assertEquals(src.keys.toList(), c.keys.toList())
        assertTrue(c["m"] !== src["m"])
        (c.pick("m.k") as MutableList<Any?>).add(99)
        (c.pick("l[0]") as MutableList<Any?>).add(99)
        assertEquals(Json.parseObject("""{"m":{"k":[1,{"z":1}]},"l":[[1],[2]],"n":null}"""), src)

        val fromImmutable = mapOf<String, Any?>("a" to listOf(1)).deepCopy()
        (fromImmutable["a"] as MutableList<Any?>).add(2)
        assertEquals(listOf(1, 2), fromImmutable["a"])

        val s = buildJsonObject {
            "a.b" set 1
            "a.c[1]" set 2
            "a.b" set 3
            "skip" setIfNotNull null
            "keep" setIfNotNull 9
        }
        assertEquals(Json.parseObject("""{"a":{"b":3,"c":[null,2]},"keep":9}"""), s)

        val isolated = buildJsonObject(deepCopy = true) {
            "m" set src["m"]
        }
        (isolated.pick("m.k") as MutableList<Any?>).add(777)
        assertEquals(listOf(1, mapOf("z" to 1)), src.pick("m.k"))
    }

    @Test
    fun deepCopyDoesNotShareArraysOrSets() {
        val ints = intArrayOf(1, 2)
        val set = linkedSetOf<Any?>(1, 2)
        val inner = linkedMapOf<String, Any?>("k" to 1)
        val objs = arrayOf<Any?>(inner)
        val src = linkedMapOf<String, Any?>("ints" to ints, "set" to set, "objs" to objs)
        val before = src.toJsonString()
        val copy = src.deepCopy()
        ints[0] = 99
        set.add(3)
        inner["k"] = 2
        assertEquals(before, copy.toJsonString(), "the copy aliases an array, a set or a map inside an array")
    }

    @Test
    fun deepCopyEdgeCases() {
        val src = Json.parseObject("""{"e":{},"l":[],"n":[[],{}],"z":null}""")
        val c = src.deepCopy()
        assertEquals(src, c)
        assertTrue(c["e"] !== src["e"] && c["l"] !== src["l"], "empty containers must be copied too")
        (c["e"] as MutableMap<String, Any?>)["k"] = 1
        (c["l"] as MutableList<Any?>).add(1)
        assertEquals(0, (src["e"] as Map<*, *>).size)
        assertEquals(0, (src["l"] as List<*>).size)
        assertTrue(c.containsKey("z"))

        val odd = mapOf<Any?, Any?>(1 to "a", null to "dropped", "k" to null)
        assertEquals(mapOf<Any?, Any?>("1" to "a", "k" to null), Json.copy(odd) as Map<*, *>)

        val rootList = Json.copy(listOf(1, listOf(2))) as MutableList<Any?>
        rootList.add(3)
        assertEquals(3, rootList.size)
        assertEquals(5, Json.copy(5))
        assertEquals("s", Json.copy("s"))
        assertNull(Json.copy(null))
        val emptyCopy = emptyMap<String, Any?>().deepCopy()
        emptyCopy["x"] = 1
        assertEquals(1, emptyCopy["x"])

        val objList = listOf<JMap>(linkedMapOf("k" to mutableListOf(1)))
        val copiedObjList = objList.deepCopy()
        (copiedObjList[0]["k"] as MutableList<Any?>).add(2)
        assertEquals(listOf(1), objList[0]["k"])

        val seqInner = linkedMapOf<String, Any?>("v" to 1)
        val seqDoc: JMap = linkedMapOf("seq" to sequenceOf<Any?>(1, seqInner))
        val seqCopy = seqDoc.deepCopy()
        seqInner["v"] = 99
        assertEquals(listOf<Any?>(1, mapOf("v" to 1)), seqCopy["seq"])
    }

    @Test
    fun sharedSiblingsAreNotCyclesAndCopiesAreIndependent() {
        val shared = arrayListOf<Any?>(1, 2)
        val sharedMap = linkedMapOf<String, Any?>("k" to 1)
        val sharedArr = intArrayOf(7)
        val doc = linkedMapOf<String, Any?>(
            "x" to shared, "y" to shared, "z" to listOf(shared, shared),
            "m1" to sharedMap, "m2" to sharedMap, "a1" to sharedArr, "a2" to sharedArr
        )
        val expected = """{"x":[1,2],"y":[1,2],"z":[[1,2],[1,2]],"m1":{"k":1},"m2":{"k":1},"a1":[7],"a2":[7]}"""
        assertEquals(expected, doc.toJsonString(), "a container used twice is shared, not cyclic")
        val copy = doc.deepCopy()
        assertEquals(expected, copy.toJsonString())
        assertTrue(copy["x"] !== copy["y"], "copies of a shared list must be independent")
        (copy["x"] as MutableList<Any?>).add(3)
        assertEquals(listOf(1, 2), copy["y"])
        assertEquals(listOf<Any?>(1, 2), shared)
    }

    @Test
    fun mergeWithSemantics() {
        val base = Json.parseObject("""{"a":{"x":1,"y":{"z":1}},"l":[1,2],"s":1,"t":{"u":1},"n":1}""")
        val over = Json.parseObject("""{"a":{"y":{"w":2},"x":null},"l":[3],"s":{"now":"map"},"t":5,"n":null}""")
        val merged = base.mergeWith(over)
        assertEquals(
            Json.parseObject("""{"a":{"x":null,"y":{"z":1,"w":2}},"l":[3],"s":{"now":"map"},"t":5,"n":null}"""),
            merged
        )
        assertEquals(1, base.pick("a.x"))
        assertEquals(listOf(1, 2), base.pick("l"))
        (merged.pick("a.y") as MutableMap<String, Any?>)["extra"] = 1
        assertNull(base.pick("a.y.extra"))
        assertNull(over.pick("a.y.extra"))

        // Shared nested branch between base & override merges cleanly with deep-copy isolation
        val sharedBranch = linkedMapOf<String, Any?>("x" to 1)
        val mergedShared = linkedMapOf<String, Any?>("sub" to sharedBranch)
            .mergeWith(linkedMapOf<String, Any?>("sub" to sharedBranch, "extra" to 2))
        (mergedShared["sub"] as MutableMap<String, Any?>)["x"] = 99
        assertEquals(1, sharedBranch["x"])
        assertEquals(2, mergedShared["extra"])
    }

    @Test
    fun mergeWithIgnoreNullsAndDeepCopyOptions() {
        val baseList = arrayListOf<Any?>("b1")
        val untouchedMap = linkedMapOf<String, Any?>("k" to 1)
        val overList = arrayListOf<Any?>("ok", null)
        val base: JMap = mapOf(
            "a" to 1,
            "keepNull" to null,
            "nested" to mapOf("x" to 10, "y" to 20, "baseNull" to null),
            "untouched" to untouchedMap,
            "arr" to baseList
        )
        val over: JMap = mapOf(
            "a" to null,
            "absentNull" to null,
            "nested" to mapOf("x" to null, "z" to 30),
            "newObj" to mapOf("m" to 1, "n" to null, "deep" to mapOf("ok" to true, "drop" to null)),
            "tags" to overList
        )

        // 1. ignoreNulls = true, deepCopy = true (default isolation)
        val mergedIgnoreDeep = base.mergeWith(over, ignoreNulls = true, deepCopy = true)
        assertEquals(
            Json.parseObject(
                """
                {
                  "a": 1,
                  "keepNull": null,
                  "nested": {"x": 10, "y": 20, "baseNull": null, "z": 30},
                  "untouched": {"k": 1},
                  "arr": ["b1"],
                  "newObj": {"m": 1, "deep": {"ok": true}},
                  "tags": ["ok", null]
                }
                """.trimIndent()
            ),
            mergedIgnoreDeep
        )
        assertFalse(mergedIgnoreDeep.containsKey("absentNull"))
        assertFalse((mergedIgnoreDeep["newObj"] as Map<*, *>).containsKey("n"))
        assertFalse((mergedIgnoreDeep.pick("newObj.deep") as Map<*, *>).containsKey("drop"))
        assertTrue(mergedIgnoreDeep["untouched"] !== untouchedMap)
        assertTrue(mergedIgnoreDeep["tags"] !== overList)

        // 2. ignoreNulls = true, deepCopy = false (shallow-clones only merged/filtered branches; never mutates inputs)
        val mergedIgnoreShallow = base.mergeWith(over, ignoreNulls = true, deepCopy = false)
        assertEquals(mergedIgnoreDeep, mergedIgnoreShallow)
        assertTrue(mergedIgnoreShallow["untouched"] === untouchedMap, "untouched subtree should be shared")
        assertTrue(mergedIgnoreShallow["arr"] === baseList, "untouched list should be shared")
        assertTrue(mergedIgnoreShallow["tags"] === overList, "replaced list should be shared when deepCopy = false")
        assertTrue((over["newObj"] as Map<*, *>).containsKey("n"), "override must never be mutated")
        assertEquals(10, (base["nested"] as Map<*, *>)["x"], "base must never be mutated")
        assertNull((base["nested"] as Map<*, *>)["z"], "base nested map must never be mutated")

        // 3. ignoreNulls = false, deepCopy = false (preserves nulls, works on immutable maps & self-merge)
        val mergedShallow = base.mergeWith(over, ignoreNulls = false, deepCopy = false)
        assertNull(mergedShallow["a"])
        assertTrue(mergedShallow.containsKey("absentNull"))
        assertNull(mergedShallow.pick("newObj.n"))
        assertTrue(mergedShallow["untouched"] === untouchedMap)
        assertTrue(mergedShallow["newObj"] === over["newObj"])

        val selfDoc = linkedMapOf<String, Any?>("sub" to linkedMapOf<String, Any?>("x" to 1))
        val selfMerged = selfDoc.mergeWith(selfDoc, deepCopy = false)
        assertEquals(selfDoc, selfMerged)
        assertTrue(selfMerged["sub"] !== selfDoc["sub"])

        // 4. Cycle & depth guards still hold when deepCopy = false
        if (TestConfig.RUN_STACK_STRESS) {
            val cyc = LinkedHashMap<String, Any?>()
            cyc["x"] = cyc
            expectException("shallow mergeWith cyclic maps") { cyc.mergeWith(cyc, deepCopy = false) }
            expectException("shallow ignoreNulls mergeWith cyclic override") {
                emptyMap<String, Any?>().mergeWith(cyc, ignoreNulls = true, deepCopy = false)
            }
            val deepA = deepMap(12_000, 1)
            val deepB = deepMap(12_000, 2)
            neverErrors("shallow mergeWith deep maps") { deepA.mergeWith(deepB, deepCopy = false) }
            neverErrors("shallow ignoreNulls mergeWith deep override") {
                emptyMap<String, Any?>().mergeWith(deepB, ignoreNulls = true, deepCopy = false)
            }
        }
    }

    @Test
    fun hybridMergeWithDepth64HandoffAndDirectViewIteratorContracts() {
        // 1. Hybrid mergeWith across exact depth 0, 1, 2, 63, 64, 65, 128 boundaries (both deepCopy & ignoreNulls modes)
        for (d in listOf(1, 2, 3, 63, 64, 65, 128)) {
            val base = deepMap(d, 1)
            val over = deepMap(d, 2)
            assertEquals(over, base.mergeWith(over, deepCopy = true), "mergeWith(deepCopy=true) at depth $d")
            assertEquals(over, base.mergeWith(over, deepCopy = false), "mergeWith(deepCopy=false) at depth $d")
            assertEquals(base, base.mergeWith(deepMap(d, null), ignoreNulls = true), "ignoreNulls at depth $d")
        }

        // Cross-boundary cycle detection in hybrid mergeWith: ancestor at depth 2 referenced at depth 70
        val baseDeep = deepMap(72, 1)
        val cycOver = linkedMapOf<String, Any?>()
        val lvl2 = linkedMapOf<String, Any?>()
        cycOver["a"] = linkedMapOf<String, Any?>("a" to lvl2)
        var cur = lvl2
        repeat(68) {
            val next = linkedMapOf<String, Any?>()
            cur["a"] = next
            cur = next
        }
        cur["a"] = lvl2
        assertFailsWith<IllegalArgumentException> { baseDeep.mergeWith(cycOver, deepCopy = true) }
        assertFailsWith<IllegalArgumentException> { baseDeep.mergeWith(cycOver, deepCopy = false) }
        assertFailsWith<IllegalArgumentException> { emptyMap<String, Any?>().mergeWith(cycOver, ignoreNulls = true) }

        // 2. Lazy depth-0/1 -> depth-2 transition & unwind in ShallowDiffer / ShallowSerializer / deepCopy
        val shallowDepth2Left = buildJsonObject { "a.b" set 1 }
        val shallowDepth2Right = buildJsonObject { "a.b" set 2 }
        assertEquals(listOf(JsonDiff("a.b", DiffKind.CHANGED, 1, 2)), shallowDepth2Left.diff(shallowDepth2Right))

        val mixedDepthLeft = buildJsonObject {
            "flat" set 1
            "deep.a.b" set 10
            "afterDeep" set 2
            "arr" set listOf(buildJsonObject { "x" set 1 })
        }
        val mixedDepthRight = buildJsonObject {
            "flat" set 100
            "deep.a.b" set 20
            "afterDeep" set 200
            "arr" set listOf(buildJsonObject { "x" set 2 })
        }
        val diffs = mixedDepthLeft.diff(mixedDepthRight, ListDiffMode.INDEX)
        assertEquals(
            setOf("flat", "deep.a.b", "afterDeep", "arr[0].x"),
            diffs.map { it.path }.toSet()
        )
        assertEquals(mixedDepthRight, mixedDepthLeft.deepCopy().applyDiff(diffs))
        assertEquals(mixedDepthRight, Json.parseObject(mixedDepthRight.toJsonString()))

        // 3. Direct view Iterator contracts (next without hasNext, repeated hasNext, NoSuchElementException)
        val doc: JMap = linkedMapOf(
            "raObjs" to listOf(null, mapOf("id" to 1), "skip", mapOf("id" to 2)),
            "seqObjs" to SequentialOnlyList<Any?>(listOf("skip", mapOf("id" to 3))),
            "raInts" to listOf(null, 10, "x", 20),
            "seqInts" to SequentialOnlyList<Any?>(listOf("x", 30)),
            "dict" to linkedMapOf("a" to 1, "bad" to "no", "b" to 2)
        )

        fun <T> verifyIterator(it: Iterator<T>, expected: List<T>) {
            val got = ArrayList<T>()
            if (expected.isNotEmpty()) {
                // Calling next() without calling hasNext() first must work
                got += it.next()
            }
            while (it.hasNext()) {
                assertTrue(it.hasNext()) // repeated hasNext() must be idempotent
                got += it.next()
            }
            assertFalse(it.hasNext())
            assertFailsWith<NoSuchElementException> { it.next() }
            assertEquals(expected, got)
        }

        verifyIterator(doc.objList("raObjs").iterator(), listOf(mapOf("id" to 1), mapOf("id" to 2)))
        verifyIterator(doc.objList("seqObjs").iterator(), listOf(mapOf("id" to 3)))
        verifyIterator(doc.intList("raInts").iterator(), listOf(10, 20))
        verifyIterator(doc.intList("seqInts").iterator(), listOf(30))
        verifyIterator(doc.intMap("dict").entries.iterator().let { eIt ->
            object : Iterator<Pair<String, Int>> {
                override fun hasNext() = eIt.hasNext()
                override fun next() = eIt.next().let { it.key to it.value }
            }
        }, listOf("a" to 1, "b" to 2))
    }

    @Test
    fun buildJsonObjectAndJsonBuildObjectSupportPutSetDeepCopyJsonScopeAndPairs() {
        val untypedRoot: Any? = Json.parseAny(
            """{"meta":{"source":"webhook"},"tags":["a","b"],"items":[{"id":1,"hot":true},{"id":2,"hot":false}]}"""
        )

        val built = buildJsonObject(deepCopy = true) {
            "source" set untypedRoot.str("meta.source")
            put("tags", untypedRoot.list("tags"))
            "missing" setIfNotNull untypedRoot.str("nope")
            putIfNotNull("missingPut", untypedRoot.str("nope"))
            putIfNotNull("presentPut", "ok")
            "hotIds" set untypedRoot.objList("items").asSequence()
                .filter { it.bool("hot") == true }
                .map { it.int("id") }
                .toList()
        }

        assertEquals("webhook", built.str("source"))
        assertEquals(listOf("a", "b"), built.list("tags"))
        assertEquals(listOf(1), built.list("hotIds"))
        assertEquals("ok", built.str("presentPut"))
        assertFalse(built.containsKey("missing"))
        assertFalse(built.containsKey("missingPut"))

        // Mutating built["tags"] must not mutate untypedRoot["tags"]
        (built["tags"] as MutableList<Any?>).add("c")
        assertEquals(listOf("a", "b"), withJson { untypedRoot.list("tags") })

        // Default deepCopy = false keeps zero-overhead reference sharing when desired
        val sharedList = arrayListOf<Any?>("x")
        val fast = Json.buildObject { put("list", sharedList) }
        assertTrue(fast["list"] === sharedList)

        // Standard kotlin.to (Pair) works naturally inside buildJsonObject / Json.buildObject
        val withPairs = Json.buildObject {
            val inlineMap = mapOf("a" to 1, "b" to 2)
            val pairList: List<Pair<String, Int>> = listOf("x" to 10, "y" to 20)
            "nestedMap" set inlineMap
            put("pairCount", pairList.size)
            put("firstPairKey", pairList[0].first)
        }
        assertEquals(setOf("nestedMap", "pairCount", "firstPairKey"), withPairs.keys)
        assertFalse(withPairs.containsKey("a"))
        assertFalse(withPairs.containsKey("x"))
        assertEquals(1, withPairs.int("nestedMap.a"))
        assertEquals(2, withPairs.int("nestedMap.b"))
        assertEquals(2, withPairs.int("pairCount"))
        assertEquals("x", withPairs.str("firstPairKey"))

        // Non-local return works naturally because buildJsonObject / Json.buildObject are inline
        fun maybeBuild(input: String?): JMMap? = buildJsonObject {
            val nonNull = input ?: return null
            "value" set nonNull
        }
        assertNull(maybeBuild(null))
        assertEquals("ready", maybeBuild("ready")?.str("value"))

        // Direct JsonObjectBuilder imperative usage
        val direct = JsonObjectBuilder().apply {
            put("service", "auth")
            "ports[0]" set 443
            putIfNotNull("note", null)
        }.build()
        assertEquals(Json.parseObject("""{"service":"auth","ports":[443]}"""), direct)
    }
}

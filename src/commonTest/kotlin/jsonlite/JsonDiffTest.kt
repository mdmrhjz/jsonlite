package jsonlite

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Contract & fuzz test suite for `JsonDiff` (`INDEX` & linear-space Myers `LCS`) and atomic `applyDiff`:
 * - Structural diffing across `JMap`, `List<JMap>`, root arrays, and arbitrary `Any?` values
 * - Reference DP optimality oracle, >1,000-edit minimal LCS, `matchBy` identity alignment, and seeded fuzzers
 * - Option A negative `INSERTED` indices, all-or-nothing atomicity, isolation, depth-64 handoff, and cycle guards
 */
@Suppress("UNCHECKED_CAST")
class JsonDiffTest {

    private val l0 = """{"a":[1,{"b":[null,"x"]}],"c":{"d":1.5}}"""
    private val smallKeys = listOf("id", "a", "b", "x.y", "[0]", "k k", "")

    private fun assertRoundTrips(a: JMap, b: JMap, label: String) {
        val aJson = a.toJsonString()
        val bJson = b.toJsonString()
        val runs = listOf(
            "LCS+matchBy" to a.diff(b, ListDiffMode.LCS) { it["id"] },
            "LCS" to a.diff(b, ListDiffMode.LCS),
            "INDEX" to a.diff(b)
        )
        for ((name, diffs) in runs) {
            val applied = a.deepCopy().applyDiff(diffs)
            assertEquals(b, applied, "$label [$name] diffs=$diffs")
        }
        assertEquals(aJson, a.toJsonString(), "$label: diff/applyDiff mutated the source")
        assertEquals(bJson, b.toJsonString(), "$label: diff/applyDiff mutated the target")
    }

    private fun smallScalar(r: Random): Any? = when (r.nextInt(5)) {
        0 -> null
        1 -> r.nextBoolean()
        2 -> listOf("a", "b", "c")[r.nextInt(3)]
        else -> r.nextInt(0, 3)
    }

    private fun smallTree(r: Random, depth: Int): Any? {
        val k = r.nextInt(if (depth <= 0) 4 else 8)
        return when {
            k < 4 -> smallScalar(r)
            k < 6 -> ArrayList<Any?>().also { l -> repeat(r.nextInt(0, 5)) { l += smallTree(r, depth - 1) } }
            else -> LinkedHashMap<String, Any?>().also { m ->
                repeat(r.nextInt(0, 4)) { m[smallKeys[r.nextInt(smallKeys.size)]] = smallTree(r, depth - 1) }
            }
        }
    }

    private fun smallRootMap(r: Random): JMMap = LinkedHashMap<String, Any?>().also { m ->
        repeat(r.nextInt(0, 4)) { m[smallKeys[r.nextInt(smallKeys.size)]] = smallTree(r, 3) }
    }

    private fun mutate(x: Any?, r: Random, p: Double): Any? = when (x) {
        is Map<*, *> -> {
            val out = LinkedHashMap<String, Any?>()
            for ((k, v) in x) {
                if (r.nextDouble() < p / 3) continue
                out[k as String] = if (r.nextDouble() < p) mutate(v, r, p) else v
            }
            if (r.nextDouble() < p / 3) out[smallKeys[r.nextInt(smallKeys.size)]] = smallTree(r, 2)
            out
        }
        is List<*> -> {
            val out = ArrayList<Any?>()
            for (v in x) {
                if (r.nextDouble() < p / 3) continue
                if (r.nextDouble() < p / 3) out += smallTree(r, 1)
                out += if (r.nextDouble() < p) mutate(v, r, p) else v
            }
            if (r.nextDouble() < p / 3) out += smallTree(r, 1)
            if (out.size > 1 && r.nextDouble() < p / 4) out.shuffle(r)
            out
        }
        else -> if (r.nextDouble() < p) smallScalar(r) else x
    }

    private fun lcsLength(a: List<Int>, b: List<Int>): Int {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.size - 1 downTo 0) {
            for (j in b.size - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        return dp[0][0]
    }

    @Test
    fun diffKindsAndPaths() {
        val a = Json.parseObject("""{"keep":1,"chg":1,"rm":2,"nul":null,"n":{"x":[1,2],"y":"s"}}""")
        val b = Json.parseObject("""{"keep":1,"chg":2,"add":3,"nul":null,"n":{"x":[1,2,3],"y":"t"}}""")
        val d = a.diff(b)
        assertEquals(5, d.size)
        assertEquals(
            setOf(
                JsonDiff("chg", DiffKind.CHANGED, 1, 2),
                JsonDiff("rm", DiffKind.REMOVED, 2, null),
                JsonDiff("add", DiffKind.ADDED, null, 3),
                JsonDiff("n.x[2]", DiffKind.ADDED, null, 3),
                JsonDiff("n.y", DiffKind.CHANGED, "s", "t")
            ),
            d.toSet()
        )

        val empty = Json.parseObject("{}")
        val withNull = Json.parseObject("""{"a":null}""")
        assertEquals(listOf(JsonDiff("a", DiffKind.REMOVED, null, null)), withNull.diff(empty))
        assertEquals(listOf(JsonDiff("a", DiffKind.ADDED, null, null)), empty.diff(withNull))
        assertEquals(
            listOf(JsonDiff("a", DiffKind.CHANGED, null, 0)),
            withNull.diff(Json.parseObject("""{"a":0}"""))
        )

        for ((l, r) in listOf(
            """{"a":{"x":1}}""" to """{"a":[1]}""",
            """{"a":1}""" to """{"a":"1"}""",
            """{"a":[1]}""" to """{"a":null}"""
        )) {
            val diff = Json.parseObject(l).diff(Json.parseObject(r))
            assertEquals(1, diff.size, "$l -> $r")
            assertEquals(DiffKind.CHANGED, diff[0].kind)
        }
        assertTrue(Json.parseObject(l0).diff(Json.parseObject(l0)).isEmpty())
    }

    @Test
    fun lcsEmitsMinimalInsertedAndRemoved() {
        val l = Json.parseObject("""{"l":[1,2,3]}""")
        assertEquals(
            listOf(JsonDiff("l[1]", DiffKind.INSERTED, null, 9)),
            l.diff(Json.parseObject("""{"l":[1,9,2,3]}"""), ListDiffMode.LCS)
        )
        assertEquals(
            listOf(JsonDiff("l[1]", DiffKind.REMOVED, 2, null)),
            l.diff(Json.parseObject("""{"l":[1,3]}"""), ListDiffMode.LCS)
        )
        assertEquals(
            setOf(
                JsonDiff("l[1]", DiffKind.CHANGED, 2, 9),
                JsonDiff("l[2]", DiffKind.CHANGED, 3, 2),
                JsonDiff("l[3]", DiffKind.ADDED, null, 3)
            ),
            l.diff(Json.parseObject("""{"l":[1,9,2,3]}""")).toSet()
        )

        // Duplicate matchBy keys in the same list align cleanly and round-trip via applyDiff
        val dupBefore: List<JMap> = listOf(
            linkedMapOf("id" to 1, "v" to "a"),
            linkedMapOf("id" to 1, "v" to "b")
        )
        val dupAfter: List<JMap> = listOf(
            linkedMapOf("id" to 1, "v" to "a"),
            linkedMapOf("id" to 1, "v" to "b2"),
            linkedMapOf("id" to 2, "v" to "c")
        )
        val dupDiffs = dupBefore.diff(dupAfter, ListDiffMode.LCS) { it["id"] }
        assertEquals(2, dupDiffs.size, "diffs=$dupDiffs")
        assertEquals(dupAfter, dupBefore.deepCopy().applyDiff(dupDiffs))
    }

    @Test
    fun applyDiffRegressionsAroundRemovedAndShiftedElements() {
        // A removed element at [0] and a nested removal inside the element that shifts into [0].
        assertRoundTrips(
            Json.parseObject("""{"users":[{"id":1,"name":"Temp"},{"id":2,"name":"Ada","roles":["dev","ops"]}]}"""),
            Json.parseObject("""{"users":[{"id":2,"name":"Ada","roles":["dev"]}]}"""),
            "descendant-of-removed"
        )
        assertRoundTrips(
            Json.parseObject("""{"u":[{"id":1},{"id":2,"r":["a","b","c"],"m":{"k":1,"j":2}}]}"""),
            Json.parseObject("""{"u":[{"id":2,"r":["a"],"m":{"k":9}}]}"""),
            "nested list+map under shifted element"
        )
        assertRoundTrips(
            Json.parseObject("""{"u":[{"id":1,"r":[1]},{"id":2,"r":[1,2]},{"id":3,"r":[1,2,3]},{"id":4,"r":[]}]}"""),
            Json.parseObject("""{"u":[{"id":3,"r":[3]},{"id":5,"r":[5]},{"id":4,"r":[4,4]}]}"""),
            "two removals + insertion + nested edits"
        )
        assertRoundTrips(
            Json.parseObject("""{"g":[[1,2],[3,4],[5]]}"""),
            Json.parseObject("""{"g":[[3,4],[5,6]]}"""),
            "lists of lists"
        )
        assertRoundTrips(
            Json.parseObject("""{"l":[1,1,2,1]}"""),
            Json.parseObject("""{"l":[1,2,1,1,3]}"""),
            "duplicates"
        )
        assertRoundTrips(
            Json.parseObject("""{"l":[1,2,3,4]}"""),
            Json.parseObject("""{"l":[2,9,4,5]}"""),
            "interleaved removals and insertions"
        )
        assertRoundTrips(
            Json.parseObject("""{"a":{"b":{"c":[1,2,{"d":[1,2,3]}]}}}"""),
            Json.parseObject("""{"a":{"b":{"c":[{"d":[3]},1]}}}"""),
            "deep nesting"
        )
    }

    @Test
    fun diffApplyDiffFuzzOnStructuredDocuments() {
        val r = seededRng(4)
        repeat(1500) { i ->
            val a = smallRootMap(r)
            val b = if (r.nextInt(4) == 0) smallRootMap(r) else mutate(a.deepCopy(), r, 0.5) as JMap
            assertRoundTrips(a, b, "fuzz#$i")
            assertTrue(a.diff(a.deepCopy()).isEmpty(), "fuzz#$i: diff against an equal copy must be empty")
            assertTrue(a.diff(a.deepCopy(), ListDiffMode.LCS).isEmpty(), "fuzz#$i: LCS diff against an equal copy")
        }
    }

    @Test
    fun diffApplyDiffFuzzOnLargeLists() {
        val r = seededRng(5)
        repeat(40) { i ->
            val base = (0 until r.nextInt(100, 160)).map { r.nextInt(0, 30) }
            val after = mutate(ArrayList<Any?>(base), r, 0.3) as List<*>
            assertRoundTrips(
                linkedMapOf<String, Any?>("l" to ArrayList<Any?>(base)),
                linkedMapOf<String, Any?>("l" to after),
                "large-list fuzz#$i"
            )
        }
    }

    @Test
    fun largeListsStayMinimalAndDoNotSilentlyFallBackToIndexDiff() {
        val items = (0 until 300).map { linkedMapOf<String, Any?>("id" to it, "v" to it) }
        val left = linkedMapOf<String, Any?>("items" to items)
        val rItems = (0 until 300).map { linkedMapOf<String, Any?>("id" to it, "v" to it) }.toMutableList()
        rItems.removeAt(10)
        rItems.add(150, linkedMapOf<String, Any?>("id" to 1000, "v" to 1000))
        rItems.first { it["id"] == 200 }["v"] = -1
        val right = linkedMapOf<String, Any?>("items" to rItems)

        val d = left.diff(right, ListDiffMode.LCS) { it["id"] }
        assertEquals(3, d.size, "one removal + one insertion + one field change expected, got ${d.size}")
        assertEquals(setOf(DiffKind.REMOVED, DiffKind.INSERTED, DiffKind.CHANGED), d.map { it.kind }.toSet())
        val rj = rItems.indexOfFirst { it["id"] == 200 }
        assertTrue(d.any { it.kind == DiffKind.REMOVED && it.path == "items[10]" }, "$d")
        assertTrue(d.any { it.kind == DiffKind.INSERTED && it.path == "items[150]" }, "$d")
        assertTrue(d.any { it.kind == DiffKind.CHANGED && it.path == "items[$rj].v" && it.newValue == -1 }, "$d")
        assertEquals(right, left.deepCopy().applyDiff(d))

        val ints = linkedMapOf<String, Any?>("l" to (0 until 400).toList())
        val ints2 = linkedMapOf<String, Any?>("l" to (0 until 400).toMutableList().apply { add(200, 9999) })
        assertEquals(
            listOf(JsonDiff("l[200]", DiffKind.INSERTED, null, 9999)),
            ints.diff(ints2, ListDiffMode.LCS)
        )
    }

    @Test
    fun diffTreatsNumbersByValue() {
        fun same(a: Any?, b: Any?) {
            val x = linkedMapOf<String, Any?>("a" to a, "l" to listOf(a))
            val y = linkedMapOf<String, Any?>("a" to b, "l" to listOf(b))
            assertTrue(x.diff(y).isEmpty(), "INDEX: $a vs $b")
            assertTrue(x.diff(y, ListDiffMode.LCS).isEmpty(), "LCS: $a vs $b")
            assertTrue(Json.equals(x, y), "Json.equals: $a vs $b")
        }
        same(1, 1L)
        same(1, 1.0)
        same(1L, JsonNumber("1"))
        same(JsonNumber("1.0"), JsonNumber("1.00"))
        same(JsonNumber("1e2"), 100)
        assertEquals(1, Json.parseObject("""{"a":1}""").diff(Json.parseObject("""{"a":2}""")).size)
        assertEquals(1, Json.parseObject("""{"a":1}""").diff(Json.parseObject("""{"a":"1"}""")).size)
    }

    @Test
    fun applyDiffIdentityAndIsolation() {
        val t = Json.parseObject("""{"a":1}""")
        assertSame(t, t.applyDiff(emptyList()))
        assertSame(t, t.applyDiff(listOf(JsonDiff("a", DiffKind.CHANGED, 1, 2))))
        assertEquals(2, t["a"])

        val a = Json.parseObject("""{"k":1}""")
        val b = Json.parseObject("""{"k":1,"n":{"deep":[1]}}""")
        val res = a.deepCopy().applyDiff(a.diff(b))
        (res.pick("n.deep") as MutableList<Any?>).add(2)
        assertEquals(listOf(1), b.pick("n.deep"), "ADDED value leaked a reference into the target")

        val a2 = Json.parseObject("""{"l":[1]}""")
        val b2 = Json.parseObject("""{"l":[{"k":[1]},1]}""")
        val res2 = a2.deepCopy().applyDiff(a2.diff(b2, ListDiffMode.LCS))
        (res2.pick("l[0].k") as MutableList<Any?>).add(2)
        assertEquals(listOf(1), b2.pick("l[0].k"), "INSERTED value leaked a reference into the target")
    }

    @Test
    fun lcsDiffIsOptimalAgainstReferenceDp() {
        val r = seededRng(11)
        repeat(300) { i ->
            val alphabet = listOf(2, 3, 5, 40)[r.nextInt(4)]
            val a = List(r.nextInt(0, 90)) { r.nextInt(alphabet) }
            val b = List(r.nextInt(0, 90)) { r.nextInt(alphabet) }
            val l = lcsLength(a, b)

            val left = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(a))
            val right = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(b))
            val d = left.diff(right, ListDiffMode.LCS)
            val ctx = "case#$i a=$a b=$b"
            assertEquals(a.size - l, d.count { it.kind == DiffKind.REMOVED }, "removals not minimal: $ctx")
            assertEquals(b.size - l, d.count { it.kind == DiffKind.INSERTED }, "insertions not minimal: $ctx")
            assertEquals(0, d.count { it.kind == DiffKind.CHANGED || it.kind == DiffKind.ADDED }, ctx)
            assertEquals(right, left.deepCopy().applyDiff(d), "round trip: $ctx")

            // same alignment when elements are objects matched by id
            val lm = linkedMapOf<String, Any?>("l" to a.map { linkedMapOf<String, Any?>("id" to it, "v" to r.nextInt(3)) })
            val rm = linkedMapOf<String, Any?>("l" to b.map { linkedMapOf<String, Any?>("id" to it, "v" to r.nextInt(3)) })
            val dm = lm.diff(rm, ListDiffMode.LCS) { it["id"] }
            assertEquals(a.size - l, dm.count { it.kind == DiffKind.REMOVED }, "matchBy removals: $ctx")
            assertEquals(b.size - l, dm.count { it.kind == DiffKind.INSERTED }, "matchBy insertions: $ctx")
            assertEquals(rm, lm.deepCopy().applyDiff(dm), "matchBy round trip: $ctx")
        }
    }

    @Test
    fun lcsStaysMinimalForLargeBlockEdits() {
        val left = linkedMapOf<String, Any?>("l" to (0 until 3000).toList())
        val right = linkedMapOf<String, Any?>("l" to (0 until 3000 step 2).toList())
        val d = left.diff(right, ListDiffMode.LCS)
        assertEquals(1500, d.size, "keeping every second element needs exactly 1500 removals, got ${d.size}")
        assertTrue(d.all { it.kind == DiffKind.REMOVED }, "only removals expected")
        assertEquals(right, left.deepCopy().applyDiff(d))
    }

    @Test
    fun unrelatedLargeListsStillRoundTrip() {
        val r = seededRng(12)
        repeat(3) { i ->
            val a = List(1500) { r.nextInt(40) }
            val b = List(1500) { r.nextInt(40) }
            val left = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(a))
            val right = linkedMapOf<String, Any?>("l" to ArrayList<Any?>(b))
            val d = left.diff(right, ListDiffMode.LCS)
            assertEquals(right, left.deepCopy().applyDiff(d), "large random lists #$i")
        }
    }

    @Test
    fun applyDiffIsAllOrNothing() {
        fun fresh() = Json.parseObject("""{"a":1,"b":5,"l":[1,2,3]}""")

        val conflicting = listOf(
            JsonDiff("a", DiffKind.CHANGED, 1, 2),
            JsonDiff("l[1]", DiffKind.REMOVED, 2, null),
            JsonDiff("b.c", DiffKind.ADDED, null, 1) // b is a scalar: path conflict
        )
        val hugePadding = listOf(
            JsonDiff("a", DiffKind.CHANGED, 1, 2),
            JsonDiff("l[5000000]", DiffKind.ADDED, null, 1)
        )
        val badSyntax = listOf(
            JsonDiff("a", DiffKind.CHANGED, 1, 2),
            JsonDiff("x[", DiffKind.ADDED, null, 1)
        )
        for ((name, diffs) in listOf("conflict" to conflicting, "padding" to hugePadding, "syntax" to badSyntax)) {
            val doc = fresh()
            val before = doc.toJsonString()
            expectException("applyDiff with $name") { doc.applyDiff(diffs) }
            assertEquals(before, doc.toJsonString(), "applyDiff ($name) left the document half-patched")
        }
    }

    @Test
    fun rootArrayAndArbitraryValueDiffAndApplyDiffRoundTrip() {
        // 1. Typed List<JMap>.diff + MutableList<JMMap>.applyDiff with JsonScope matchBy
        val beforeNodes: List<JMap> = listOf(
            buildJsonObject { "meta.id" set "n1"; "port" set 8080; "tags" set mutableListOf("a", "b") },
            buildJsonObject { "meta.id" set "n2"; "port" set 8080; "tags" set mutableListOf("c") }
        )
        val afterNodes: List<JMap> = listOf(
            buildJsonObject { "meta.id" set "n0"; "port" set 80; "tags" set mutableListOf("edge") },
            buildJsonObject { "meta.id" set "n1"; "port" set 8443; "tags" set mutableListOf("a") }
        )

        val lcsDiffs = beforeNodes.diff(afterNodes, ListDiffMode.LCS) { it.str("meta.id") }
        assertTrue(lcsDiffs.any { it.path == "[0]" && it.kind == DiffKind.INSERTED })
        assertTrue(lcsDiffs.any { it.path == "[1]" && it.kind == DiffKind.REMOVED })
        assertTrue(lcsDiffs.any { it.path == "[1].port" && it.kind == DiffKind.CHANGED && it.newValue == 8443 })
        assertTrue(lcsDiffs.any { it.path == "[1].tags[1]" && it.kind == DiffKind.REMOVED })

        val patchedNodes = beforeNodes.deepCopy().applyDiff(lcsDiffs)
        assertEquals(afterNodes, patchedNodes)
        assertEquals(8080, beforeNodes[0].int("port")) // source untouched

        val indexDiffs = beforeNodes.diff(afterNodes, ListDiffMode.INDEX)
        assertEquals(afterNodes, beforeNodes.deepCopy().applyDiff(indexDiffs))

        // 2. MutableList<JMMap>.applyDiff rejects non-map root writes & null-padding atomically
        val typedTarget = beforeNodes.deepCopy()
        val typedSnap = typedTarget.toJsonString()
        assertFailsWith<IllegalStateException> {
            typedTarget.applyDiff(listOf(JsonDiff("[-1]", DiffKind.INSERTED, null, "not-a-map")))
        }
        assertFailsWith<IllegalStateException> {
            typedTarget.applyDiff(listOf(JsonDiff("[0]", DiffKind.CHANGED, null, 123)))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            typedTarget.applyDiff(listOf(JsonDiff("[5]", DiffKind.ADDED, null, buildJsonObject { "meta.id" set "gap" })))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            typedTarget.applyDiff(listOf(JsonDiff("[5].port", DiffKind.ADDED, null, 8080)))
        }
        assertFailsWith<IllegalArgumentException> {
            typedTarget.applyDiff(listOf(JsonDiff("key", DiffKind.ADDED, null, 1)))
        }
        assertEquals(typedSnap, typedTarget.toJsonString())

        // 3. Json.diff & Json.applyDiff on scalar arrays and root replacements (path == "")
        val oldTags = Json.parseArray("""["edge", "tls", "v1"]""")
        val newTags = Json.parseArray("""["edge", "mtls", "tls", "v1"]""")
        val tagDiffs = Json.diff(oldTags, newTags, ListDiffMode.LCS)
        assertEquals(listOf(JsonDiff("[1]", DiffKind.INSERTED, null, "mtls")), tagDiffs)
        val patchedTags = Json.applyDiff(oldTags, tagDiffs)
        assertEquals(newTags, patchedTags)
        assertEquals(listOf<Any?>("edge", "tls", "v1"), oldTags) // source untouched

        val scalarDiff = Json.diff(1, 2)
        assertEquals(listOf(JsonDiff("", DiffKind.CHANGED, 1, 2)), scalarDiff)
        assertEquals(2, Json.applyDiff(1, scalarDiff))
        assertTrue(Json.diff(1, JsonNumber("1.00")).isEmpty())

        val typeSwapDiff = Json.diff(mapOf("a" to 1), listOf(1, 2))
        assertEquals(listOf(JsonDiff("", DiffKind.CHANGED, mapOf("a" to 1), listOf(1, 2))), typeSwapDiff)
        assertEquals(listOf<Any?>(1, 2), Json.applyDiff(mapOf("a" to 1), typeSwapDiff))

        assertFailsWith<IllegalArgumentException> {
            Json.applyDiff(1, listOf(JsonDiff("", DiffKind.REMOVED, 1, null)))
        }
        assertFailsWith<IllegalStateException> {
            Json.applyDiff(1, listOf(JsonDiff("a", DiffKind.ADDED, null, 2)))
        }
    }

    @Test
    fun applyDiffInsertedOptionANegativeIndicesAndStrictErrors() {
        // -1 appends, -2 inserts before last, -3 prepends on 2-element list
        val doc = Json.parseObject("""{"items": ["A", "B"], "empty": [], "groups": [{"items": ["x"]}, {"items": ["y"]}], "s": 5}""")

        val d1 = doc.deepCopy().applyDiff(listOf(JsonDiff("items[-1]", DiffKind.INSERTED, null, "C")))
        assertEquals(listOf<Any?>("A", "B", "C"), d1.list("items"))
        assertEquals("C", d1.pick("items[-1]"))

        val d2 = doc.deepCopy().applyDiff(listOf(JsonDiff("items[-2]", DiffKind.INSERTED, null, "X")))
        assertEquals(listOf<Any?>("A", "X", "B"), d2.list("items"))
        assertEquals("X", d2.pick("items[-2]"))

        val d3 = doc.deepCopy().applyDiff(listOf(JsonDiff("items[-3]", DiffKind.INSERTED, null, "Z")))
        assertEquals(listOf<Any?>("Z", "A", "B"), d3.list("items"))
        assertEquals("Z", d3.pick("items[-3]"))

        // -1 on empty list inserts at 0
        val dEmpty = doc.deepCopy().applyDiff(listOf(JsonDiff("empty[-1]", DiffKind.INSERTED, null, "first")))
        assertEquals(listOf<Any?>("first"), dEmpty.list("empty"))

        // Multiple insertions: non-negative ascending first, then negative in caller order
        val dMulti = doc.deepCopy().applyDiff(
            listOf(
                JsonDiff("items[-1]", DiffKind.INSERTED, null, "tail1"),
                JsonDiff("items[0]", DiffKind.INSERTED, null, "head"),
                JsonDiff("items[-1]", DiffKind.INSERTED, null, "tail2")
            )
        )
        assertEquals(listOf<Any?>("head", "A", "B", "tail1", "tail2"), dMulti.list("items"))

        // Intermediate negative index uses existing-element indexing; terminal uses post-insertion indexing
        // Also tests O(1) resolved parent-path bucketing when groups[1] and groups[-1] alias the same list
        val dNested = doc.deepCopy().applyDiff(
            listOf(
                JsonDiff("groups[1].items[0]", DiffKind.INSERTED, null, "pre"),
                JsonDiff("groups[-1].items[-1]", DiffKind.INSERTED, null, "post")
            )
        )
        assertEquals(listOf<Any?>("pre", "y", "post"), dNested.list("groups[1].items"))

        // Strict fail-fast & atomicity on underflow, overflow, missing parent, scalar parent, non-index path
        val snap = doc.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> {
            doc.applyDiff(listOf(JsonDiff("items[-4]", DiffKind.INSERTED, null, "oob")))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            doc.applyDiff(listOf(JsonDiff("items[3]", DiffKind.INSERTED, null, "oob")))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            doc.applyDiff(listOf(JsonDiff("empty[-2]", DiffKind.INSERTED, null, "oob")))
        }
        assertFailsWith<IllegalStateException> {
            doc.applyDiff(listOf(JsonDiff("missing[0]", DiffKind.INSERTED, null, "x")))
        }
        assertFailsWith<IllegalStateException> {
            doc.applyDiff(listOf(JsonDiff("s[0]", DiffKind.INSERTED, null, "x")))
        }
        assertFailsWith<IllegalArgumentException> {
            doc.applyDiff(listOf(JsonDiff("items", DiffKind.INSERTED, null, "x")))
        }
        assertEquals(snap, doc.toJsonString(), "failed INSERTED diffs must leave document untouched")

        // Hand-crafted mixed REMOVED + INSERTED + CHANGED + ADDED batch in scrambled caller order
        val mixedDoc = Json.parseObject(
            """{"items":[{"id":1,"v":"old"},{"id":2,"v":"keep"},{"id":3,"v":"drop"}]}"""
        )
        mixedDoc.applyDiff(
            listOf(
                JsonDiff("items[2].extra", DiffKind.ADDED, null, true),
                JsonDiff("items[1].v", DiffKind.CHANGED, "old", "new"),
                JsonDiff("items[0]", DiffKind.INSERTED, null, buildJsonObject { "id" set 0; "v" set "head" }),
                JsonDiff("items[2]", DiffKind.REMOVED, null, null)
            )
        )
        assertEquals(
            Json.parseObject(
                """{"items":[{"id":0,"v":"head"},{"id":1,"v":"new"},{"id":2,"v":"keep","extra":true}]}"""
            ),
            mixedDoc
        )

        // Overlapping/conflicting targets in one batch: ADDED overwrites, CHANGED creates, depth-1 REMOVED precedes depth-2 CHANGED
        val overlapDoc = Json.parseObject("""{"a":{"b":1,"c":2},"x":10}""")
        overlapDoc.applyDiff(
            listOf(
                JsonDiff("a.b", DiffKind.CHANGED, 1, 99),
                JsonDiff("a", DiffKind.REMOVED, null, null),
                JsonDiff("x", DiffKind.ADDED, null, 20),
                JsonDiff("created", DiffKind.CHANGED, null, "ok")
            )
        )
        assertEquals(Json.parseObject("""{"a":{"b":99},"x":20,"created":"ok"}"""), overlapDoc)

        // Duplicate list-index removals (including positive + negative alias for the same slot) deduplicate to one removal
        val dupRemDoc = Json.parseObject("""{"items":["A","B","C"]}""")
        dupRemDoc.applyDiff(
            listOf(
                JsonDiff("items[0]", DiffKind.REMOVED, "A", null),
                JsonDiff("items[0]", DiffKind.REMOVED, "A", null),
                JsonDiff("items[-3]", DiffKind.REMOVED, "A", null)
            )
        )
        assertEquals(listOf<Any?>("B", "C"), dupRemDoc.list("items"))

        // Non-RandomAccess SequentialOnlyList works in diff (INDEX & LCS) and Json.applyDiff
        val seqBefore = SequentialOnlyList<Any?>(listOf(1, 2, 3))
        val seqAfter = SequentialOnlyList<Any?>(listOf(1, 9, 3, 4))
        val seqIdxDiffs = Json.diff(seqBefore, seqAfter, ListDiffMode.INDEX)
        val seqLcsDiffs = Json.diff(seqBefore, seqAfter, ListDiffMode.LCS)
        assertTrue(Json.equals(seqAfter, Json.applyDiff(seqBefore, seqIdxDiffs)))
        assertTrue(Json.equals(seqAfter, Json.applyDiff(seqBefore, seqLcsDiffs)))
    }

    @Test
    fun hybridDepth64HandoffBoundariesForParseSerializeCopyAndDiff() {
        fun nestedJson(depth: Int, leaf: Int) = "{\"a\":".repeat(depth) + leaf + "}".repeat(depth)
        fun nestedArrJson(depth: Int) = "[".repeat(depth) + "1" + "]".repeat(depth)

        // Exercise exact boundary depths 63 (shallow), 64 (handoff), 65 (iterative), and 128
        for (d in listOf(63, 64, 65, 128)) {
            val raw1 = nestedJson(d, 1)
            val raw2 = nestedJson(d, 2)

            val p1 = Json.parseObject(raw1)
            val p2 = Json.parseObject(raw2)
            assertEquals(raw1, p1.toJsonString(), "compact serialize at depth $d")

            // Pretty-print across the depth-64 handoff must match exact indentation and re-parse losslessly
            val pretty1 = p1.toJsonString(pretty = true, indent = "  ")
            assertEquals(p1, Json.parseObject(pretty1), "pretty round-trip at depth $d")
            val leafLine = pretty1.lines().first { it.trim().startsWith("\"a\": 1") }
            assertEquals(d * 2, leafLine.indexOf('"'), "exact indentation at depth $d")

            // Exact maxDepth boundary at 63/64/65
            assertEquals(raw1, Json.parseObject(raw1, maxDepth = d).toJsonString())
            assertFailsWith<JsonParseException>("maxDepth=${d - 1} must reject depth $d") {
                Json.parseObject(raw1, maxDepth = d - 1)
            }
            assertEquals(nestedArrJson(d), Json.stringify(Json.parseArray(nestedArrJson(d), maxDepth = d)))
            assertFailsWith<JsonParseException> {
                Json.parseArray(nestedArrJson(d), maxDepth = d - 1)
            }

            // DeepCopy across depth 63/64/65
            val copy = p1.deepCopy()
            assertEquals(p1, copy, "deepCopy at depth $d")
            assertTrue(copy !== p1)

            // Diff + applyDiff across depth 63/64/65 (both INDEX and LCS)
            val expectedPath = (1..d).joinToString(".") { "a" }
            val dIdx = p1.diff(p2, ListDiffMode.INDEX)
            val dLcs = p1.diff(p2, ListDiffMode.LCS)
            assertEquals(listOf(JsonDiff(expectedPath, DiffKind.CHANGED, 1, 2)), dIdx, "INDEX diff at depth $d")
            assertEquals(listOf(JsonDiff(expectedPath, DiffKind.CHANGED, 1, 2)), dLcs, "LCS diff at depth $d")
            assertEquals(p2, p1.deepCopy().applyDiff(dLcs), "applyDiff at depth $d")
        }

        // Cross-boundary cycle detection: ancestor at depth 2 referenced at depth 70 (inside iterative phase)
        val root = linkedMapOf<String, Any?>()
        val level2 = linkedMapOf<String, Any?>()
        root["r"] = linkedMapOf<String, Any?>("l2" to level2)
        var cur = level2
        repeat(68) {
            val next = linkedMapOf<String, Any?>()
            cur["n"] = next
            cur = next
        }
        cur["cycleBackToShallow"] = level2

        assertFailsWith<IllegalArgumentException> { root.toJsonString() }
        assertFailsWith<IllegalArgumentException> { root.deepCopy() }

        // Mirror the exact key path down to depth 70 so diff and Json.equals traverse across the depth-64 handoff
        val otherRoot = linkedMapOf<String, Any?>()
        val otherLevel2 = linkedMapOf<String, Any?>()
        otherRoot["r"] = linkedMapOf<String, Any?>("l2" to otherLevel2)
        var otherCur = otherLevel2
        repeat(68) {
            val next = linkedMapOf<String, Any?>()
            otherCur["n"] = next
            otherCur = next
        }
        otherCur["cycleBackToShallow"] = linkedMapOf<String, Any?>("n" to 1)

        assertFailsWith<IllegalArgumentException> { root.diff(otherRoot) }
        assertFailsWith<IllegalArgumentException> { root.diff(otherRoot, ListDiffMode.LCS) }
        assertFailsWith<IllegalArgumentException> { Json.equals(root, otherRoot) }
    }

    @Test
    fun lcsLongIntHashMapHandlesEdgeLongsAndMixedNumericIdentityTypes() {
        // Test 0L, -0.0, Long.MIN_VALUE, Long.MAX_VALUE, Int/Long/Double/JsonNumber equivalence,
        // and strict separation from String "1" and null/Json.key(null)
        val left: List<JMap> = listOf(
            linkedMapOf("id" to 0, "v" to "zero-old"),
            linkedMapOf("id" to Long.MIN_VALUE, "v" to "min-old"),
            linkedMapOf("id" to Long.MAX_VALUE, "v" to "max-old"),
            linkedMapOf("id" to 1, "v" to "one-int"),
            linkedMapOf("id" to "1", "v" to "one-str"),
            linkedMapOf("id" to 1.5, "v" to "frac-old"),
            linkedMapOf("id" to Double.NaN, "v" to "nan-old")
        )
        val right: List<JMap> = listOf(
            linkedMapOf("id" to JsonNumber("-0"), "v" to "zero-new"),
            linkedMapOf("id" to JsonNumber("-9223372036854775808"), "v" to "min-new"),
            linkedMapOf("id" to Long.MAX_VALUE, "v" to "max-new"),
            linkedMapOf("id" to 1.0, "v" to "one-int-new"),
            linkedMapOf("id" to "1", "v" to "one-str-new"),
            linkedMapOf("id" to JsonNumber("1.50"), "v" to "frac-new"),
            linkedMapOf("id" to Float.NaN, "v" to "nan-new")
        )

        val diffs = left.diff(right, ListDiffMode.LCS) { it["id"] }
        // Every single element should match by identity -> 0 REMOVED, 0 INSERTED, only 7 field CHANGED ops on `.v`!
        assertEquals(0, diffs.count { it.kind == DiffKind.REMOVED || it.kind == DiffKind.INSERTED }, "diffs=$diffs")
        assertEquals(7, diffs.size, "diffs=$diffs")
        assertTrue(diffs.all { it.kind == DiffKind.CHANGED && it.path.endsWith(".v") }, "diffs=$diffs")
        assertTrue(Json.equals(right, left.deepCopy().applyDiff(diffs)))

        // Ensure direct Double/Float/Int/Long arrays serialize & diff cleanly including -0.0 and NaN
        val primArrs = linkedMapOf<String, Any?>(
            "ints" to intArrayOf(1, 2, 3),
            "longs" to longArrayOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE),
            "dbls" to doubleArrayOf(-0.0, 0.5, 1.25),
            "flts" to floatArrayOf(-0.0f, 1.5f),
            "bools" to booleanArrayOf(true, false),
            "bytes" to byteArrayOf(-1, 2),
            "shorts" to shortArrayOf(-3, 4),
            "chars" to charArrayOf('A', '"', '\n')
        )
        val serialized = primArrs.toJsonString()
        assertEquals(
            """{"ints":[1,2,3],"longs":[-9223372036854775808,0,9223372036854775807],"dbls":[-0.0,0.5,1.25],"flts":[-0.0,1.5],"bools":[true,false],"bytes":[-1,2],"shorts":[-3,4],"chars":["A","\"","\n"]}""",
            serialized
        )
        assertFailsWith<IllegalArgumentException> { Json.stringify(doubleArrayOf(Double.NaN)) }
        assertFailsWith<IllegalArgumentException> { Json.stringify(floatArrayOf(Float.POSITIVE_INFINITY)) }
    }

    @Test
    fun regressionsPow10SkewedCapacityShallowEqualsAndEqualNestedLists() {
        // 1. POW10_DOUBLE extended to 10^-22..10^22 bit-exactness
        val expSamples = listOf(
            "1e16" to 1e16,
            "1.5e22" to 1.5e22,
            "123456789012345e-22" to 1.23456789012345e-8,
            "9e-22" to 9e-22,
            "-4.25e20" to -4.25e20,
            "1e23" to 1e23,
            "1e-23" to 1e-23
        )
        for ((raw, expected) in expSamples) {
            assertEquals(expected, Json.parseAny(raw), "STANDARD double mismatch for '$raw'")
            assertEquals(JsonNumber(raw), Json.parseAny(raw, EXACT_OPTIONS), "EXACT mismatch for '$raw'")
        }

        // 2. Hybrid shallow Json.equals across depth 63/64/65 and non-String map keys
        for (d in listOf(1, 2, 3, 63, 64, 65, 100)) {
            assertTrue(Json.equals(deepMap(d, 1), deepMap(d, JsonNumber("1.00"))), "equal at depth $d")
            assertFalse(Json.equals(deepMap(d, 1), deepMap(d, 2)), "not equal at depth $d")
            assertTrue(Json.equals(deepList(d, 1), deepList(d, 1L)), "equal list at depth $d")
            assertFalse(Json.equals(deepList(d, 1), deepList(d, "1")), "not equal list at depth $d")
        }
        assertTrue(Json.equals(mapOf<Any?, Any?>(1 to "a", "k" to 2), mapOf<Any?, Any?>(1L to "a", "k" to 2.0)))
        assertFalse(Json.equals(mapOf<Any?, Any?>(1 to "a", 1L to "a"), mapOf<Any?, Any?>(1L to "a", "x" to "b")))

        // 3. Skewed array (huge first element, tiny remaining elements) serializes accurately
        val hugeFirst = linkedMapOf<String, Any?>("blob" to "x".repeat(20_000))
        val skewed = ArrayList<JMap>(501).apply {
            add(hugeFirst)
            repeat(500) { i -> add(linkedMapOf<String, Any?>("id" to i)) }
        }
        val skewedJson = skewed.toJsonString()
        val reparsedSkewed = Json.parseArray(skewedJson)
        assertEquals(501, reparsedSkewed.size)
        assertEquals(20_000, withJson { reparsedSkewed.str("[0].blob")?.length })
        assertEquals(499, withJson { reparsedSkewed.int("[500].id") })

        // 4. LCS diff equal-list fast path preserves exact diffs on equal vs modified nested lists
        val before = buildJsonObject {
            "items" set listOf(
                buildJsonObject { "id" set 1; "tags" set listOf("a", "b"); "codes" set listOf(10, 20) },
                buildJsonObject { "id" set 2; "tags" set listOf("c", "d"); "codes" set listOf(30) }
            )
        }
        val after = buildJsonObject {
            "items" set listOf(
                buildJsonObject { "id" set 1; "tags" set listOf("a", "b"); "codes" set listOf(10L, JsonNumber("20.0")) },
                buildJsonObject { "id" set 2; "tags" set listOf("c", "x", "d"); "codes" set listOf(30) }
            )
        }
        val diffs = before.diff(after, ListDiffMode.LCS) { it["id"] }
        assertEquals(listOf(JsonDiff("items[1].tags[1]", DiffKind.INSERTED, null, "x")), diffs)
        assertTrue(Json.equals(after, before.deepCopy().applyDiff(diffs)))
    }

    @Test
    fun deepStructuresNeverCrashDiffFindAllWalkMergeOrKeyNormalization() {
        if (!TestConfig.RUN_STACK_STRESS) return
        val n = 12_000
        val a = deepMap(n, 1)
        val b = deepMap(n, 2)
        neverErrors("diff of deep maps (INDEX)") { a.diff(b) }
        neverErrors("diff of deep maps (LCS)") { a.diff(b, ListDiffMode.LCS) }
        neverErrors("findAll on a deep map") { a.findAll("a") }
        neverErrors("walk on a deep map") { a.walk().count() }
        neverErrors("mergeWith on deep maps") { a.mergeWith(b) }
        neverErrors("Json.equals on deep maps") { Json.equals(a, b) }

        val la = deepList(n, 1)
        val lb = deepList(n, 2)
        val ra = linkedMapOf<String, Any?>("l" to la)
        val rb = linkedMapOf<String, Any?>("l" to lb)
        neverErrors("diff of deep lists (INDEX)") { ra.diff(rb) }
        neverErrors("diff of deep lists (LCS)") { ra.diff(rb, ListDiffMode.LCS) }
        neverErrors("Json.key on deep list") { Json.key(la) }
        val rows = listOf<JMap>(mapOf("k" to la), mapOf("k" to lb))
        neverErrors("join on a deep key") {
            rows.innerJoin(rows, "k", "k", "r")
        }
    }

    @Test
    fun cyclicStructuresAreRejectedNotRecursedForever() {
        if (!TestConfig.RUN_STACK_STRESS) return
        val a = LinkedHashMap<String, Any?>()
        a["x"] = a
        val b = LinkedHashMap<String, Any?>()
        b["x"] = b
        expectException("diff of two cyclic maps") { a.diff(b) }
        expectException("LCS diff of two cyclic maps") { a.diff(b, ListDiffMode.LCS) }
        expectException("findAll on a cyclic map") { a.findAll("zzz") }
        expectException("walk on a cyclic map") { a.walk().count() }
        expectException("mergeWith on cyclic maps") { a.mergeWith(b) }
        expectException("Json.equals on cyclic maps") { Json.equals(a, b) }
        expectException("Json.key on cyclic map") { Json.key(a) }
        val cycRows = listOf<JMap>(mapOf("k" to a))
        expectException("innerJoin on cyclic key") { cycRows.innerJoin(cycRows, "k", "k", "r") }
        expectException("leftJoin on cyclic key") { cycRows.leftJoin(cycRows, "k", "k", "r") }

        val la = ArrayList<Any?>()
        la.add(la)
        val lb = ArrayList<Any?>()
        lb.add(lb)
        expectException("LCS diff of cyclic lists") { mapOf("l" to la).diff(mapOf("l" to lb), ListDiffMode.LCS) }
        expectException("Json.key on cyclic list") { Json.key(la) }

        val arr = arrayOfNulls<Any?>(1)
        arr[0] = arr
        expectException("serialize a self-containing array") { Json.stringify(arr) }
    }

    @Test
    fun maxTraversalDepth4096IsEnforcedAcrossAllEngines() {
        if (!TestConfig.RUN_STACK_STRESS) return
        val tooDeepA = deepMap(4098, 1)
        val tooDeepB = deepMap(4098, 2)

        assertFailsWith<IllegalArgumentException> { tooDeepA.toJsonString() }
        assertFailsWith<IllegalArgumentException> { tooDeepA.toJsonBytes() }
        assertFailsWith<IllegalArgumentException> { tooDeepA.writeJsonBytesTo { _, _, _ -> } }
        assertFailsWith<IllegalArgumentException> { tooDeepA.deepCopy() }
        assertFailsWith<IllegalArgumentException> { tooDeepA.mergeWith(tooDeepB) }
        assertFailsWith<IllegalArgumentException> { tooDeepA.diff(tooDeepB, ListDiffMode.INDEX) }
        assertFailsWith<IllegalArgumentException> { tooDeepA.diff(tooDeepB, ListDiffMode.LCS) }
        assertFailsWith<IllegalArgumentException> { tooDeepA.walk().count() }
        assertFailsWith<IllegalArgumentException> { tooDeepA.findAll("a") }
        assertFailsWith<IllegalArgumentException> { Json.equals(tooDeepA, tooDeepB) }
        assertFailsWith<IllegalArgumentException> { Json.key(tooDeepA) }
    }
}

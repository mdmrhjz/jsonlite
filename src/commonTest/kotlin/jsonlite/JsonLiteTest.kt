package jsonlite

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Set to false on Kotlin/Native: a stack overflow there aborts the whole test process instead of failing one test.
 * Only the deep/cyclic stress test is affected.
 */
private const val RUN_STACK_STRESS = true

/**
 * Readable example tests for jsonlite (commonTest-safe: kotlin.test + public API only).
 * The fuzzers, oracles and policy-gated suites live in JsonLiteContractTest.
 */
@Suppress("UNCHECKED_CAST")
class JsonLiteTest {

    @Test
    fun parseStandardAndExactNumbers() {
        val raw = """
            {
              "app": "JsonLite",
              "version": 2,
              "bigId": 9000000000,
              "hugeInt": 999999999999999999999999999999,
              "price": 19.95,
              "emoji": "\uD83D\uDE00",
              "note": null
            }
        """.trimIndent()

        val stdObj = Json.parseObject(raw)
        assertEquals(2, stdObj["version"])
        assertEquals(9000000000L, stdObj["bigId"])
        assertEquals(JsonNumber("999999999999999999999999999999"), stdObj["hugeInt"])
        assertEquals(19.95, stdObj["price"])
        assertEquals("\uD83D\uDE00", stdObj["emoji"])

        val exactObj = Json.parseObject(raw, JsonParseOptions(numberMode = NumberMode.EXACT))
        assertEquals(JsonNumber("19.95"), exactObj["price"])
        assertEquals(JsonNumber("19.95"), exactObj.num("price"))
        assertEquals(19.95, exactObj.dbl("price"))
        assertEquals(JsonNumber("999999999999999999999999999999"), exactObj.num("hugeInt"))
    }

    @Test
    fun parseSurrogatesAndValidationErrors() {
        assertFailsWith<JsonParseException> { Json.parseObject("""{"bad": "\uD83D"}""") }
        assertFailsWith<JsonParseException> { Json.parseObject("""{"bad": "\uDE00"}""") }
        assertFailsWith<JsonParseException> { Json.parseObject("""{"bad": "\uD83D\u0041"}""") }

        val lenient = Json.parseObject(
            """{"bad": "\uD83D\u0041"}""",
            JsonParseOptions(strictSurrogates = false)
        )
        assertEquals("\uFFFDA", lenient["bad"])

        val invalidSamples = listOf(
            """{"n": 012}""",
            """{"n": 1.}""",
            """{"n": 1e+}""",
            "{\"s\": \"hello\nworld\"}",
            """{"s": "\u+041"}""",
            """{"a": 1} extra"""
        )
        for (bad in invalidSamples) {
            assertFailsWith<JsonParseException> { Json.parseAny(bad) }
        }

        assertFailsWith<JsonParseException> { Json.parseAny("[[[1]]]", maxDepth = 2) }
    }

    @Test
    fun serializeRoundTripAndEscaping() {
        val payload = linkedMapOf<String, Any?>(
            "service" to "billing",
            "amount" to JsonNumber("1499.99"),
            "traceId" to JsonNumber("123456789012345678901234567890"),
            "enabled" to true,
            "meta" to linkedMapOf("region" to "us-1", "note" to null)
        )

        val pretty = payload.toJsonString(pretty = true, indent = "    ")
        val reparsed = Json.parseObject(pretty, JsonParseOptions(numberMode = NumberMode.EXACT))
        assertEquals(payload, reparsed)

        val escaped = Json.stringify("Quote: \" | Slash: \\ | Tab:\t| Ctrl:\u0007")
        assertEquals("\"Quote: \\\" | Slash: \\\\ | Tab:\\t| Ctrl:\\u0007\"", escaped)

        val arraysDoc = linkedMapOf<String, Any?>(
            "ints" to intArrayOf(10, 20, 30),
            "flags" to booleanArrayOf(true, false),
            "chars" to charArrayOf('A', 'B'),
            "onlyNullKey" to mapOf<String?, Any?>(null to "ignored")
        )
        assertEquals(
            """{"ints":[10,20,30],"flags":[true,false],"chars":["A","B"],"onlyNullKey":{}}""",
            arraysDoc.toJsonString()
        )

        for (badNum in listOf<Any>(Double.NaN, Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> { Json.stringify(badNum) }
        }
    }

    @Test
    fun queryQuotedPathsSlicesAndFindAll() {
        val doc = Json.parseObject(
            """
            {
              "hosts": {
                "192.168.1.1": {"port": 8080, "tag[0]": "primary"},
                "10.0.0.1": {"port": 443}
              },
              "users": [
                {"first.name": "Ada",   "role": "admin", "roles": ["admin", "dev"]},
                {"first.name": "Grace", "role": "staff", "roles": ["ops"]},
                {"first.name": "Linus", "role": "staff", "roles": ["staff"]}
              ],
              "": {"secret": "empty-key-works"}
            }
            """.trimIndent()
        )

        assertEquals(8080, doc.int("""hosts."192.168.1.1".port"""))
        assertEquals(8080, doc.int("hosts['192.168.1.1'].port"))
        assertEquals(8080, doc.int("""hosts["192.168.1.1"].port"""))
        assertEquals(8080, doc.int("""hosts.192\.168\.1\.1.port"""))
        assertEquals("primary", doc.str("""hosts["192.168.1.1"]["tag[0]"]"""))
        assertEquals("empty-key-works", doc.str("\"\".secret"))

        assertEquals(listOf("Ada", "Grace", "Linus"), doc.pick("users[*].\"first.name\""))
        assertEquals(listOf("Ada", "Grace"), doc.pick("users[0..1]['first.name']"))
        assertEquals(listOf("admin", "staff"), doc.pick("users[0,2].role"))
        assertEquals("Grace", doc.pick("users[1..2][0]['first.name']"))

        assertEquals(listOf("admin", "dev"), doc.list("users[0].roles"))
        assertNull(doc.list("users[0].missing"))
        assertNull(doc.list("users[0].role"))
        val allRolesFlat = doc.list("users[*].roles")
            ?.flatMap { (it as? List<*>).orEmpty() }
            .orEmpty()
        assertEquals(listOf("admin", "dev", "ops", "staff"), allRolesFlat)

        val rootList = Json.parseAny("""[{"a.b": "hello", "tags": [1, 2]}]""")
        assertEquals("hello", withJson { rootList.str("[0].\"a.b\"") })
        assertEquals(listOf(1, 2), withJson { rootList.list("[0].tags") })
        assertEquals(3, doc.objs("users").size)
        assertEquals(listOf(8080, 443), doc.findAll("port"))
        assertNull(doc.pick("hosts..port"))
        assertNull(doc.pick("hosts.\"unterminated"))
    }

    @Test
    fun mutateShapeAndDeepCopyIsolation() {
        val config = shape {
            "service" to "gateway"
            """routes."/api/v1.0".timeoutMs""" to 3000
            "routes['/api/v1.0'].methods[0]" to "GET"
            "routes['/api/v1.0'].methods[1]" to "POST"
            "tls.\"min.version\"" to "1.3"
        }

        assertEquals(3000, config.pick("""routes."/api/v1.0".timeoutMs"""))
        assertEquals(listOf("GET", "POST"), config.pick("""routes["/api/v1.0"].methods"""))
        assertEquals("1.3", config.pick("""tls["min.version"]"""))

        val doc: JMMap = LinkedHashMap()
        doc.putAt("tags[0]", "edge")
        doc.putAt("tags[1]", "tls")
        doc.putAt("tags[-1]", "mtls")
        assertEquals(listOf("edge", "mtls"), doc.pick("tags"))

        assertFailsWith<IndexOutOfBoundsException> {
            doc.putAt("tags[-5]", "oops")
        }
        assertEquals("edge", doc.pick("tags[0]"))

        doc.removeAt("tags[0]")
        assertEquals(listOf("mtls"), doc.pick("tags"))

        val base = linkedMapOf<String, Any?>(
            "db" to linkedMapOf("port" to 5432, "replicas" to mutableListOf("r1"))
        )
        val override = linkedMapOf<String, Any?>(
            "db" to linkedMapOf("ssl" to true),
            "extra" to mutableListOf("x1")
        )
        val merged = base.mergeWith(override)
        merged.putAt("db.replicas[0]", "r1-mutated")
        merged.putAt("extra[0]", "x1-mutated")

        assertEquals("r1", base.pick("db.replicas[0]"))
        assertEquals("x1", override.pick("extra[0]"))
    }

    @Test
    fun diffAndApplyDiffRoundTripWithFuzzing() {
        // Regression test: index-0 removal + shifted element inner removal
        val before = Json.parseObject(
            """{"users": [{"id": 1, "name": "Temp"}, {"id": 2, "name": "Ada", "roles": ["dev", "ops"]}]}"""
        )
        val after = Json.parseObject(
            """{"users": [{"id": 2, "name": "Ada", "roles": ["dev"]}]}"""
        )
        val lcsDiffs = before.diff(after, listMode = ListDiffMode.LCS) { it["id"] }
        assertEquals(after, before.deepCopy().applyDiff(lcsDiffs))

        // 500-iteration deterministic fuzz test across LCS + matchBy and INDEX modes
        val rng = Random(42)
        fun randomUsers(): List<JMMap> {
            val ids = (1..7).shuffled(rng).take(rng.nextInt(0, 6))
            return ids.map { uid ->
                linkedMapOf<String, Any?>(
                    "id" to uid,
                    "name" to listOf("Ada", "Bob", "Carl").random(rng),
                    "roles" to listOf("dev", "ops", "qa", "temp").shuffled(rng).take(rng.nextInt(0, 5)),
                    "meta" to listOf("a.b", "c", "d").shuffled(rng).take(rng.nextInt(0, 4))
                        .associateWithTo(LinkedHashMap<String, Any?>()) { rng.nextInt(1, 4) }
                )
            }
        }

        repeat(500) {
            val docA = linkedMapOf<String, Any?>(
                "users" to randomUsers(),
                "tags" to listOf("x", "y", "z", "w").shuffled(rng).take(rng.nextInt(0, 5))
            )
            val docB = linkedMapOf<String, Any?>(
                "users" to randomUsers(),
                "tags" to listOf("x", "y", "z", "w").shuffled(rng).take(rng.nextInt(0, 5))
            )

            val diffsLcs = docA.diff(docB, listMode = ListDiffMode.LCS) { it["id"] }
            assertEquals(docB, docA.deepCopy().applyDiff(diffsLcs), "LCS+matchBy mismatch")

            val diffsIdx = docA.diff(docB, listMode = ListDiffMode.INDEX)
            assertEquals(docB, docA.deepCopy().applyDiff(diffsIdx), "INDEX mismatch")
        }
    }

    // =========================================================================
    // Regressions for fixed bugs (documented behaviour of the current API)
    // =========================================================================

    @Test
    fun negativeZeroUnderflowBomAndExactAccessors() {
        assertEquals("-0", Json.stringify(Json.parseAny("-0")))
        assertTrue(Json.parseAny("1e-999") is JsonNumber, "underflow must fall back to JsonNumber")
        assertTrue(Json.parseAny("1e999") is JsonNumber, "overflow must fall back to JsonNumber")
        assertEquals(1, Json.parseObject("\uFEFF{\"a\":1}")["a"])

        val doc = Json.parseObject("""{"i":2147483648,"big":99999999999999999999,"d":1e20,"half":2.5,"ok":5}""")
        assertNull(doc.int("i"))
        assertEquals(2147483648L, doc.long("i"))
        assertNull(doc.long("big"))
        assertNull(doc.long("d"))
        assertNull(doc.int("half"))
        assertEquals(5, doc.int("ok"))

        assertEquals(5L, mapOf("v" to JsonNumber("5.00")).long("v"))
        assertEquals(100L, mapOf("v" to JsonNumber("1e2")).long("v"))
        assertNull(mapOf("v" to JsonNumber("1.5")).long("v"))
        assertEquals(Long.MAX_VALUE, mapOf("v" to JsonNumber("9223372036854775807")).long("v"))
        assertNull(mapOf("v" to JsonNumber("9223372036854775808")).long("v"))
    }

    @Test
    fun jsonNumberComparisonAndArithmetic() {
        assertTrue(JsonNumber("5").compareTo(JsonNumber("49")) < 0)
        assertTrue(JsonNumber("1e2").numericallyEquals(JsonNumber("100")))
        assertTrue(JsonNumber("1.0") != JsonNumber("1.00"))
        assertTrue((JsonNumber("0.1") + JsonNumber("0.2")).numericallyEquals(JsonNumber("0.3")))
        assertTrue((JsonNumber("1") - JsonNumber("1.5")).numericallyEquals(JsonNumber("-0.5")))
        assertEquals("0", (-JsonNumber("-0")).raw)
        assertFailsWith<IllegalArgumentException> { JsonNumber("1e999999999") + JsonNumber("1") }
    }

    @Test
    fun portableNumberFormatting() {
        for (d in listOf(0.1, 1.0, 1e21, 1e-7, Double.MAX_VALUE, Double.MIN_VALUE)) {
            val s = Json.stringify(d)
            JsonNumber(s)
            assertEquals(d, (Json.parseAny(s) as Number).toDouble(), "Double $d serialized as $s")
        }
        val negZero = (Json.parseAny(Json.stringify(-0.0)) as Number).toDouble()
        assertTrue(negZero == 0.0 && 1.0 / negZero < 0.0, "negative zero must survive serialization")
        assertEquals(9007199254740993L, Json.parseAny("9007199254740993"))
        assertEquals("9007199254740993", Json.stringify(9007199254740993L))
    }

    @Test
    fun putAtIsAtomicStrictAndBounded() {
        val doc = Json.parseObject("""{"a":{},"s":5,"l":[1]}""")
        val before = doc.toJsonString()
        assertFailsWith<IndexOutOfBoundsException> { doc.putAt("a.b.c[-2]", 1) }
        assertFailsWith<IllegalStateException> { doc.putAt("s.x", 1) }
        assertFailsWith<IllegalStateException> { doc.putAt("l.x", 1) }
        assertFailsWith<IllegalArgumentException> { doc.putAt("l[5000000]", 1) }
        assertEquals(before, doc.toJsonString(), "failed writes must leave the document untouched")

        doc.putAt("grid[1][0]", 1)
        assertEquals(listOf<Any?>(null, listOf<Any?>(1)), doc.pick("grid"))
        doc.putAt("l[-1]", 9)
        assertEquals(listOf(9), doc.pick("l"))
    }

    @Test
    fun serializerAndDeepCopyHandleCyclesSharingAndLoneSurrogates() {
        val cyc = LinkedHashMap<String, Any?>()
        cyc["self"] = cyc
        assertFailsWith<IllegalArgumentException> { cyc.toJsonString() }
        assertFailsWith<IllegalArgumentException> { cyc.deepCopy() }

        val shared = arrayListOf<Any?>(1)
        val ok = linkedMapOf<String, Any?>("x" to shared, "y" to shared)
        assertEquals("""{"x":[1],"y":[1]}""", ok.toJsonString())
        val copy = ok.deepCopy()
        (copy["x"] as MutableList<Any?>).add(2)
        assertEquals(listOf(1), copy["y"])

        val lone = charArrayOf('a', Char(0xD83D), 'b').concatToString()
        val out = Json.stringify(lone)
        assertTrue(out.none { it.isSurrogate() }, "lone surrogates must be escaped")
        assertEquals("a\uFFFDb", Json.parseAny(out, JsonParseOptions(strictSurrogates = false)))
        assertEquals("\uD83D\uDE00", Json.parseAny(Json.stringify("\uD83D\uDE00")))
    }

    @Test
    fun diffJoinAndJsonKeyMatchNumbersByValue() {
        val a = Json.parseObject("""{"n":1,"l":[1,2],"m":{"x":[3]}}""")
        val b = linkedMapOf<String, Any?>(
            "n" to 1.0,
            "l" to listOf(1L, JsonNumber("2.00")),
            "m" to linkedMapOf<String, Any?>("x" to listOf(JsonNumber("3e0")))
        )
        assertTrue(a.diff(b).isEmpty())
        assertTrue(a.diff(b, ListDiffMode.LCS).isEmpty())
        assertTrue(Json.equals(a, b))
        assertEquals(1, a.diff(Json.parseObject("""{"n":"1","l":[1,2],"m":{"x":[3]}}""")).size)
        assertEquals(1, a.diff(Json.parseObject("""{"n":true,"l":[1,2],"m":{"x":[3]}}""")).size)

        val lefts = listOf<JMap>(mapOf("k" to 1), mapOf("k" to 1L), mapOf("k" to 1.0))
        val rights = listOf<JMap>(mapOf("k" to JsonNumber("1.00")))
        assertEquals(3, lefts.innerJoin(rights, leftPath = "k", rightPath = "k", asKey = "r").size)
        assertEquals(1, lefts.groupBy { Json.key(it["k"]) }.size)
        assertEquals(1, lefts.distinctBy { Json.key(it["k"]) }.size)

        val collides = listOf<JMap>(mapOf("k" to 1, "r" to 0))
        assertFailsWith<IllegalArgumentException> {
            collides.innerJoin(rights, leftPath = "k", rightPath = "k", asKey = "r")
        }
    }

    @Test
    fun lcsDiffUsesLinearMyersForLargeListsAndStaysMinimal() {
        val left = linkedMapOf<String, Any?>("l" to (0 until 400).toList())
        val right = linkedMapOf<String, Any?>("l" to (0 until 400).toMutableList().apply { add(200, 9999) })
        assertEquals(
            listOf(JsonDiff("l[200]", DiffKind.INSERTED, null, 9999)),
            left.diff(right, ListDiffMode.LCS)
        )

        // every second element removed: 1500 edits, beyond the Myers edit-distance cap of the current version
        val big = linkedMapOf<String, Any?>("l" to (0 until 3000).toList())
        val half = linkedMapOf<String, Any?>("l" to (0 until 3000 step 2).toList())
        val d = big.diff(half, ListDiffMode.LCS)
        assertEquals(1500, d.size, "LCS must stay minimal (1500 removals), got ${d.size}")
        assertTrue(d.all { it.kind == DiffKind.REMOVED })
        assertEquals(half, big.deepCopy().applyDiff(d))
    }

    @Test
    fun parsedDocumentsCanAlwaysBeSerializedAndCopied() {
        fun nested(n: Int) = "{\"a\":".repeat(n) + "1" + "}".repeat(n)
        for (n in listOf(512, 2048, 2049, 2500)) {
            val parsed = try {
                Json.parseAny(nested(n), maxDepth = n)
            } catch (e: JsonParseException) {
                continue
            }
            assertEquals(nested(n), Json.stringify(parsed), "serialize at depth $n")
            assertEquals(nested(n), Json.stringify(Json.copy(parsed)), "deepCopy at depth $n")
        }
    }

    @Test
    fun deepCopyDoesNotShareArraysOrSets() {
        val ints = intArrayOf(1, 2)
        val set = linkedSetOf<Any?>(1, 2)
        val inner = linkedMapOf<String, Any?>("k" to 1)
        val src = linkedMapOf<String, Any?>("ints" to ints, "set" to set, "objs" to arrayOf<Any?>(inner))
        val before = src.toJsonString()
        val copy = src.deepCopy()
        ints[0] = 99
        set.add(3)
        inner["k"] = 2
        assertEquals(before, copy.toJsonString(), "the copy aliases an array, a set or a map inside an array")
    }

    @Test
    fun applyDiffIsAllOrNothing() {
        val doc = Json.parseObject("""{"a":1,"b":5,"l":[1,2,3]}""")
        val before = doc.toJsonString()
        val diffs = listOf(
            JsonDiff("a", DiffKind.CHANGED, 1, 2),
            JsonDiff("l[1]", DiffKind.REMOVED, 2, null),
            JsonDiff("b.c", DiffKind.ADDED, null, 1)
        )
        assertFailsWith<IllegalStateException> { doc.applyDiff(diffs) }
        assertEquals(before, doc.toJsonString(), "applyDiff left the document half-patched")
    }

    @Test
    fun deepAndCyclicStructuresNeverCrashWithAnError() {
        if (!RUN_STACK_STRESS) return
        val n = 12_000
        val a = deepMap(n, 1)
        val b = deepMap(n, 2)
        neverErrors("diff of deep maps") { a.diff(b) }
        neverErrors("LCS diff of deep maps") { a.diff(b, ListDiffMode.LCS) }
        neverErrors("findAll on a deep map") { a.findAll("a") }
        neverErrors("walk on a deep map") { a.walk().count() }
        neverErrors("mergeWith on deep maps") { a.mergeWith(b) }
        neverErrors("Json.equals on deep maps") { Json.equals(a, b) }
        neverErrors("Json.key on deep list") { Json.key(deepList(n, 1)) }

        val c1 = LinkedHashMap<String, Any?>()
        c1["x"] = c1
        val c2 = LinkedHashMap<String, Any?>()
        c2["x"] = c2
        expectException("diff of two cyclic maps") { c1.diff(c2) }
        expectException("findAll on a cyclic map") { c1.findAll("zzz") }
        expectException("walk on a cyclic map") { c1.walk().count() }
        expectException("mergeWith on cyclic maps") { c1.mergeWith(c2) }
        expectException("Json.equals on cyclic maps") { Json.equals(c1, c2) }
        expectException("Json.key on cyclic map") { Json.key(c1) }

        neverErrors("parse 100k-deep arrays with maxDepth = Int.MAX_VALUE") {
            Json.parseAny("[".repeat(100_000) + "]".repeat(100_000), maxDepth = Int.MAX_VALUE)
        }
    }

    // ---- helpers -----------------------------------------------------------

    /** The block must throw an Exception; an Error (stack overflow, OOM) counts as a failure. */
    private fun expectException(what: String, block: () -> Unit): Exception {
        try {
            block()
        } catch (t: Throwable) {
            if (t is Exception) return t
            fail("$what: threw ${t::class.simpleName} (an Error) instead of an Exception")
        }
        fail("$what: expected an exception but none was thrown")
    }

    /** The block may succeed or throw an Exception, but must never die with an Error. */
    private fun neverErrors(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (t !is Exception) fail("$what: threw ${t::class.simpleName} (an Error)")
        }
    }

    private fun deepMap(n: Int, leaf: Any?): JMMap {
        var d: Any? = leaf
        repeat(n) { d = linkedMapOf<String, Any?>("a" to d) }
        return d as JMMap
    }

    private fun deepList(n: Int, leaf: Any?): Any? {
        var d: Any? = leaf
        repeat(n) { d = arrayListOf<Any?>(d) }
        return d
    }

    @Test
    fun parseArrayRootDiffApplyDiffAndStreamingWriteTo() {
        val before = Json.parseArray("""[{"id":1,"port":8080},{"id":2,"port":8080}]""")
        val after = Json.parseArray("""[{"id":1,"port":8443},{"id":3,"port":443}]""")

        val diffs = Json.diff(before, after, ListDiffMode.LCS) { it.int("id") }
        assertEquals(3, diffs.size)
        val patched = Json.applyDiff(before, diffs)
        assertTrue(Json.equals(patched, after))
        assertEquals(8080, withJson { before.int("[0].port") }) // source untouched

        val sb = StringBuilder()
        Json.writeTo(after, sb)
        assertEquals("""[{"id":1,"port":8443},{"id":3,"port":443}]""", sb.toString())

        val key = Json.key(JsonNumber("1.00"))
        assertEquals(Json.key(1), key)
        assertEquals(JsonNumber("1.00"), key.value)
        assertEquals("1.00", key.toString())

        val path = JsonPath.compile("""[0].port""")
        assertEquals(8443, path.int(after))
    }

    @Test
    fun utf8BytesOrNullDynamicPathsAndRootArrayMutation() {
        // 1. Direct UTF-8 ByteArray & pooled-buffer slice parsing
        val wire = """{"hosts":{"192.168.1.1":{"port":8443}},"note":"مرحباً 🚀"}""".encodeToByteArray()
        val parsed = Json.parseObject(wire)
        assertEquals(8443, parsed.int(JsonPath.of("hosts", "192.168.1.1", "port")))
        assertEquals("مرحباً 🚀", parsed.str("note"))

        val pooled = "HDR:".encodeToByteArray() + wire + ":END".encodeToByteArray()
        val fromSlice = Json.parseObject(pooled, offset = 4, length = wire.size)
        assertEquals(parsed, fromSlice)

        // 2. Non-throwing parseObjectOrNull / parseArrayOrNull
        assertNull(Json.parseObjectOrNull("{bad json"))
        assertNull(Json.parseArrayOrNull("""{"not":"an array"}"""))
        assertEquals<List<Any?>?>(listOf(1, 2), Json.parseArrayOrNull("[1,2]".encodeToByteArray()))

        // 3. Safe dynamic path construction (JsonPath.quote / JsonPath.of)
        val dynamicHost = "10.0.0.1"
        val portPath = "hosts.${JsonPath.quote(dynamicHost)}.port"
        parsed.putAt(portPath, 443)
        assertEquals(443, parsed.int(JsonPath.of("hosts", dynamicHost, "port")))

        // 4. Root-array putAt / removeAt on MutableList<JMMap>
        val nodes = mutableListOf(shape { "id" to "n1"; "port" to 8080 })
        nodes.putAt("[0].port", 8443)
        nodes.putAt("[1]", shape { "id" to "n2"; "port" to 443 })
        nodes.removeAt("[0]")
        assertEquals(1, nodes.size)
        assertEquals("n2", nodes[0].str("id"))
    }
}

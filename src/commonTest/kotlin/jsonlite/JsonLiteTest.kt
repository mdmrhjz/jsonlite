package jsonlite

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Readable end-to-end tour tests for `jsonlite` (`commonTest`-safe: `kotlin.test` + public API only).
 *
 * Exhaustive domain contract tests, fuzzers, oracles, and stress tests live in:
 * `JsonParserTest`, `JsonSerializerTest`, `JsonNumberTest`, `JsonPathAndQueryTest`,
 * `JsonMutateAndBuilderTest`, `JsonDiffTest`, and `JsonJoinTest`.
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

        val pretty = payload.toJsonString(JsonSerializeOptions(pretty = true, indent = "    "))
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
            assertFailsWith<JsonSerializeException> { Json.stringify(badNum) }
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
        assertEquals(3, doc.objList("users").size)
        assertEquals(listOf(8080, 443), doc.findAll("port"))
        assertNull(doc.pick("hosts..port"))
        assertNull(doc.pick("hosts.\"unterminated"))
    }

    @Test
    fun mutateBuildJsonObjectAndDeepCopyIsolation() {
        val config = buildJsonObject {
            "service" set "gateway"
            """routes."/api/v1.0".timeoutMs""" set 3000
            "routes['/api/v1.0'].methods[0]" set "GET"
            "routes['/api/v1.0'].methods[1]" set "POST"
            "tls.\"min.version\"" set "1.3"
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
        val nodes = mutableListOf(Json.buildObject { "id" set "n1"; "port" set 8080 })
        nodes.putAt("[0].port", 8443)
        nodes.putAt("[1]", Json.buildObject { put("id", "n2"); put("port", 443) })
        nodes.removeAt("[0]")
        assertEquals(1, nodes.size)
        assertEquals("n2", nodes[0].str("id"))
    }
}

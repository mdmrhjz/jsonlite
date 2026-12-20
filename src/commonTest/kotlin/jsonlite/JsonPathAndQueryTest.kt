package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Contract test suite for path evaluation, compiled `JsonPath`, typed readers, views, and tree walking:
 * - `pick`, `containsPath`, `JsonPath.compile`/`exists`/`quote`/`of`, control-char escaping, and fast-path parity
 * - Strict non-wrapping readers (`str`..`obj`, `Json.str`..`Json.bool`), `*List`, and `*Map` views
 * - Wildcards, slices, multi-indices, non-`RandomAccess` lists, lazy `walk()`, `findAll`/`findAllSeq`, and `withJson`
 */
@Suppress("UNCHECKED_CAST")
class JsonPathAndQueryTest {

    @Test
    fun typedAccessorsNeverWrapOrSaturate() {
        val doc = Json.parseObject(
            """{"i":2147483648,"j":-2147483649,"ok":5,"big":99999999999999999999,"d":1e20,"s":"x","b":true,"n":null}"""
        )
        assertEquals(5, doc.int("ok"))
        assertNull(doc.int("i"), "2147483648 does not fit an Int")
        assertNull(doc.int("j"))
        assertNull(doc.int("big"))
        assertNull(doc.int("d"))
        assertEquals(2147483648L, doc.long("i"))
        assertEquals(-2147483649L, doc.long("j"))
        assertNull(doc.long("big"), "99999999999999999999 does not fit a Long")
        assertNull(doc.long("d"), "1e20 does not fit a Long")

        assertNull(doc.int("s"))
        assertNull(doc.str("ok"))
        assertNull(doc.bool("s"))
        assertEquals(true, doc.bool("b"))
        assertNull(doc.str("n"))
        assertNull(doc.num("s"))
        assertNull(doc.list("s"))
        assertNull(doc.list("n"))
        assertNull(doc.list("missing"))

        assertTrue(doc.num("d")!!.numericallyEquals(JsonNumber("100000000000000000000")))
        assertEquals(JsonNumber("5"), doc.num("ok"))
        assertTrue(doc.num("big")!!.numericallyEquals(JsonNumber("99999999999999999999")))
    }

    @Test
    fun pathReadSemanticsAndFastPathParity() {
        val doc = Json.parseObject("""{"a":[10,20,30,40],"m":[[1,2],[3,4]],"n":null,"e":[],"o":{"k":"v"},"simple":42}""")
        assertEquals(42, doc.pick("simple"))
        assertEquals(42, doc.int("simple"))
        assertNull(doc.pick("missingSimple"))
        assertEquals(40, doc.pick("a[-1]"))
        assertEquals(10, doc.pick("a[-4]"))
        assertNull(doc.pick("a[-5]"))
        assertNull(doc.pick("a[4]"))
        assertEquals(20, doc.pick("a[ 1 ]"))

        assertEquals(listOf(20, 30), doc.pick("a[1..2]"))
        assertEquals(listOf(20, 30), doc.pick("a[1 .. 2]"))
        assertEquals(listOf(10, 20), doc.pick("a[..1]"))
        assertEquals(listOf(30, 40), doc.pick("a[2..]"))
        assertEquals(listOf(30, 40), doc.pick("a[-2..-1]"))
        assertEquals(listOf(20, 30, 40), doc.pick("a[1..99]"))
        assertEquals(emptyList<Any?>(), doc.pick("a[3..1]"))
        assertEquals(emptyList<Any?>(), doc.pick("e[*]"))
        assertEquals(emptyList<Any?>(), doc.pick("e[0..3]"))
        assertEquals(listOf(10, 40), doc.pick("a[0,-1]"))
        assertEquals(listOf(10, 10, 40, 10), doc.pick("a[0, 0, -1, -4]"))
        assertEquals(listOf(10), doc.pick("a[0,99]"))
        assertEquals(listOf(10, 20, 30, 40), doc.pick("a[*]"))
        assertEquals(listOf(3, 4), doc.pick("m[1]"))
        assertEquals(listOf(3, 4), doc.list("m[1]"))
        assertEquals(emptyList<Any?>(), doc.list("e"))
        assertNull(doc.list("o"))
        assertEquals(4, doc.pick("m[1][1]"))

        assertNull(doc.pick("n.x"))
        assertNull(doc.pick("o.k.z"))
        assertNull(doc.pick("a.b"))
        assertNull(doc.pick("o[0]"))
        assertNull(doc.pick("a[*]x"))

        for (p in listOf(
            "", ".", "a.", ".a", "a..b", "a[", "a[0", "a[x]", "a[1.5]", "a]", "a[]", "[", "a['x",
            "a[0]b", "a[0]]", "a[0,]", "a[0..x]"
        )) {
            assertNull(doc.pick(p), "invalid path '$p' must yield null")
        }
    }

    @Test
    fun nestedFastPathMatchesGeneralPathParserOnAllEdgeCases() {
        val doc = Json.parseObject(
            """
            {
              "a": { "b": { "c": [10, { "d": [20, 30] }] } },
              "arr": [[1, 2], [3, 4]]
            }
            """.trimIndent()
        )
        assertEquals(10, doc.int("a.b.c[0]"))
        assertEquals(30, doc.int("a.b.c[-1].d[1]"))
        assertEquals(20, doc.int("a.b.c[ 1 ].d[ 0 ]"))
        assertEquals(4, doc.int("arr[-1][-1]"))
        assertNull(doc.pick("a.b.c[99].d[0]"))
        assertNull(doc.pick("a.b.c[0].d[0]"))

        // Every invalid syntax must return null (never partially match before failing)
        val invalidNested = listOf(
            "a.b.", ".a.b", "a..b", "a.b[", "a.b[]", "a.b[ ]", "a.b[0", "a.b[0]]",
            "a.b[0]c", "a.b[0]1", "a.b[x]", "a.b[1.2]", "a.b[1..2]x", "a.b.[0]"
        )
        for (bad in invalidNested) {
            assertNull(doc.pick(bad), "malformed nested path '$bad' must yield null")
        }

        val rootArr = Json.parseAny("""[{"x": {"y": 7}}]""")
        withJson {
            assertEquals(7, rootArr.int("[0].x.y"))
            assertNull(rootArr.pick("[0].x."))
            assertNull(rootArr.pick("[0]x"))
        }
    }

    @Test
    fun projectionFastPathsDetachTerminalsAndPreserveMultiIndexNulls() {
        val doc = Json.parseObject(
            """
            {
              "items": [null, {"name": "Ada", "tags": ["a"]}, {"name": "Grace", "tags": ["b"]}],
              "nums": [10, null, 30, 40]
            }
            """.trimIndent()
        )
        assertEquals(listOf<Any?>(10, null, 40), doc.pick("nums[0, 1, -1]"))
        assertEquals(listOf<Any?>(null, "Ada", "Grace"), doc.pick("items[*].name"))
        assertEquals(listOf<Any?>(null, "Ada"), doc.pick("items[0..1].name"))
        assertEquals(listOf<Any?>(null, "Grace"), doc.pick("items[0, 2].name"))
        assertEquals(listOf("b"), doc.pick("items[1..2][1].tags"))
        assertEquals(listOf<Any?>(null, 30), doc.pick("nums[1..3][0..1]"))
        assertEquals(listOf<Any?>(10, null, 30, 40), doc.pick("nums[*][*]"))
        assertNull(doc.pick("nums[10..20][0]"))

        // Mutating a returned terminal slice/wildcard must not mutate the source document
        val sliced = doc.pick("nums[0..1]") as MutableList<Any?>
        sliced.add(999)
        assertEquals(4, (doc["nums"] as List<*>).size)

        val wild = doc.pick("nums[*]") as MutableList<Any?>
        wild.add(999)
        assertEquals(4, (doc["nums"] as List<*>).size)
    }

    @Test
    fun projectionsWorkCorrectlyOnNonRandomAccessLists() {
        val items = SequentialOnlyList<Any?>(
            listOf(
                null,
                mapOf("name" to "Ada", "meta" to mapOf("rank" to 1)),
                mapOf("name" to "Grace", "meta" to mapOf("rank" to 2)),
                mapOf("name" to "Linus", "meta" to mapOf("rank" to 3))
            )
        )
        val doc: JMap = mapOf("items" to items)

        assertEquals(listOf<Any?>(null, "Ada", "Grace", "Linus"), doc.pick("items[*].name"))
        assertEquals(listOf<Any?>("Ada", "Grace"), doc.pick("items[1..2].name"))
        assertEquals(listOf<Any?>(null, 1, 2, 3), doc.pick("items[*].meta.rank"))
        assertEquals(listOf<Any?>(2, 3), doc.pick("items[2..3].meta.rank"))
        assertEquals(listOf<Any?>(null, "Linus", "Ada"), doc.pick("items[0, -1, 1].name"))
        assertEquals(listOf<Any?>(null, 3), doc.pick("items[0, 3].meta.rank"))
        assertEquals("Grace", doc.pick("items[1..3][1].name"))
        assertEquals(2, (doc.pick("items[1..2]") as List<*>).size)
        assertEquals(listOf<Any?>("Grace", "Linus"), doc.pick("items[-2..-1].name"))
        assertEquals(listOf<Any?>(null, "Ada"), doc.pick("items[..1].name"))
        assertEquals(listOf<Any?>("Grace", "Linus"), doc.pick("items[2..].name"))
        assertEquals(emptyList<Any?>(), doc.pick("items[3..1].name"))
    }

    @Test
    fun findAllAndWalkSemantics() {
        val d = Json.parseObject("""{"a":{"a":1},"l":[{"a":2},[{"a":3}]],"x":null}""")
        assertEquals(listOf<Any?>(mapOf("a" to 1), 1, 2, 3), d.findAll("a"))
        assertEquals(listOf<Any?>(mapOf("a" to 1), 1, 2, 3), d.findAllSeq("a").toList())
        assertEquals(listOf<Any?>(null), d.findAll("x"))
        assertEquals(emptyList<Any?>(), d.findAll("zzz"))
        assertEquals(emptyList<Any?>(), withJson { (5 as Any?).findAll("a") })

        val nodes = d.walk().toList()
        assertEquals(0, nodes.first().depth)
        assertEquals("", nodes.first().path)
        val leaf3 = nodes.first { it.value == 3 }
        assertEquals("l[1][0].a", leaf3.path)
        assertEquals(3, d.pick(leaf3.path))
    }

    @Test
    fun arbitraryKeysSurvivePathRoundTrips() {
        val r = seededRng(7)
        val parts = listOf(
            ".", "[", "]", "\"", "'", "\\", " ", "a", "0", "*", ",", "..", "\n", "\t", "\u0001",
            "é", "\uD83D\uDE00", "-", "#", "[0]", "\\.", "]]"
        )
        fun key(): String = buildString { repeat(r.nextInt(0, 6)) { append(parts[r.nextInt(parts.size)]) } }

        repeat(600) {
            val k1 = key()
            val k2 = key()
            val ctx = "k1=${Json.stringify(k1)} k2=${Json.stringify(k2)}"
            val before = linkedMapOf<String, Any?>(k1 to arrayListOf<Any?>(LinkedHashMap<String, Any?>()))
            val after = linkedMapOf<String, Any?>(k1 to arrayListOf<Any?>(linkedMapOf<String, Any?>(k2 to 1)))

            val diffs = before.diff(after)
            assertEquals(1, diffs.size, ctx)
            val path = diffs[0].path

            assertEquals(1, after.pick(path), "pick('$path') $ctx")
            val built: JMMap = LinkedHashMap()
            built.putAt(path, 1)
            assertEquals(after, built, "putAt('$path') $ctx")
            val removed = after.deepCopy()
            removed.removeAt(path)
            assertEquals(before, removed, "removeAt('$path') $ctx")
            assertEquals(after, before.deepCopy().applyDiff(diffs), "applyDiff $ctx")
        }
    }

    @Test
    fun pathControlCharactersArePrintableAndRoundTripAcrossAllApis() {
        // Every ASCII control character 0x00..0x1F must escape to printable path text and round-trip cleanly
        for (code in 0x00..0x1F) {
            val key = "k${Char(code)}z"
            val before = linkedMapOf<String, Any?>(key to 1)
            val after = linkedMapOf<String, Any?>(key to 2)
            val diffs = before.diff(after)
            assertEquals(1, diffs.size, "code=$code")
            val path = diffs[0].path
            assertTrue(path.all { it.code >= 0x20 }, "raw control char leaked in diff path for 0x${code.toString(16)}: '$path'")
            assertEquals(2, after.pick(path), "pick failed for 0x${code.toString(16)}: '$path'")
            assertEquals(2, JsonPath.compile(path).int(after), "JsonPath.compile failed for 0x${code.toString(16)}")
            assertEquals(after, before.deepCopy().applyDiff(diffs), "applyDiff failed for 0x${code.toString(16)}")

            val walked = after.walk().first { it.depth == 1 }
            assertEquals(path, walked.path, "walk path must match diff path for 0x${code.toString(16)}")
        }

        // Verify explicit \b, \f, \uXXXX decoding and invalid \u rejection in readQuotedKey
        val special = linkedMapOf<String, Any?>(
            "\u0000" to "nul",
            "\b" to "bs",
            "\u000C" to "ff",
            "a\\b" to "slash",
            "plain.key" to "dot"
        )
        assertEquals("nul", special.str("\"\\u0000\""))
        assertEquals("bs", special.str("\"\\b\""))
        assertEquals("ff", special.str("\"\\f\""))
        assertEquals("slash", special.str("\"a\\\\b\""))
        assertEquals("dot", special.str("\"plain.key\""))
        assertEquals("dot", special.str("plain\\.key"))
        assertNull(special.pick("\"\\u12\""))
        assertNull(special.pick("\"\\u123G\""))

        // Single-quoted key escapes (\', \", \\, \n, \uXXXX), unquoted escaped brackets, and dangling backslash
        val quotedAndUnquoted = linkedMapOf<String, Any?>(
            "a'b" to "sq",
            "a\"b" to "dq",
            "a\\b" to "bs",
            "line\n2" to "nl",
            "A" to "hex",
            "x[0]" to "br"
        )
        assertEquals("sq", quotedAndUnquoted.str("'a\\'b'"))
        assertEquals("sq", quotedAndUnquoted.str("['a\\'b']"))
        assertEquals("dq", quotedAndUnquoted.str("'a\\\"b'"))
        assertEquals("bs", quotedAndUnquoted.str("'a\\\\b'"))
        assertEquals("nl", quotedAndUnquoted.str("'line\\n2'"))
        assertEquals("hex", quotedAndUnquoted.str("'\\u0041'"))
        assertEquals("br", quotedAndUnquoted.str("""x\[0\]"""))
        assertNull(quotedAndUnquoted.pick("a\\"))
        assertFalse(quotedAndUnquoted.containsPath("a\\"))

        // Raw ASCII control characters (< 0x20) are rejected in unquoted keys (must be quoted & escaped)
        for (badRaw in listOf("line\n2", "a\u0000b", "a\tb", "line\\\n2", "a\\b\nc")) {
            assertNull(quotedAndUnquoted.pick(badRaw), "Unquoted control path should return null: ${Json.stringify(badRaw)}")
            assertFalse(quotedAndUnquoted.containsPath(badRaw))
            assertFailsWith<IllegalArgumentException> { JsonPath.compile(badRaw) }
            assertFailsWith<IllegalArgumentException> { LinkedHashMap<String, Any?>().putAt(badRaw, 1) }
        }
    }

    @Test
    fun objAccessorExtractsNestedObjectsCleanlyOnJMapAndJsonScope() {
        val doc = Json.parseObject(
            """
            {
              "": { "secret": 42 },
              "hosts": {
                "192.168.1.1": { "port": 8080, "tls": { "enabled": true } }
              },
              "users": [
                { "id": 1, "name": "Ada" },
                null,
                "not-an-object"
              ],
              "empty": {},
              "arr": [1, 2],
              "scalar": "hello",
              "nil": null
            }
            """.trimIndent()
        )

        // Direct JMap.obj reads: simple, nested, quoted, indexed, empty object
        val host = doc.obj("hosts.\"192.168.1.1\"")
        assertEquals(8080, host?.int("port"))
        assertEquals(true, host?.obj("tls")?.bool("enabled"))
        assertEquals("Ada", doc.obj("users[0]")?.str("name"))
        assertEquals(42, doc.obj("\"\"")?.int("secret"))
        assertEquals(emptyMap<String, Any?>(), doc.obj("empty"))

        // Non-maps, missing paths, wildcards, and empty path "" all return null
        assertNull(doc.obj(""))
        assertNull(doc.obj("missing"))
        assertNull(doc.obj("nil"))
        assertNull(doc.obj("scalar"))
        assertNull(doc.obj("arr"))
        assertNull(doc.obj("users"))
        assertNull(doc.obj("users[1]"))
        assertNull(doc.obj("users[2]"))
        assertNull(doc.obj("users[*]"))
        assertNull(doc.obj("a["))

        // JsonScope (withJson + root array + null receiver)
        val rootArr: Any? = Json.parseAny("""[{"x": 1, "y": 2}, null, 99]""")
        val nullRoot: Any? = null
        withJson {
            assertEquals(1, rootArr.obj("[0]")?.int("x"))
            assertNull(rootArr.obj(""))
            assertNull(rootArr.obj("[1]"))
            assertNull(rootArr.obj("[2]"))
            assertNull(nullRoot.obj("a"))
            assertEquals(8080, (doc as Any?).obj("hosts['192.168.1.1']")?.int("port"))
        }

        // Works seamlessly inside buildJsonObject { } (which implements JsonScope)
        val reshaped = buildJsonObject {
            "hostPort" set doc.obj("hosts['192.168.1.1']")?.int("port")
            "firstUser" set rootArr.obj("[0]")?.int("y")
        }
        assertEquals(8080, reshaped.int("hostPort"))
        assertEquals(2, reshaped.int("firstUser"))
    }

    @Test
    fun typedMapViewsNavigateDictionaryTreesWithZeroCastingAndO1Lookups() {
        val doc = Json.parseObject(
            """
            {
              "services": {
                "auth": {
                  "region": "us-east-1",
                  "env": {
                    "LOG_LEVEL": "INFO",
                    "ISSUER": "https://auth.example.com",
                    "badNull": null,
                    "badNum": 99
                  }
                },
                "billing": {
                  "region": "eu-west-1",
                  "env": {
                    "LOG_LEVEL": "WARN"
                  }
                },
                "meta": "skip-non-object",
                "nil": null
              },
              "quotas": {
                "auth": { "maxRps": 1200 },
                "billing": { "maxRps": 400 }
              },
              "": {
                "inner": { "ok": true }
              }
            }
            """.trimIndent()
        )

        // Nested dictionary traversal (no `as? JMap` or `as? String` casts)
        val collected = ArrayList<String>()
        val quotas = doc.objMap("quotas")
        for ((serviceId, service) in doc.objMap("services")) {
            val maxRps = quotas[serviceId]?.int("maxRps")
            for ((envKey, envVal) in service.strMap("env")) {
                collected += "$serviceId:$envKey($maxRps)=$envVal"
            }
        }
        assertEquals(
            listOf(
                "auth:LOG_LEVEL(1200)=INFO",
                "auth:ISSUER(1200)=https://auth.example.com",
                "billing:LOG_LEVEL(400)=WARN"
            ),
            collected
        )

        // O(1) lookup, containsKey, size, isEmpty, keys, values, entries.contains, equals, hashCode
        val services = doc.objMap("services")
        assertFalse(services.isEmpty())
        assertEquals(2, services.size)
        assertTrue(services.containsKey("auth"))
        assertFalse(services.containsKey("meta"))
        assertFalse(services.containsKey("nil"))
        assertFalse(services.containsKey("missing"))
        assertNull(services["meta"])
        assertEquals(setOf("auth", "billing"), services.keys)

        val authEnv = services["auth"]!!.strMap("env")
        val expectedAuthEnv = mapOf("LOG_LEVEL" to "INFO", "ISSUER" to "https://auth.example.com")
        assertEquals(expectedAuthEnv, authEnv)
        assertEquals(authEnv, expectedAuthEnv)
        assertEquals(expectedAuthEnv.hashCode(), authEnv.hashCode())
        assertTrue(authEnv.entries.contains(expectedAuthEnv.entries.first()))
        assertFalse(authEnv.entries.contains(mapOf("LOG_LEVEL" to "wrong").entries.first()))
        assertEquals(listOf("INFO", "https://auth.example.com"), authEnv.values.toList())
        assertEquals(2, authEnv.values.size)
        assertTrue(authEnv.containsValue("INFO"))
        assertFalse(authEnv.containsValue("MISSING"))
        val tagView = linkedMapOf<String, Any?>("t" to listOf("x", null, "y", "x")).strList("t")
        assertTrue(tagView.contains("y"))
        assertFalse(tagView.contains("z"))
        assertEquals(0, tagView.indexOf("x"))
        assertEquals(2, tagView.lastIndexOf("x"))
        assertEquals(-1, tagView.indexOf("z"))

        // Root map default path "" vs quoted empty key "\"\"" / "''"
        val rootObjs = doc.objMap()
        assertEquals(setOf("services", "quotas", ""), rootObjs.keys)
        assertEquals(rootObjs, doc.objMap(""))
        assertEquals(setOf("inner"), doc.objMap("\"\"").keys)
        assertEquals(setOf("inner"), doc.objMap("''").keys)
        assertEquals(true, doc.objMap("\"\"")["inner"]?.bool("ok"))

        // Lazy short-circuiting via Map.asSequence()
        var visited = 0
        val firstTwo = doc.objMap("services").asSequence()
            .flatMap { (sid, s) ->
                s.strMap("env").asSequence().map { (k, v) ->
                    visited++
                    "$sid:$k=$v"
                }
            }
            .take(2)
            .toList()
        assertEquals(listOf("auth:LOG_LEVEL=INFO", "auth:ISSUER=https://auth.example.com"), firstTwo)
        assertEquals(2, visited)

        // Strict all-fields validation idiom using raw obj() + typed *Map()
        val rawAuthEnv = doc.obj("services.auth.env")!!
        val typedAuthEnv = rawAuthEnv.strMap()
        assertTrue(typedAuthEnv.size != rawAuthEnv.size)
        assertEquals("badNull", rawAuthEnv.keys.first { it !in typedAuthEnv })

        val rawBillingEnv = doc.obj("services.billing.env")!!
        assertEquals(rawBillingEnv.size, rawBillingEnv.strMap().size)
    }

    @Test
    fun allEightTypedMapViewsRespectStrictConversionsAndJsonScope() {
        val doc: JMap = linkedMapOf(
            "ints" to linkedMapOf<Any?, Any?>(
                "a" to 1,
                "b" to 2L,
                "c" to 3.0,
                "d" to JsonNumber("4.00"),
                "e" to JsonNumber("1e2"),
                "negZero" to JsonNumber("-0"),
                "frac" to 1.5,
                "oob" to 2147483648L,
                "str" to "5",
                "nil" to null,
                123 to 99,      // non-String key must be ignored
                null to 88      // null key must be ignored
            ),
            "longs" to linkedMapOf<String, Any?>(
                "max" to Long.MAX_VALUE,
                "min" to JsonNumber("-9223372036854775808"),
                "tooBig" to JsonNumber("9223372036854775808"),
                "frac" to 2.5,
                "ok" to 42
            ),
            "dbls" to linkedMapOf<String, Any?>(
                "a" to 1.5,
                "b" to JsonNumber("2.25"),
                "c" to 3,
                "nan" to Double.NaN,
                "inf" to Double.POSITIVE_INFINITY,
                "bad" to "1.5"
            ),
            "nums" to linkedMapOf<String, Any?>(
                "p1" to JsonNumber("19.95"),
                "p2" to JsonNumber("0.05"),
                "int" to 10,
                "nan" to Double.NaN,
                "bad" to "10"
            ),
            "bools" to linkedMapOf<String, Any?>(
                "on" to true,
                "off" to false,
                "str" to "true",
                "num" to 1,
                "nil" to null
            ),
            "lists" to linkedMapOf<String, Any?>(
                "tags" to listOf("a", "b"),
                "empty" to emptyList<Any?>(),
                "notList" to mapOf("x" to 1),
                "nil" to null
            ),
            "onlyBad" to linkedMapOf<String, Any?>(
                "a" to null,
                "b" to "nope"
            ),
            "arr" to listOf(1, 2, 3)
        )

        assertEquals(
            mapOf("a" to 1, "b" to 2, "c" to 3, "d" to 4, "e" to 100, "negZero" to 0),
            doc.intMap("ints")
        )
        assertEquals(
            mapOf("max" to Long.MAX_VALUE, "min" to Long.MIN_VALUE, "ok" to 42L),
            doc.longMap("longs")
        )
        assertEquals(
            mapOf("a" to 1.5, "b" to 2.25, "c" to 3.0),
            doc.dblMap("dbls")
        )
        val nums = doc.numMap("nums")
        assertEquals(setOf("p1", "p2", "int"), nums.keys)
        assertTrue(nums.values.sum().numericallyEquals(JsonNumber("30")))
        assertEquals(mapOf("on" to true, "off" to false), doc.boolMap("bools"))
        assertEquals(mapOf("tags" to listOf<Any?>("a", "b"), "empty" to emptyList<Any?>()), doc.listMap("lists"))

        // Empty / non-matching / non-map / missing paths
        val emptyInt = doc.intMap("onlyBad")
        assertTrue(emptyInt.isEmpty())
        assertTrue(emptyInt.entries.isEmpty())
        assertEquals(0, emptyInt.size)
        assertEquals(emptyMap<String, Int>(), emptyInt)
        assertEquals(0, emptyInt.hashCode())
        assertEquals(emptyMap<String, Int>(), doc.intMap("arr"))
        assertEquals(emptyMap<String, Int>(), doc.intMap("missing"))
        assertEquals(emptyMap<String, Int>(), doc.intMap("a["))

        // Composition with JMap extensions (Map<String, V> is a JMap)
        assertEquals("""{"on":true,"off":false}""", doc.boolMap("bools").toJsonString())
        assertEquals(mapOf<String, Any?>("on" to true, "off" to false), doc.boolMap("bools").deepCopy())
        assertTrue(doc.boolMap("bools").diff(mapOf("on" to true, "off" to false)).isEmpty())

        // JsonScope (withJson + root array + null receiver + buildJsonObject)
        val rootArr: Any? = Json.parseAny("""[{"a": 1, "b": "x"}, {"k": "v"}]""")
        val nullRoot: Any? = null
        withJson {
            assertEquals(mapOf("a" to 1), rootArr.intMap("[0]"))
            assertEquals(mapOf("b" to "x"), rootArr.strMap("[0]"))
            assertEquals(mapOf("k" to "v"), rootArr.strMap("[1]"))
            assertEquals(emptyMap<String, Int>(), rootArr.intMap())
            assertEquals(emptyMap<String, String>(), nullRoot.strMap())
            assertEquals(emptyMap<String, JMap>(), nullRoot.objMap("a"))
        }

        val reshaped = buildJsonObject {
            "firstCount" set rootArr.intMap("[0]")["a"]
            "flagKeys" set doc.boolMap("bools").keys.toList()
        }
        assertEquals(1, reshaped.int("firstCount"))
        assertEquals(listOf("on", "off"), reshaped.list("flagKeys"))
    }

    @Test
    fun typedScalarListViewsAndJsonScalarConvertersHandleMixedArrays() {
        val exactDoc = Json.parseObject(
            """
            {
              "prices": [10, 19.95, 0.05, null, "bad"],
              "ids": [1, 2.0, 3.00, 1.5, 2147483648, "4", null],
              "longs": [1, 9223372036854775807, 9223372036854775808, 2.5],
              "tags": ["a", null, 1, "b"],
              "flags": [true, false, "true", 1, null],
              "onlyBad": [null, "nope"],
              "": [7, 8]
            }
            """.trimIndent(),
            EXACT_OPTIONS
        )

        // Exact mixed-number array: Int(10) + JsonNumber("19.95") + JsonNumber("0.05")
        val prices = exactDoc.numList("prices")
        assertFalse(prices.isEmpty())
        assertEquals(3, prices.size)
        assertTrue(prices.sum().numericallyEquals(JsonNumber("30")))
        assertEquals(listOf(10.0, 19.95, 0.05), exactDoc.dblList("prices"))

        assertEquals(listOf(1, 2, 3), exactDoc.intList("ids"))
        assertEquals(listOf(1L, Long.MAX_VALUE), exactDoc.longList("longs"))
        assertEquals(listOf("a", "b"), exactDoc.strList("tags"))
        assertEquals(listOf(true, false), exactDoc.boolList("flags"))
        assertEquals(listOf(7, 8), exactDoc.intList("\"\""))
        assertTrue(exactDoc.intList("onlyBad").isEmpty())
        assertEquals(0, exactDoc.intList("onlyBad").size)
        assertEquals(emptyList<Int>(), exactDoc.intList("missing"))

        // Lazy streaming short-circuits without materializing
        assertEquals(listOf("a"), exactDoc.strList("tags").asSequence().take(1).toList())

        // JsonScope parity: default path "" on root arrays (including objList() default)
        val rootNums = Json.parseArray("""[10, 19.95, "skip", 0.05]""", EXACT_OPTIONS)
        val rootObjs = Json.parseArray("""[{"id": 1}, "skip", {"id": 2}]""")
        withJson {
            assertTrue(rootNums.numList().sum().numericallyEquals(JsonNumber("30")))
            assertEquals(listOf(10), rootNums.intList())
            assertEquals(listOf("skip"), rootNums.strList())
            assertEquals(listOf(1, 2), rootObjs.objList().map { it.int("id") })
        }

        // Json.* scalar converters on loose Any? values
        assertEquals("hi", Json.str("hi"))
        assertNull(Json.str(5))
        assertEquals(5, Json.int(JsonNumber("5.00")))
        assertNull(Json.int(2147483648L))
        assertEquals(2147483648L, Json.long(2147483648L))
        assertNull(Json.long(1.5))
        assertEquals(1.5, Json.dbl(JsonNumber("1.5")))
        assertNull(Json.dbl(Double.NaN))
        assertEquals(JsonNumber("10"), Json.num(10))
        assertNull(Json.num(Double.POSITIVE_INFINITY))
        assertEquals(true, Json.bool(true))
        assertNull(Json.bool("true"))
        assertTrue(exactDoc.list("prices")!!.mapNotNull(Json::num).sum().numericallyEquals(JsonNumber("30")))
    }

    @Test
    fun compiledJsonPathEvaluatesAllAccessorsAndValidatesUpfront() {
        val doc = Json.parseObject(
            """
            {
              "hosts": { "192.168.1.1": { "port": 8080, "tls": true, "tags": ["a", "b"], "nums": [1, 2.5] } },
              "items": [{"id": 1}, "skip", {"id": 2}],
              "env": {"A": "1", "B": 2}
            }
            """.trimIndent(),
            EXACT_OPTIONS
        )

        val pPort = JsonPath.compile("""hosts."192.168.1.1".port""")
        val pHost = JsonPath.compile("""hosts['192.168.1.1']""")
        val pTags = JsonPath.compile("""hosts."192.168.1.1".tags""")
        val pNums = JsonPath.compile("""hosts."192.168.1.1".nums""")
        val pItems = JsonPath.compile("items[*]")
        val pEnv = JsonPath.compile("env")

        assertEquals(8080, pPort.int(doc))
        assertEquals(8080L, pPort.long(doc))
        assertEquals(8080.0, pPort.dbl(doc))
        assertEquals(JsonNumber("8080"), pPort.num(doc))
        assertEquals(true, pHost.obj(doc)?.bool("tls"))
        assertEquals(listOf("a", "b"), pTags.strList(doc))
        assertTrue(pNums.numList(doc).sum().numericallyEquals(JsonNumber("3.5")))
        assertEquals(listOf(1, 2), pItems.objList(doc).map { it.int("id") })
        assertEquals(mapOf("A" to "1"), pEnv.strMap(doc))
        assertEquals(mapOf("B" to 2), pEnv.intMap(doc))

        // All remaining compiled JsonPath typed list & map views + root [*] wildcard
        val rich = Json.parseObject(
            """
            {
              "ints": [1, 2.0, "bad"],
              "longs": [10, 9007199254740993],
              "dbls": [1.5, 2],
              "bools": [true, false, "no"],
              "maps": {
                "longs": {"a": 9007199254740993, "bad": "x"},
                "dbls": {"a": 2.5, "bad": null},
                "nums": {"a": 19.95, "b": 0.05},
                "bools": {"ok": true, "no": 1},
                "lists": {"xs": [1, 2], "bad": 3},
                "objs": {"n1": {"id": 1}, "bad": "x"}
              }
            }
            """.trimIndent(),
            EXACT_OPTIONS
        )
        assertEquals(listOf(1, 2), JsonPath.compile("ints").intList(rich))
        assertEquals(listOf(10L, 9007199254740993L), JsonPath.compile("longs").longList(rich))
        assertEquals(listOf(1.5, 2.0), JsonPath.compile("dbls").dblList(rich))
        assertEquals(listOf(true, false), JsonPath.compile("bools").boolList(rich))
        assertEquals(mapOf("a" to 9007199254740993L), JsonPath.compile("maps.longs").longMap(rich))
        assertEquals(mapOf("a" to 2.5), JsonPath.compile("maps.dbls").dblMap(rich))
        assertTrue(JsonPath.compile("maps.nums").numMap(rich).values.sum().numericallyEquals(JsonNumber("20")))
        assertEquals(mapOf("ok" to true), JsonPath.compile("maps.bools").boolMap(rich))
        assertEquals(mapOf("xs" to listOf<Any?>(1, 2)), JsonPath.compile("maps.lists").listMap(rich))
        assertEquals(1, JsonPath.compile("maps.objs").objMap(rich)["n1"]?.int("id"))
        val rootArr = Json.parseArray("""[{"id":10},"skip",{"id":20}]""")
        assertEquals(listOf(10, 20), JsonPath.compile("[*]").objList(rootArr).map { it.int("id") })

        assertEquals(pPort, JsonPath.compile("""hosts."192.168.1.1".port"""))
        assertEquals(pPort.hashCode(), JsonPath.compile("""hosts."192.168.1.1".port""").hashCode())
        assertEquals("""hosts."192.168.1.1".port""", pPort.toString())

        assertFailsWith<IllegalArgumentException> { JsonPath.compile("") }
        assertFailsWith<IllegalArgumentException> { JsonPath.compile("a[") }
        assertFailsWith<IllegalArgumentException> { JsonPath.compile("a.") }
    }

    @Test
    fun jsonPathQuoteAndOfPreventPathInjectionAndRoundTrip() {
        // Simple keys return the exact same String instance (zero allocation)
        val simple = "hostName_1"
        assertSame(simple, JsonPath.quote(simple))
        assertSame(simple, JsonPath.of(simple))

        // Special keys are quoted and escaped identically to diff/walk paths
        assertEquals("\"\"", JsonPath.quote(""))
        assertEquals("\"192.168.1.1\"", JsonPath.quote("192.168.1.1"))
        assertEquals("\"a\\\"b\\\\c\\nd\"", JsonPath.quote("a\"b\\c\nd"))
        assertEquals("\"k\\u0000z\"", JsonPath.quote("k\u0000z"))

        assertEquals("""hosts."192.168.1.1".ports[0]""", JsonPath.of("hosts", "192.168.1.1", "ports", 0))
        assertEquals("""[0]."a.b"[-1]""", JsonPath.of(0, "a.b", -1))
        assertEquals("[2]", JsonPath.of(2))

        // Injection-resistant round-trip: malicious runtime key cannot escape into sibling path
        val hostileKey = """192.168.1.1"].admin."x"""
        val dynamicPath = JsonPath.of("hosts", hostileKey, "ports", 0)
        val doc: JMMap = LinkedHashMap()
        doc.putAt(dynamicPath, 8443)
        assertEquals(8443, doc.int(dynamicPath))
        assertEquals(8443, JsonPath.compile(dynamicPath).int(doc))
        assertNull(doc.pick("hosts.\"192.168.1.1\""))

        doc.removeAt(dynamicPath)
        assertEquals(emptyList<Any?>(), doc.list(JsonPath.of("hosts", hostileKey, "ports")))

        // Invalid JsonPath.of arguments throw IllegalArgumentException
        assertFailsWith<IllegalArgumentException> { JsonPath.of() }
        assertFailsWith<IllegalArgumentException> { JsonPath.of("a", 1L) }
        assertFailsWith<IllegalArgumentException> { JsonPath.of("a", true) }
    }

    @Test
    fun iterativeEvalStepsNeverOverflowsOnDeepOrWildcardPaths() {
        if (!TestConfig.RUN_STACK_STRESS) return

        // 1. 2,500-deep quoted path (forces evalSteps instead of walkSimpleNestedPath)
        val deep = deepMap(2_500, 99)
        val root = linkedMapOf<String, Any?>("x.y" to deep)
        val deepPath = "\"x.y\"" + ".a".repeat(2_500)
        assertEquals(99, root.int(deepPath))

        // 2. Hostile chained wildcard path: 10,000 consecutive [*] steps
        val doc = linkedMapOf<String, Any?>("a" to listOf(1, 2))
        val wildcardPath = "a" + "[*]".repeat(10_000)
        assertEquals(listOf<Any?>(1, 2), doc.pick(wildcardPath))

        // 3. Chained slices never nest subList wrappers
        val slicePath = "a" + "[0..1]".repeat(10_000)
        assertEquals(listOf<Any?>(1, 2), doc.pick(slicePath))
    }

    @Test
    fun walkSkipsNullKeysAndEnginesStreamNonRandomAccessLists() {
        val mapWithNullKey = linkedMapOf<Any?, Any?>(null to "drop", "ok" to 1)
        val walked = withJson { mapWithNullKey.walk().toList() }
        assertEquals(listOf("", "ok"), walked.map { it.path })

        val seqList = SequentialOnlyList<Any?>(listOf(mapOf("id" to 1), "skip", mapOf("id" to 2)))
        val doc: JMap = mapOf("items" to seqList)
        assertEquals(listOf(1, 2), doc.objList("items").asSequence().map { it.int("id") }.toList())
        assertEquals("""{"items":[{"id":1},"skip",{"id":2}]}""", doc.toJsonString())
        assertTrue(Json.equals(doc, doc.deepCopy()))
        assertEquals(Json.key(doc), Json.key(doc.deepCopy()))
        assertEquals(listOf<Any?>(1, 2), doc.findAll("id"))
        assertTrue(doc.walk().any { it.path == "items[2].id" && it.value == 2 })
    }

    @Test
    fun numViewsMatchEvalNumAndDirectViewIteratorContracts() {
        // 1. numMap / numList membership & size checks match evalNum exactly (including NaN/Inf and huge Number)
        class HugeCustomNumber(private val text: String) : Number() {
            override fun toByte(): Byte = 0
            override fun toDouble(): Double = Double.POSITIVE_INFINITY
            override fun toFloat(): Float = Float.POSITIVE_INFINITY
            override fun toInt(): Int = 0
            override fun toLong(): Long = 0L
            override fun toShort(): Short = 0
            override fun toString(): String = text
        }
        val huge = HugeCustomNumber("1E+400")
        val rawMap = linkedMapOf<String, Any?>(
            "int" to 1,
            "long" to 2L,
            "dbl" to 3.5,
            "num" to JsonNumber("4.25"),
            "nan" to Double.NaN,
            "inf" to Float.POSITIVE_INFINITY,
            "str" to "5",
            "nil" to null
        )
        if ((huge as Any) is Number) rawMap["huge"] = huge

        val doc: JMap = mapOf(
            "m" to rawMap,
            "badList" to listOf(Double.NaN, Float.NEGATIVE_INFINITY, "nope", null),
            "goodList" to listOf(Double.NaN, 42, JsonNumber("1.5"))
        )
        val nm = doc.numMap("m")
        assertFalse(nm.isEmpty())
        assertTrue(nm.containsKey("int"))
        assertTrue(nm.containsKey("dbl"))
        assertTrue(nm.containsKey("num"))
        assertFalse(nm.containsKey("nan"))
        assertFalse(nm.containsKey("inf"))
        assertFalse(nm.containsKey("str"))
        assertFalse(nm.containsKey("nil"))
        val expectedCount = if ((huge as Any) is Number) 5 else 4
        if ((huge as Any) is Number) {
            assertTrue(nm.containsKey("huge"))
            assertEquals(JsonNumber("1E+400"), nm["huge"])
        }
        assertEquals(expectedCount, nm.size)
        assertTrue(doc.numList("badList").isEmpty())
        assertFalse(doc.numList("goodList").isEmpty())
        assertEquals(2, doc.numList("goodList").size)

        // 2. Direct view Iterator contracts (next without hasNext, repeated hasNext, NoSuchElementException)
        val viewDoc: JMap = linkedMapOf(
            "raObjs" to listOf(null, mapOf("id" to 1), "skip", mapOf("id" to 2)),
            "seqObjs" to SequentialOnlyList<Any?>(listOf("skip", mapOf("id" to 3))),
            "raInts" to listOf(null, 10, "x", 20),
            "seqInts" to SequentialOnlyList<Any?>(listOf("x", 30)),
            "dict" to linkedMapOf("a" to 1, "bad" to "no", "b" to 2)
        )

        fun <T> verifyIterator(it: Iterator<T>, expected: List<T>) {
            val got = ArrayList<T>()
            if (expected.isNotEmpty()) {
                got += it.next()
            }
            while (it.hasNext()) {
                assertTrue(it.hasNext())
                got += it.next()
            }
            assertFalse(it.hasNext())
            assertFailsWith<NoSuchElementException> { it.next() }
            assertEquals(expected, got)
        }

        verifyIterator(viewDoc.objList("raObjs").iterator(), listOf(mapOf("id" to 1), mapOf("id" to 2)))
        verifyIterator(viewDoc.objList("seqObjs").iterator(), listOf(mapOf("id" to 3)))
        verifyIterator(viewDoc.intList("raInts").iterator(), listOf(10, 20))
        verifyIterator(viewDoc.intList("seqInts").iterator(), listOf(30))
        verifyIterator(viewDoc.intMap("dict").entries.iterator().let { eIt ->
            object : Iterator<Pair<String, Int>> {
                override fun hasNext() = eIt.hasNext()
                override fun next() = eIt.next().let { it.key to it.value }
            }
        }, listOf("a" to 1, "b" to 2))
    }

    @Test
    fun containsPathAndJsonPathExistsDistinguishMissingFromExplicitNull() {
        val doc = Json.parseObject(
            """
            {
              "": null,
              "presentNull": null,
              "a": {
                "b": null,
                "c": 42
              },
              "hosts": {
                "192.168.1.1": { "port": null }
              },
              "arr": [null, { "x": null }, { "y": 1 }],
              "empty": []
            }
            """.trimIndent()
        )

        // Simple keys: explicit null vs missing
        assertTrue(doc.containsPath("presentNull"))
        assertNull(doc.pick("presentNull"))
        assertFalse(doc.containsPath("absent"))
        assertFalse(doc.containsPath(""))
        assertTrue(doc.containsPath("\"\""))
        assertTrue(doc.containsPath("''"))

        // Nested keys & quoted keys
        assertTrue(doc.containsPath("a.b"))
        assertTrue(doc.containsPath("a.c"))
        assertFalse(doc.containsPath("a.missing"))
        assertFalse(doc.containsPath("a.b.deeper"))
        assertTrue(doc.containsPath("""hosts."192.168.1.1".port"""))
        assertFalse(doc.containsPath("""hosts."192.168.1.1".missing"""))

        // Array slots (including explicit null elements and negative indices)
        assertTrue(doc.containsPath("arr[0]"))
        assertNull(doc.pick("arr[0]"))
        assertTrue(doc.containsPath("arr[1].x"))
        assertFalse(doc.containsPath("arr[1].y"))
        assertTrue(doc.containsPath("arr[-1].y"))
        assertTrue(doc.containsPath("arr[-3]"))
        assertFalse(doc.containsPath("arr[3]"))
        assertFalse(doc.containsPath("arr[-4]"))
        assertFalse(doc.containsPath("empty[0]"))

        // Wildcards, slices, and multi-indices
        assertTrue(doc.containsPath("arr[*]"))
        assertFalse(doc.containsPath("empty[*]"))
        assertTrue(doc.containsPath("arr[*].x"))
        assertTrue(doc.containsPath("arr[*].y"))
        assertFalse(doc.containsPath("arr[*].nope"))
        assertTrue(doc.containsPath("arr[0..1].x"))
        assertFalse(doc.containsPath("arr[0..1].y"))
        assertTrue(doc.containsPath("arr[1, 2].x"))
        assertFalse(doc.containsPath("arr[0, 2].x"))

        // Empty slice chaining & non-Key follow-up parity with pick()/evalSteps
        assertFalse(doc.containsPath("arr[3..1][0]"))
        assertFalse(doc.containsPath("arr[3..1][*]"))
        val matrixDoc = Json.parseObject("""{"nums": [10, null, 30], "matrix": [[], [1]]}""")
        assertEquals(listOf<Any?>(10, null, 30), matrixDoc.pick("nums[*][*]"))
        assertTrue(matrixDoc.containsPath("nums[*][*]"))
        assertEquals(emptyList<Any?>(), matrixDoc.pick("matrix[*][0]"))
        assertTrue(matrixDoc.containsPath("matrix[*][0]"))
        assertTrue(JsonPath.compile("nums[*][*]").exists(matrixDoc))
        assertTrue(JsonPath.compile("matrix[*][0]").exists(matrixDoc))

        // Malformed paths return false
        assertFalse(doc.containsPath("a."))
        assertFalse(doc.containsPath(".a"))
        assertFalse(doc.containsPath("arr["))
        assertFalse(doc.containsPath("arr[abc]"))

        // Compiled JsonPath.exists matches JMap.containsPath
        val paths = listOf(
            "presentNull", "absent", "\"\"", "a.b", "a.missing",
            """hosts."192.168.1.1".port""", "arr[0]", "arr[3]",
            "arr[*].x", "arr[*].nope", "arr[0..1].y", "arr[1, 2].x"
        )
        for (p in paths) {
            val compiled = JsonPath.compile(p)
            assertEquals(doc.containsPath(p), compiled.exists(doc), "JsonPath.exists mismatch for '$p'")
        }
        assertFalse(JsonPath.compile("a").exists(null))

        // containsPath on non-RandomAccess SequentialOnlyList (slice, multi-index, wildcard) & multi-level backtracking
        val seqArr = SequentialOnlyList<Any?>(
            listOf(
                mapOf("b" to SequentialOnlyList<Any?>(listOf(mapOf("other" to 1)))),
                mapOf("b" to SequentialOnlyList<Any?>(listOf(mapOf("other" to 2), mapOf("c" to null))))
            )
        )
        val seqDoc: JMap = mapOf("a" to seqArr)
        assertTrue(seqDoc.containsPath("a[*].b[*].c")) // backtracks from a[0].b to a[1].b[1].c (explicit null)
        assertFalse(seqDoc.containsPath("a[*].b[*].missing"))
        assertTrue(seqDoc.containsPath("a[0..1].b[1].c"))
        assertFalse(seqDoc.containsPath("a[0..0].b[*].c"))
        assertTrue(seqDoc.containsPath("a[0, -1].b[-1].c"))
        assertFalse(seqDoc.containsPath("a[1..0].b[*].c"))
        assertTrue(JsonPath.compile("a[*].b[*].c").exists(seqDoc))

        // JsonScope.containsPath on root array and null
        val rootArr = Json.parseArray("""[null, {"k": null}]""")
        withJson {
            assertTrue(rootArr.containsPath("[0]"))
            assertTrue(rootArr.containsPath("[1].k"))
            assertFalse(rootArr.containsPath("[1].missing"))
            assertFalse(rootArr.containsPath("[2]"))
            assertFalse((null as Any?).containsPath("a"))
        }
    }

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
        assertEquals(emptyList(), doc.objList("depts[*].employees[*]"))

        // Flatten across nested arrays lazily using standard Kotlin flatMap
        var visited = 0
        val leads = doc.objList("depts").asSequence()
            .flatMap { it.objList("employees").asSequence() }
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
        val mixedObjs = doc.objList("mixed")
        assertFalse(mixedObjs.isEmpty())
        assertEquals(2, mixedObjs.size)
        assertEquals(1, mixedObjs[0].int("id"))
        assertEquals(2, mixedObjs[1].int("id"))
        assertEquals(listOf(1, 2), mixedObjs.asSequence().map { it.int("id") }.toList())
        assertFailsWith<IndexOutOfBoundsException> { mixedObjs[-1] }
        assertFailsWith<IndexOutOfBoundsException> { mixedObjs[2] }
        assertFailsWith<IndexOutOfBoundsException> { doc.objList("depts")[-1] }
        assertFailsWith<IndexOutOfBoundsException> { doc.objList("depts")[2] }

        val nonMapOnly = mapOf<String, Any?>("onlyScalars" to listOf(1, "two", null, true))
        assertTrue(nonMapOnly.objList("onlyScalars").isEmpty())
        assertEquals(0, nonMapOnly.objList("onlyScalars").size)

        // Root list "" / "[*]" / slices and simple wildcard "depts[*]" fast paths
        val rootList = Json.parseAny("""[{"id":10},{"id":20}]""")
        withJson {
            assertEquals(listOf(10, 20), rootList.objList("").map { it.int("id") })
            assertEquals(listOf(10, 20), rootList.objList("").asSequence().map { it.int("id") }.toList())
            assertEquals(listOf(10, 20), rootList.objList("[*]").map { it.int("id") })
            assertEquals(listOf(10), rootList.objList("[0..0]").map { it.int("id") })
            assertEquals(listOf(20, 10), rootList.objList("[1, 0]").map { it.int("id") })
        }
        assertEquals(2, doc.objList("depts[*]").size)
        assertEquals(emptyList(), doc.objList(""))
        assertEquals(emptyList(), doc.objList("missing"))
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

        // Direct Iterator contract + re-iterability + explicit null values in findAllSeq & findAll
        val nullMatchDoc = Json.parseObject("""{"x":null,"items":[0,1,{"x":null},{"x":42}]}""")
        val walkSeq = nullMatchDoc.walk()
        val wIt = walkSeq.iterator()
        val rootNode = wIt.next() // next() without calling hasNext() first
        assertEquals(0, rootNode.depth)
        assertNull(rootNode.index)
        val rest = ArrayList<JsonNode>()
        while (wIt.hasNext()) {
            assertTrue(wIt.hasNext())
            rest += wIt.next()
        }
        assertFalse(wIt.hasNext())
        assertFailsWith<NoSuchElementException> { wIt.next() }
        assertEquals(walkSeq.map { it.path }.toList(), (listOf(rootNode) + rest).map { it.path })

        val findSeq = nullMatchDoc.findAllSeq("x")
        val fIt = findSeq.iterator()
        assertNull(fIt.next()) // explicit null via next() without hasNext()
        assertTrue(fIt.hasNext())
        assertNull(fIt.next())
        assertTrue(fIt.hasNext())
        assertEquals(42, fIt.next())
        assertFalse(fIt.hasNext())
        assertFailsWith<NoSuchElementException> { fIt.next() }
        assertEquals(listOf<Any?>(null, null, 42), nullMatchDoc.findAll("x"))
        assertEquals(listOf<Any?>(null, null, 42), findSeq.toList())

        // Lazy walk().first() and findAllSeq().first() stop before descending into a cyclic child
        val cyc = LinkedHashMap<String, Any?>()
        cyc["self"] = cyc
        assertEquals("", cyc.walk().first().path)
        assertSame(cyc, cyc.findAllSeq("self").first())
    }
}

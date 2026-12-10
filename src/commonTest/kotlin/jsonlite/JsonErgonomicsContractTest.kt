package jsonlite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract test suite for ergonomic additions:
 * - `JMap.containsPath`, `JsonScope.containsPath`, and `JsonPath.exists`
 * - Compiled `JsonPath` overloads on `JMMap.putAt`/`removeAt`, `MutableList<JMMap>.putAt`/`removeAt`, and `shape`
 * - Deterministic `sortKeys = true` across shallow, deep (`>= 64`), pretty, and streaming `Appendable` paths
 * - Lazy NDJSON / JSON Lines parsing (`Json.parseLines`, `Json.parseObjectLines`) and serialization (`toJsonLines`, `writeJsonLinesTo`)
 */
class JsonErgonomicsContractTest {

    private class CountingAppendable : Appendable {
        val sb = StringBuilder()
        override fun append(value: Char): Appendable {
            sb.append(value)
            return this
        }

        override fun append(value: CharSequence?): Appendable {
            sb.append(value)
            return this
        }

        override fun append(value: CharSequence?, startIndex: Int, endIndex: Int): Appendable {
            sb.append(value, startIndex, endIndex)
            return this
        }

        override fun toString(): String = sb.toString()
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
    fun compiledJsonPathWorksInPutAtRemoveAtAndShape() {
        val hostPort = JsonPath.compile("""hosts."192.168.1.1".port""")
        val firstTag = JsonPath.compile("tags[0]")
        val lastTag = JsonPath.compile("tags[-1]")
        val simpleKey = JsonPath.compile("service")
        val wildcard = JsonPath.compile("tags[*]")
        val rootIdx = JsonPath.compile("[0].port")
        val rootElem = JsonPath.compile("[1]")

        // 1. shape { } with compiled JsonPath
        val sharedList = mutableListOf("a", "b")
        val doc = shape(deepCopy = true) {
            simpleKey to "gateway"
            hostPort to 8080
            firstTag to "edge"
            JsonPath.compile("optional") toIfNotNull null
            JsonPath.compile("copied") to sharedList
        }
        sharedList.add("mutated")
        assertEquals("gateway", doc.str("service"))
        assertEquals(8080, hostPort.int(doc))
        assertEquals(listOf("edge"), doc.strList("tags"))
        assertFalse(doc.containsPath("optional"))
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
        val nodes = mutableListOf(shape { "id" to "n1"; "port" to 8080 })
        nodes.putAt(rootIdx, 9443)
        nodes.putAt(rootElem, shape { "id" to "n2"; "port" to 443 })
        assertEquals(9443, nodes[0].int("port"))
        assertEquals("n2", nodes[1].str("id"))

        // Rejects non-map root write, null-padding gap, and key-leading paths on MutableList<JMMap>
        assertFailsWith<IllegalStateException> { nodes.putAt(rootElem, "not-a-map") }
        assertFailsWith<IndexOutOfBoundsException> { nodes.putAt(JsonPath.compile("[5]"), shape { "id" to "n5" }) }
        assertFailsWith<IllegalArgumentException> { nodes.putAt(simpleKey, "x") }
        assertFailsWith<IllegalArgumentException> { nodes.removeAt(simpleKey) }
        assertFailsWith<IllegalArgumentException> { nodes.removeAt(wildcard) }

        nodes.removeAt(JsonPath.compile("[-1]"))
        assertEquals(1, nodes.size)
        nodes.removeAt(rootIdx)
        assertFalse(nodes[0].containsPath("port"))
    }

    @Test
    fun sortKeysProducesDeterministicOrderAcrossShallowDeepPrettyAndStreaming() {
        val unsorted: JMMap = linkedMapOf(
            "z" to 1,
            "a" to linkedMapOf("d" to 4, "b" to 2, "c" to 3),
            "m" to listOf(linkedMapOf("y" to true, "x" to false))
        )

        // Default sortKeys = false preserves insertion order
        assertEquals(
            """{"z":1,"a":{"d":4,"b":2,"c":3},"m":[{"y":true,"x":false}]}""",
            unsorted.toJsonString()
        )

        // sortKeys = true sorts recursively at every level
        val expectedSorted = """{"a":{"b":2,"c":3,"d":4},"m":[{"x":false,"y":true}],"z":1}"""
        assertEquals(expectedSorted, unsorted.toJsonString(sortKeys = true))
        assertEquals(expectedSorted, Json.stringify(unsorted, sortKeys = true))
        assertEquals("[$expectedSorted]", listOf(unsorted).toJsonString(sortKeys = true))
        assertEquals("[$expectedSorted]", sequenceOf(unsorted).toJsonString(sortKeys = true))

        // Streaming into both StringBuilder and custom Appendable
        val sb = StringBuilder()
        unsorted.writeJsonTo(sb, sortKeys = true)
        assertEquals(expectedSorted, sb.toString())

        val sink = CountingAppendable()
        Json.writeTo(unsorted, sink, sortKeys = true)
        assertEquals(expectedSorted, sink.toString())

        // Pretty printing with sortKeys = true
        val prettyExpected = "{\n  \"a\": {\n    \"b\": 2,\n    \"c\": 3,\n    \"d\": 4\n  },\n  \"m\": [\n    {\n      \"x\": false,\n      \"y\": true\n    }\n  ],\n  \"z\": 1\n}"
        assertEquals(prettyExpected, unsorted.toJsonString(pretty = true, sortKeys = true))

        // Deep nesting (>= 70 levels, crossing SHALLOW_SERIALIZE_DEPTH = 64 into writeJsonIterative)
        var deep: JMMap = linkedMapOf("z" to 2, "a" to 1)
        repeat(70) {
            deep = linkedMapOf("z" to deep, "a" to 0)
        }
        val deepSorted = deep.toJsonString(sortKeys = true)
        assertTrue(deepSorted.startsWith("""{"a":0,"z":{"a":0,"z":"""))
        assertTrue(deepSorted.contains("""{"a":1,"z":2}"""))
        assertEquals(deep, Json.parseObject(deepSorted))

        // Non-string keys and null keys handled safely under sortKeys = true
        val mixedKeys: Map<Any?, Any?> = linkedMapOf(2 to "two", null to "skip", 1 to "one", "0" to "zero")
        assertEquals("""{"0":"zero","1":"one","2":"two"}""", Json.stringify(mixedKeys, sortKeys = true))
    }

    @Test
    fun ndjsonParseLinesAndWriteJsonLinesRoundTripAndShortCircuitLazily() {
        val ndjson = """
            {"z":1,"a":"first"}

               {"b":2,"a":"second"}
            [1, 2, 3]
            "hello"
            42
        """.trimIndent()

        // 1. parseLines skips blank lines and parses arbitrary JSON values
        val parsedAny = Json.parseLines(ndjson).toList()
        assertEquals(5, parsedAny.size)
        assertEquals(mapOf<String, Any?>("z" to 1, "a" to "first"), parsedAny[0])
        assertEquals(listOf<Any?>(1, 2, 3), parsedAny[2])
        assertEquals("hello", parsedAny[3])
        assertEquals(42, parsedAny[4])

        // 2. Lazy short-circuiting: malformed line #3 is never parsed when only taking 2 records
        val lazyLines = sequenceOf("""{"id":1}""", "", """{"id":2}""", "{BROKEN")
        val firstTwo = Json.parseObjectLines(lazyLines).take(2).toList()
        assertEquals(listOf(1, 2), firstTwo.map { it.int("id") })

        // Consuming the broken line throws JsonParseException with 1-based line number (counting blank lines) and exact column
        val brokenObjEx = assertFailsWith<JsonParseException> {
            Json.parseObjectLines(lazyLines).toList()
        }
        assertTrue(
            brokenObjEx.message!!.startsWith("Line 4: "),
            "Expected 'Line 4: ...' in parseObjectLines error, got: ${brokenObjEx.message}"
        )
        assertEquals(1, brokenObjEx.position)

        val brokenAnyEx = assertFailsWith<JsonParseException> {
            Json.parseLines("1\n\n  \n   @bad").toList()
        }
        assertTrue(
            brokenAnyEx.message!!.startsWith("Line 4: "),
            "Expected 'Line 4: ...' in parseLines error, got: ${brokenAnyEx.message}"
        )
        assertEquals(3, brokenAnyEx.position)

        // parseObjectLines rejects non-object lines with 1-based line number
        val nonObjEx = assertFailsWith<JsonParseException> {
            Json.parseObjectLines("\n[1,2,3]").toList()
        }
        assertTrue(
            nonObjEx.message!!.startsWith("Line 2: "),
            "Expected 'Line 2: ...' for non-object line, got: ${nonObjEx.message}"
        )
        assertEquals(0, nonObjEx.position)

        // 3. NumberMode.EXACT option forwarding
        val exactRows = Json.parseObjectLines(
            """{"price":19.95}""" + "\n" + """{"price":0.05}""",
            JsonParseOptions(numberMode = NumberMode.EXACT)
        ).toList()
        assertEquals(JsonNumber("20.00"), exactRows.sumExact("price"))

        // 4. toJsonLines / writeJsonLinesTo / Json.stringifyLines / Json.writeLinesTo
        val objs: List<JMap> = listOf(
            linkedMapOf("z" to 1, "a" to "x"),
            linkedMapOf("b" to 2, "a" to "y")
        )
        assertEquals("{\"z\":1,\"a\":\"x\"}\n{\"b\":2,\"a\":\"y\"}", objs.toJsonLines())
        assertEquals("{\"a\":\"x\",\"z\":1}\n{\"a\":\"y\",\"b\":2}", objs.asSequence().toJsonLines(sortKeys = true))

        val sink = CountingAppendable()
        objs.asSequence().writeJsonLinesTo(sink, sortKeys = true)
        assertEquals("{\"a\":\"x\",\"z\":1}\n{\"a\":\"y\",\"b\":2}", sink.toString())

        val roundTripped = Json.parseObjectLines(sink.toString()).toList()
        assertEquals(objs, roundTripped)

        // Empty collections produce empty string / no output
        assertEquals("", emptyList<JMap>().toJsonLines())
        assertEquals("", emptySequence<Any?>().let { Json.stringifyLines(it) })
        val emptySink = CountingAppendable()
        Json.writeLinesTo(emptyList<Any?>(), emptySink)
        assertEquals("", emptySink.toString())
    }

    @Test
    fun ndjsonUtf8BytesAndSlicesParseLazilyWithBomCrlfAndLineNumbers() {
        // 1. UTF-8 BOM + CRLF + blank lines + multilingual + trailing newline
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val body = "{\"id\":1,\"msg\":\"مرحبا 🚀\"}\r\n\r\n  \t \n{\"id\":2,\"msg\":\"日本語\"}\r\n"
        val bytesWithBom = bom + body.encodeToByteArray()
        val parsedObjs = Json.parseObjectLines(bytesWithBom).toList()
        assertEquals(2, parsedObjs.size)
        assertEquals("مرحبا 🚀", parsedObjs[0].str("msg"))
        assertEquals("日本語", parsedObjs[1].str("msg"))

        // 2. Pooled-buffer slice [offset, offset + length) with arbitrary values and standalone CR
        val inner = "1\r\r[2,3]\n\"ok 🚀\""
        val framed = ("NOISE" + inner + "TAIL").encodeToByteArray()
        val sliceSeq = Json.parseLines(framed, offset = 5, length = inner.encodeToByteArray().size)
        assertEquals(listOf<Any?>(1, listOf<Any?>(2, 3), "ok 🚀"), sliceSeq.toList())
        // Re-iterable Sequence check
        assertEquals(3, sliceSeq.count())

        // 3. Lazy short-circuiting before a broken line + 1-based line number & byte column on failure
        val badNdjson = "{\"id\":1}\r\n\r\n{\"id\":2}\n   {BROKEN".encodeToByteArray()
        val firstTwo = Json.parseObjectLines(badNdjson).take(2).toList()
        assertEquals(listOf(1, 2), firstTwo.map { it.int("id") })

        val objErr = assertFailsWith<JsonParseException> { Json.parseObjectLines(badNdjson).toList() }
        assertTrue(objErr.message!!.startsWith("Line 4: "), "Got: ${objErr.message}")
        assertEquals(4, objErr.position)

        val anyErr = assertFailsWith<JsonParseException> {
            Json.parseLines("1\n\n  \n   @bad".encodeToByteArray()).toList()
        }
        assertTrue(anyErr.message!!.startsWith("Line 4: "), "Got: ${anyErr.message}")
        assertEquals(3, anyErr.position)

        // Rejects non-object line in parseObjectLines(ByteArray) with 1-based line number
        val nonObjErr = assertFailsWith<JsonParseException> {
            Json.parseObjectLines("\n[1,2]".encodeToByteArray()).toList()
        }
        assertTrue(nonObjErr.message!!.startsWith("Line 2: "), "Got: ${nonObjErr.message}")
        assertEquals(0, nonObjErr.position)

        // 4. Eager IndexOutOfBoundsException on invalid slice bounds (before iterating)
        assertFailsWith<IndexOutOfBoundsException> { Json.parseLines(framed, -1, 2) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseLines(framed, 0, framed.size + 1) }
        assertFailsWith<IndexOutOfBoundsException> { Json.parseObjectLines(framed, framed.size, 1) }

        // 5. Empty bytes & NumberMode.EXACT + round-trip with toJsonLinesBytes()
        assertEquals(emptyList(), Json.parseLines(ByteArray(0)).toList())
        assertEquals(emptyList(), Json.parseObjectLines(ByteArray(0)).toList())
        val wireLines = parsedObjs.toJsonLinesBytes(sortKeys = true)
        assertEquals(parsedObjs, Json.parseObjectLines(wireLines).toList())
    }

    @Test
    fun sumExactSupportsCompiledJsonPathOnIterableAndSequence() {
        val rows = Json.parseObjectLines(
            "{\"price\":19.95,\"meta\":{\"tax.usd\":1.05}}\n" +
                "{\"price\":0.05,\"meta\":{\"tax.usd\":0.95}}\n" +
                "{\"price\":null,\"meta\":{}}",
            JsonParseOptions(numberMode = NumberMode.EXACT)
        ).toList()

        val simplePath = JsonPath.compile("price")
        val quotedPath = JsonPath.compile("""meta."tax.usd"""")

        assertEquals(JsonNumber("20.00"), rows.sumExact(simplePath))
        assertEquals(JsonNumber("20.00"), rows.asSequence().sumExact(simplePath))
        assertEquals(JsonNumber("2.00"), rows.sumExact(quotedPath))
        assertEquals(JsonNumber("2.00"), rows.asSequence().sumExact(quotedPath))
    }
}

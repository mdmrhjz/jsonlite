package jsonlite.benchmark

import jsonlite.*
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

private val DEFAULT_PARSE_OPTIONS = JsonParseOptions()

/**
 * Auto-detects `Json.parseObject(ByteArray, JsonParseOptions)` once at class load in a `static final`
 * field so HotSpot C2 constant-folds `invokeExact` into a direct inlined call on v0.9.3+, while
 * historical tags (v0.9.0–v0.9.2) fall back cleanly to `bytes.decodeToString()`.
 */
private val NATIVE_UTF8_PARSE_HANDLE: MethodHandle? = try {
    val method = Json::class.java.getMethod(
        "parseObject",
        ByteArray::class.java,
        JsonParseOptions::class.java
    )
    val mh = MethodHandles.publicLookup().unreflect(method)
    MethodHandles.insertArguments(mh, 2, DEFAULT_PARSE_OPTIONS)
        .bindTo(Json)
        .asType(MethodType.methodType(Any::class.java, ByteArray::class.java))
} catch (_: NoSuchMethodException) {
    null
}

/**
 * Auto-detects `Json.stringifyToBytes(Any?, Boolean, String, Boolean)` once at class load in a
 * `static final` field so HotSpot C2 constant-folds `invokeExact` into a direct inlined call on
 * v0.9.4+, while historical tags (v0.9.0–v0.9.3) fall back cleanly to `toJsonString().encodeToByteArray()`.
 */
private val NATIVE_UTF8_SERIALIZE_HANDLE: MethodHandle? = try {
    val method = Json::class.java.getMethod(
        "stringifyToBytes",
        Any::class.java,
        java.lang.Boolean.TYPE,
        String::class.java,
        java.lang.Boolean.TYPE
    )
    val mh = MethodHandles.publicLookup().unreflect(method)
    MethodHandles.insertArguments(mh, 2, false, "  ", false)
        .bindTo(Json)
        .asType(MethodType.methodType(Any::class.java, Any::class.java))
} catch (_: NoSuchMethodException) {
    null
}

private fun invokeSerializeBytes(mh: MethodHandle, doc: Any): Any = mh.invokeExact(doc)

class JsonliteTarget(override val name: String, payloads: BenchPayloads) : BenchTarget {
    override val supportsJsonliteOnly: Boolean = true

    val usesNativeUtf8Bytes: Boolean get() = NATIVE_UTF8_PARSE_HANDLE != null
    val usesNativeUtf8SerializeBytes: Boolean get() = NATIVE_UTF8_SERIALIZE_HANDLE != null

    private fun parseUtf8(bytes: ByteArray): Any {
        val mh = NATIVE_UTF8_PARSE_HANDLE
        return if (mh != null) mh.invokeExact(bytes) else Json.parseObject(bytes.decodeToString())
    }

    private fun serializeUtf8Bytes(doc: JMap): ByteArray {
        val mh = NATIVE_UTF8_SERIALIZE_HANDLE
        return if (mh != null) invokeSerializeBytes(mh, doc) as ByteArray else doc.toJsonString().encodeToByteArray()
    }

    // Parsed documents across all 4 profiles
    private val tinyDoc: JMap = Json.parseObject(payloads.tinyJson)
    private val tinyModDoc: JMap = tinyDoc.deepCopy().apply {
        putAt("statusCode", 202)
        putAt("latencyMs", 24)
    }
    private val tinyPatch: JMap = shape {
        "statusCode" to 202
        "retried" to true
    }

    private val mediumDoc: JMap = Json.parseObject(payloads.mediumJson)
    private val utf8Doc: JMap = Json.parseObject(payloads.utf8Json)

    private val largeDoc: JMap = Json.parseObject(payloads.largeJson)
    private val exactLargeDoc: JMap = Json.parseObject(
        payloads.largeJson,
        JsonParseOptions(numberMode = NumberMode.EXACT)
    )
    private val largeModDoc: JMap = largeDoc.deepCopy().apply {
        putAt("meta.summary.totalEvents", 6001)
        putAt("events[100].latencyMs", 42)
        putAt("events[2500].geo.region", "eu-central-1")
    }
    private val joinDb: JMap = Json.parseObject(payloads.joinJson)
    private val largePatch: JMap = shape {
        "meta.summary.totalEvents" to 6001
        "meta.deprecatedFlag" to null
    }
    private val compiledRegionCodePath = JsonPath.compile("""geo."region.code"[0]""")

    // --- TINY ---
    override fun parseTinyString(raw: String): Any = Json.parseObject(raw)
    override fun parseTinyBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeTiny(): String = tinyDoc.toJsonString()
    override fun serializeTinyBytes(): ByteArray = serializeUtf8Bytes(tinyDoc)
    override fun tinyDeepCopyAndMerge(): Any = tinyDoc.mergeWith(tinyPatch)
    override fun tinyDiff(): Int = tinyDoc.diff(tinyModDoc).size

    // --- MEDIUM ---
    override fun parseMediumString(raw: String): Any = Json.parseObject(raw)
    override fun parseMediumBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeMedium(): String = mediumDoc.toJsonString()
    override fun serializeMediumBytes(): ByteArray = serializeUtf8Bytes(mediumDoc)

    // --- UTF-8 ---
    override fun parseUtf8String(raw: String): Any = Json.parseObject(raw)
    override fun parseUtf8Bytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeUtf8(): String = utf8Doc.toJsonString()
    override fun serializeUtf8Bytes(): ByteArray = serializeUtf8Bytes(utf8Doc)

    // --- LARGE ---
    override fun parseLargeString(raw: String): Any = Json.parseObject(raw)
    override fun parseLargeBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeLarge(): String = largeDoc.toJsonString()
    override fun serializeLargeBytes(): ByteArray = serializeUtf8Bytes(largeDoc)

    override fun streamLargeToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        largeDoc.writeJsonTo(sink)
        return sink.length
    }

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        for (ev in largeDoc.objs("events")) {
            payloadBytes += ev.str("message")?.length ?: 0
            totalLatency += ev.long("latencyMs") ?: 0L
            ev.str("service")?.let { services.add(it) }
        }
        return shape {
            "payloadBytes" to payloadBytes
            "totalLatency" to totalLatency
            "services" to services.size
        }
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        for (ev in largeDoc.objs("events")) {
            sum += ev.int("geo.datacenterId") ?: 0
            sum += ev.int("geo.rackId") ?: 0
            sum += ev.str("geo.tags[0]")?.length ?: 0
        }
        val statuses = largeDoc.pick("events[*].statusCode") as List<*>
        for (s in statuses) sum += (s as? Int) ?: 0
        return sum
    }

    override fun quotedPathLoop(): Long {
        var sum = 0L
        for (ev in largeDoc.objs("events")) {
            sum += compiledRegionCodePath.int(ev) ?: 0
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        for (v in largeDoc.intList("metrics.latencies")) sum += v
        return sum
    }

    override fun lazyJoinTop5(): String =
        joinDb.objs("orders").asSequence()
            .innerJoin(joinDb.objs("customers").asSequence(), "customerId", "id", "customer")
            .filter { it.str("status") == "paid" && it.str("customer.tier") == "enterprise" }
            .take(5)
            .toJsonString()

    override fun exactModeReads(): Long {
        var sum = 0L
        for (ev in exactLargeDoc.objs("events")) {
            sum += ev.int("id") ?: 0
            sum += ev.long("latencyMs") ?: 0L
        }
        return sum
    }

    override fun exactDecimalSum(): Any = exactLargeDoc.objs("events").sumExact("cpuLoad")

    override fun largeDeepCopyAndMerge(): Any = largeDoc.mergeWith(largePatch)

    override fun largeLcsDiff(): Int = largeDoc.diff(largeModDoc, listMode = ListDiffMode.LCS) { it["id"] }.size

    override fun serializeParsed(parsed: Any): String = Json.stringify(parsed)
}

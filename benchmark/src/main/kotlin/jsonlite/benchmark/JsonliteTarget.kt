package jsonlite.benchmark

import jsonlite.*

class JsonliteTarget(override val name: String, rawJson: String, joinJson: String) : BenchTarget {
    private val doc: JMap = Json.parseObject(rawJson)
    private val exactDoc: JMap = Json.parseObject(rawJson, JsonParseOptions(numberMode = NumberMode.EXACT))
    private val modDoc: JMap = doc.deepCopy().apply {
        putAt("meta.summary.totalEvents", 6001)
        putAt("events[100].latencyMs", 42)
        putAt("events[2500].geo.region", "eu-central-1")
    }
    private val joinDb: JMap = Json.parseObject(joinJson)
    private val patch: JMap = shape {
        "meta.summary.totalEvents" to 6001
        "meta.deprecatedFlag" to null
    }
    private val compiledRegionCodePath = JsonPath.compile("""geo."region.code"[0]""")

    override fun parseStandard(raw: String): Any = Json.parseObject(raw)
    override fun serialize(): String = doc.toJsonString()

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        for (ev in doc.objs("events")) {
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
        for (ev in doc.objs("events")) {
            sum += ev.int("geo.datacenterId") ?: 0
            sum += ev.int("geo.rackId") ?: 0
            sum += ev.str("geo.tags[0]")?.length ?: 0
        }
        val statuses = doc.pick("events[*].statusCode") as List<*>
        for (s in statuses) sum += (s as? Int) ?: 0
        return sum
    }

    override fun exactModeReads(): Long {
        var sum = 0L
        for (ev in exactDoc.objs("events")) {
            sum += ev.int("id") ?: 0
            sum += ev.long("latencyMs") ?: 0L
        }
        return sum
    }

    override fun deepCopyAndMerge(): Any = doc.mergeWith(patch)

    override fun lcsDiff(): Int = doc.diff(modDoc, listMode = ListDiffMode.LCS) { it["id"] }.size

    override fun lazyJoinTop5(): String =
        joinDb.objs("orders").asSequence()
            .innerJoin(joinDb.objs("customers").asSequence(), "customerId", "id", "customer")
            .filter { it.str("status") == "paid" && it.str("customer.tier") == "enterprise" }
            .take(5)
            .toJsonString()

    override fun quotedPathLoop(): Long {
        var sum = 0L
        for (ev in doc.objs("events")) {
            sum += compiledRegionCodePath.int(ev) ?: 0
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        for (v in doc.intList("metrics.latencies")) sum += v
        return sum
    }

    override fun streamToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        doc.writeJsonTo(sink)
        return sink.length
    }
}

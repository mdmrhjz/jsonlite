package jsonlite.benchmark

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule

@Suppress("UNCHECKED_CAST")
class JacksonMapTarget(rawJson: String, joinJson: String) : BenchTarget {
    override val name = "jackson-map"
    private val mapper = ObjectMapper().registerKotlinModule()
    private val mapType = object : TypeReference<LinkedHashMap<String, Any?>>() {}
    private val doc: LinkedHashMap<String, Any?> = mapper.readValue(rawJson, mapType)
    private val joinDb: LinkedHashMap<String, Any?> = mapper.readValue(joinJson, mapType)

    override fun parseStandard(raw: String): Any = mapper.readValue(raw, mapType)
    override fun serialize(): String = mapper.writeValueAsString(doc)

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        val events = doc["events"] as List<Map<String, Any?>>
        for (ev in events) {
            payloadBytes += (ev["message"] as? String)?.length ?: 0
            totalLatency += (ev["latencyMs"] as? Number)?.toLong() ?: 0L
            (ev["service"] as? String)?.let { services.add(it) }
        }
        return mapOf("payloadBytes" to payloadBytes, "totalLatency" to totalLatency, "services" to services.size)
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        val events = doc["events"] as List<Map<String, Any?>>
        for (ev in events) {
            val geo = ev["geo"] as Map<String, Any?>
            sum += (geo["datacenterId"] as? Number)?.toInt() ?: 0
            sum += (geo["rackId"] as? Number)?.toInt() ?: 0
            val tags = geo["tags"] as List<*>
            sum += (tags[0] as? String)?.length ?: 0
        }
        val statuses = events.map { it["statusCode"] }
        for (s in statuses) sum += (s as? Number)?.toInt() ?: 0
        return sum
    }

    override fun lazyJoinTop5(): String {
        val customers = (joinDb["customers"] as List<Map<String, Any?>>).associateBy { it["id"] }
        val orders = joinDb["orders"] as List<Map<String, Any?>>
        val top5 = orders.asSequence()
            .mapNotNull { o ->
                val c = customers[o["customerId"]] ?: return@mapNotNull null
                if (o["status"] == "paid" && c["tier"] == "enterprise") {
                    LinkedHashMap(o).apply { put("customer", c) }
                } else null
            }
            .take(5)
            .toList()
        return mapper.writeValueAsString(top5)
    }

    override fun quotedPathLoop(): Long {
        var sum = 0L
        val events = doc["events"] as List<Map<String, Any?>>
        for (ev in events) {
            val geo = ev["geo"] as Map<String, Any?>
            val codes = geo["region.code"] as List<*>
            sum += (codes[0] as? Number)?.toInt() ?: 0
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        val metrics = doc["metrics"] as Map<String, Any?>
        val latencies = metrics["latencies"] as List<*>
        for (v in latencies) if (v is Number) sum += v.toInt()
        return sum
    }

    override fun streamToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        mapper.writeValue(StringBuilderWriter(sink), doc)
        return sink.length
    }
}

class JacksonDtoTarget(rawJson: String, joinJson: String) : BenchTarget {
    override val name = "jackson-dto"
    private val mapper = ObjectMapper().registerKotlinModule()
    private val doc: TelemetryPayloadDto = mapper.readValue(rawJson, TelemetryPayloadDto::class.java)
    private val joinDb: JoinDbDto = mapper.readValue(joinJson, JoinDbDto::class.java)

    override fun parseStandard(raw: String): Any = mapper.readValue(raw, TelemetryPayloadDto::class.java)
    override fun serialize(): String = mapper.writeValueAsString(doc)

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        for (ev in doc.events) {
            payloadBytes += ev.message.length
            totalLatency += ev.latencyMs
            services.add(ev.service)
        }
        return mapOf("payloadBytes" to payloadBytes, "totalLatency" to totalLatency, "services" to services.size)
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        for (ev in doc.events) {
            sum += ev.geo.datacenterId
            sum += ev.geo.rackId
            sum += ev.geo.tags[0].length
        }
        val statuses = doc.events.map { it.statusCode }
        for (s in statuses) sum += s
        return sum
    }

    override fun lazyJoinTop5(): String {
        val customers = joinDb.customers.associateBy { it.id }
        val top5 = joinDb.orders.asSequence()
            .mapNotNull { o ->
                val c = customers[o.customerId] ?: return@mapNotNull null
                if (o.status == "paid" && c.tier == "enterprise") {
                    mapOf("id" to o.id, "customerId" to o.customerId, "status" to o.status, "totalUsd" to o.totalUsd, "customer" to c)
                } else null
            }
            .take(5)
            .toList()
        return mapper.writeValueAsString(top5)
    }

    override fun quotedPathLoop(): Long {
        var sum = 0L
        for (ev in doc.events) sum += ev.geo.regionCode[0]
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        for (v in doc.metrics.latencies) if (v != null) sum += v
        return sum
    }

    override fun streamToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        mapper.writeValue(StringBuilderWriter(sink), doc)
        return sink.length
    }
}

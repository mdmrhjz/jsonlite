package jsonlite.benchmark

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule

@Suppress("UNCHECKED_CAST")
class JacksonMapTarget(payloads: BenchPayloads) : BenchTarget {
    override val name = "jackson-map"
    private val mapper = ObjectMapper().registerKotlinModule()
    private val mapType = object : TypeReference<LinkedHashMap<String, Any?>>() {}

    private val tinyDoc: LinkedHashMap<String, Any?> = mapper.readValue(payloads.tinyJson, mapType)
    private val mediumDoc: LinkedHashMap<String, Any?> = mapper.readValue(payloads.mediumJson, mapType)
    private val utf8Doc: LinkedHashMap<String, Any?> = mapper.readValue(payloads.utf8Json, mapType)
    private val largeDoc: LinkedHashMap<String, Any?> = mapper.readValue(payloads.largeJson, mapType)
    private val joinDb: LinkedHashMap<String, Any?> = mapper.readValue(payloads.joinJson, mapType)

    // --- TINY ---
    override fun parseTinyString(raw: String): Any = mapper.readValue(raw, mapType)
    override fun parseTinyBytes(bytes: ByteArray): Any = mapper.readValue(bytes, mapType)
    override fun serializeTiny(): String = mapper.writeValueAsString(tinyDoc)
    override fun serializeTinyBytes(): ByteArray = mapper.writeValueAsBytes(tinyDoc)

    // --- MEDIUM ---
    override fun parseMediumString(raw: String): Any = mapper.readValue(raw, mapType)
    override fun parseMediumBytes(bytes: ByteArray): Any = mapper.readValue(bytes, mapType)
    override fun serializeMedium(): String = mapper.writeValueAsString(mediumDoc)
    override fun serializeMediumBytes(): ByteArray = mapper.writeValueAsBytes(mediumDoc)

    // --- UTF-8 ---
    override fun parseUtf8String(raw: String): Any = mapper.readValue(raw, mapType)
    override fun parseUtf8Bytes(bytes: ByteArray): Any = mapper.readValue(bytes, mapType)
    override fun serializeUtf8(): String = mapper.writeValueAsString(utf8Doc)
    override fun serializeUtf8Bytes(): ByteArray = mapper.writeValueAsBytes(utf8Doc)

    // --- LARGE ---
    override fun parseLargeString(raw: String): Any = mapper.readValue(raw, mapType)
    override fun parseLargeBytes(bytes: ByteArray): Any = mapper.readValue(bytes, mapType)
    override fun serializeLarge(): String = mapper.writeValueAsString(largeDoc)
    override fun serializeLargeBytes(): ByteArray = mapper.writeValueAsBytes(largeDoc)

    override fun streamLargeToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        mapper.writeValue(StringBuilderWriter(sink), largeDoc)
        return sink.length
    }

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        val events = largeDoc["events"] as List<Map<String, Any?>>
        for (ev in events) {
            payloadBytes += (ev["message"] as? String)?.length ?: 0
            totalLatency += (ev["latencyMs"] as? Number)?.toLong() ?: 0L
            (ev["service"] as? String)?.let { services.add(it) }
        }
        return mapOf("payloadBytes" to payloadBytes, "totalLatency" to totalLatency, "services" to services.size)
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        val events = largeDoc["events"] as List<Map<String, Any?>>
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

    override fun quotedPathLoop(): Long {
        var sum = 0L
        val events = largeDoc["events"] as List<Map<String, Any?>>
        for (ev in events) {
            val geo = ev["geo"] as Map<String, Any?>
            val codes = geo["region.code"] as List<*>
            sum += (codes[0] as? Number)?.toInt() ?: 0
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        val metrics = largeDoc["metrics"] as Map<String, Any?>
        val latencies = metrics["latencies"] as List<*>
        for (v in latencies) if (v is Number) sum += v.toInt()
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

    override fun serializeParsed(parsed: Any): String = mapper.writeValueAsString(parsed)
}

class JacksonDtoTarget(payloads: BenchPayloads) : BenchTarget {
    override val name = "jackson-dto"
    private val mapper = ObjectMapper().registerKotlinModule()

    private val tinyDoc: TinyWebhookDto = mapper.readValue(payloads.tinyJson, TinyWebhookDto::class.java)
    private val mediumDoc: MediumApiResponseDto = mapper.readValue(payloads.mediumJson, MediumApiResponseDto::class.java)
    private val utf8Doc: Utf8MultilingualDto = mapper.readValue(payloads.utf8Json, Utf8MultilingualDto::class.java)
    private val largeDoc: TelemetryPayloadDto = mapper.readValue(payloads.largeJson, TelemetryPayloadDto::class.java)
    private val joinDb: JoinDbDto = mapper.readValue(payloads.joinJson, JoinDbDto::class.java)

    // --- TINY ---
    override fun parseTinyString(raw: String): Any = mapper.readValue(raw, TinyWebhookDto::class.java)
    override fun parseTinyBytes(bytes: ByteArray): Any = mapper.readValue(bytes, TinyWebhookDto::class.java)
    override fun serializeTiny(): String = mapper.writeValueAsString(tinyDoc)
    override fun serializeTinyBytes(): ByteArray = mapper.writeValueAsBytes(tinyDoc)

    // --- MEDIUM ---
    override fun parseMediumString(raw: String): Any = mapper.readValue(raw, MediumApiResponseDto::class.java)
    override fun parseMediumBytes(bytes: ByteArray): Any = mapper.readValue(bytes, MediumApiResponseDto::class.java)
    override fun serializeMedium(): String = mapper.writeValueAsString(mediumDoc)
    override fun serializeMediumBytes(): ByteArray = mapper.writeValueAsBytes(mediumDoc)

    // --- UTF-8 ---
    override fun parseUtf8String(raw: String): Any = mapper.readValue(raw, Utf8MultilingualDto::class.java)
    override fun parseUtf8Bytes(bytes: ByteArray): Any = mapper.readValue(bytes, Utf8MultilingualDto::class.java)
    override fun serializeUtf8(): String = mapper.writeValueAsString(utf8Doc)
    override fun serializeUtf8Bytes(): ByteArray = mapper.writeValueAsBytes(utf8Doc)

    // --- LARGE ---
    override fun parseLargeString(raw: String): Any = mapper.readValue(raw, TelemetryPayloadDto::class.java)
    override fun parseLargeBytes(bytes: ByteArray): Any = mapper.readValue(bytes, TelemetryPayloadDto::class.java)
    override fun serializeLarge(): String = mapper.writeValueAsString(largeDoc)
    override fun serializeLargeBytes(): ByteArray = mapper.writeValueAsBytes(largeDoc)

    override fun streamLargeToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        mapper.writeValue(StringBuilderWriter(sink), largeDoc)
        return sink.length
    }

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        for (ev in largeDoc.events) {
            payloadBytes += ev.message.length
            totalLatency += ev.latencyMs
            services.add(ev.service)
        }
        return mapOf("payloadBytes" to payloadBytes, "totalLatency" to totalLatency, "services" to services.size)
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        for (ev in largeDoc.events) {
            sum += ev.geo.datacenterId
            sum += ev.geo.rackId
            sum += ev.geo.tags[0].length
        }
        val statuses = largeDoc.events.map { it.statusCode }
        for (s in statuses) sum += s
        return sum
    }

    override fun quotedPathLoop(): Long {
        var sum = 0L
        for (ev in largeDoc.events) sum += ev.geo.regionCode[0]
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        for (v in largeDoc.metrics.latencies) if (v != null) sum += v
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

    override fun serializeParsed(parsed: Any): String = mapper.writeValueAsString(parsed)
}

package jsonlite.benchmark

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*

class KotlinxElementTarget(rawJson: String, joinJson: String) : BenchTarget {
    override val name = "kotlinx-elem"
    private val json = Json
    private val doc: JsonObject = json.parseToJsonElement(rawJson).jsonObject
    private val joinDb: JsonObject = json.parseToJsonElement(joinJson).jsonObject

    override fun parseStandard(raw: String): Any = json.parseToJsonElement(raw)
    override fun serialize(): String = json.encodeToString(JsonElement.serializer(), doc)

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        for (el in doc["events"]!!.jsonArray) {
            val ev = el.jsonObject
            payloadBytes += ev["message"]!!.jsonPrimitive.content.length
            totalLatency += ev["latencyMs"]!!.jsonPrimitive.long
            services.add(ev["service"]!!.jsonPrimitive.content)
        }
        return mapOf("payloadBytes" to payloadBytes, "totalLatency" to totalLatency, "services" to services.size)
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        val events = doc["events"]!!.jsonArray
        for (el in events) {
            val geo = el.jsonObject["geo"]!!.jsonObject
            sum += geo["datacenterId"]!!.jsonPrimitive.int
            sum += geo["rackId"]!!.jsonPrimitive.int
            sum += geo["tags"]!!.jsonArray[0].jsonPrimitive.content.length
        }
        val statuses = events.map { it.jsonObject["statusCode"]!!.jsonPrimitive.int }
        for (s in statuses) sum += s
        return sum
    }

    override fun lazyJoinTop5(): String {
        val customers = joinDb["customers"]!!.jsonArray.associateBy { it.jsonObject["id"]!!.jsonPrimitive.int }
        val top5 = joinDb["orders"]!!.jsonArray.asSequence()
            .mapNotNull { el ->
                val o = el.jsonObject
                val c = customers[o["customerId"]!!.jsonPrimitive.int] ?: return@mapNotNull null
                if (o["status"]!!.jsonPrimitive.content == "paid" &&
                    c.jsonObject["tier"]!!.jsonPrimitive.content == "enterprise"
                ) {
                    JsonObject(o + ("customer" to c))
                } else null
            }
            .take(5)
            .toList()
        return json.encodeToString(JsonArray.serializer(), JsonArray(top5))
    }

    override fun quotedPathLoop(): Long {
        var sum = 0L
        for (el in doc["events"]!!.jsonArray) {
            sum += el.jsonObject["geo"]!!.jsonObject["region.code"]!!.jsonArray[0].jsonPrimitive.int
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        for (el in doc["metrics"]!!.jsonObject["latencies"]!!.jsonArray) {
            el.jsonPrimitive.intOrNull?.let { sum += it }
        }
        return sum
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun streamToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        json.encodeToStream(JsonElement.serializer(), doc, StringBuilderOutputStream(sink))
        return sink.length
    }
}

class KotlinxDtoTarget(rawJson: String, joinJson: String) : BenchTarget {
    override val name = "kotlinx-dto"
    private val json = Json
    private val doc: TelemetryPayloadDto = json.decodeFromString(TelemetryPayloadDto.serializer(), rawJson)
    private val joinDb: JoinDbDto = json.decodeFromString(JoinDbDto.serializer(), joinJson)

    override fun parseStandard(raw: String): Any = json.decodeFromString(TelemetryPayloadDto.serializer(), raw)
    override fun serialize(): String = json.encodeToString(TelemetryPayloadDto.serializer(), doc)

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
                    buildJsonObject {
                        put("id", o.id)
                        put("customerId", o.customerId)
                        put("status", o.status)
                        put("totalUsd", o.totalUsd)
                        put("customer", json.encodeToJsonElement(CustomerDto.serializer(), c))
                    }
                } else null
            }
            .take(5)
            .toList()
        return json.encodeToString(JsonArray.serializer(), JsonArray(top5))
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

    @OptIn(ExperimentalSerializationApi::class)
    override fun streamToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        json.encodeToStream(TelemetryPayloadDto.serializer(), doc, StringBuilderOutputStream(sink))
        return sink.length
    }
}

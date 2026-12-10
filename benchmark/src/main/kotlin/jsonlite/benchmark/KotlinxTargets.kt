package jsonlite.benchmark

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalSerializationApi::class)
class KotlinxElementTarget(payloads: BenchPayloads) : BenchTarget {
    override val name = "kotlinx-elem"
    private val json = Json

    private val tinyDoc: JsonObject = json.parseToJsonElement(payloads.tinyJson).jsonObject
    private val mediumDoc: JsonObject = json.parseToJsonElement(payloads.mediumJson).jsonObject
    private val utf8Doc: JsonObject = json.parseToJsonElement(payloads.utf8Json).jsonObject
    private val largeDoc: JsonObject = json.parseToJsonElement(payloads.largeJson).jsonObject
    private val joinDb: JsonObject = json.parseToJsonElement(payloads.joinJson).jsonObject

    // Uses kotlinx.serialization's native UTF-8 encodeToStream API
    private fun encodeBytes(value: JsonElement): ByteArray {
        val out = ByteArrayOutputStream()
        json.encodeToStream(JsonElement.serializer(), value, out)
        return out.toByteArray()
    }

    // --- TINY ---
    override fun parseTinyString(raw: String): Any = json.parseToJsonElement(raw)
    override fun parseTinyBytes(bytes: ByteArray): Any =
        json.decodeFromStream(JsonElement.serializer(), ByteArrayInputStream(bytes))
    override fun serializeTiny(): String = json.encodeToString(JsonElement.serializer(), tinyDoc)
    override fun serializeTinyBytes(): ByteArray = encodeBytes(tinyDoc)

    // --- MEDIUM ---
    override fun parseMediumString(raw: String): Any = json.parseToJsonElement(raw)
    override fun parseMediumBytes(bytes: ByteArray): Any =
        json.decodeFromStream(JsonElement.serializer(), ByteArrayInputStream(bytes))
    override fun serializeMedium(): String = json.encodeToString(JsonElement.serializer(), mediumDoc)
    override fun serializeMediumBytes(): ByteArray = encodeBytes(mediumDoc)

    // --- UTF-8 ---
    override fun parseUtf8String(raw: String): Any = json.parseToJsonElement(raw)
    override fun parseUtf8Bytes(bytes: ByteArray): Any =
        json.decodeFromStream(JsonElement.serializer(), ByteArrayInputStream(bytes))
    override fun serializeUtf8(): String = json.encodeToString(JsonElement.serializer(), utf8Doc)
    override fun serializeUtf8Bytes(): ByteArray = encodeBytes(utf8Doc)

    // --- LARGE ---
    override fun parseLargeString(raw: String): Any = json.parseToJsonElement(raw)
    override fun parseLargeBytes(bytes: ByteArray): Any =
        json.decodeFromStream(JsonElement.serializer(), ByteArrayInputStream(bytes))
    override fun serializeLarge(): String = json.encodeToString(JsonElement.serializer(), largeDoc)
    override fun serializeLargeBytes(): ByteArray = encodeBytes(largeDoc)

    override fun streamLargeToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        json.encodeToStream(JsonElement.serializer(), largeDoc, StringBuilderOutputStream(sink))
        return sink.length
    }

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        for (el in largeDoc["events"]!!.jsonArray) {
            val ev = el.jsonObject
            payloadBytes += ev["message"]!!.jsonPrimitive.content.length
            totalLatency += ev["latencyMs"]!!.jsonPrimitive.long
            services.add(ev["service"]!!.jsonPrimitive.content)
        }
        return mapOf("payloadBytes" to payloadBytes, "totalLatency" to totalLatency, "services" to services.size)
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        val events = largeDoc["events"]!!.jsonArray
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

    override fun quotedPathLoop(): Long {
        var sum = 0L
        for (el in largeDoc["events"]!!.jsonArray) {
            sum += el.jsonObject["geo"]!!.jsonObject["region.code"]!!.jsonArray[0].jsonPrimitive.int
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        for (el in largeDoc["metrics"]!!.jsonObject["latencies"]!!.jsonArray) {
            el.jsonPrimitive.intOrNull?.let { sum += it }
        }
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

    override fun serializeParsed(parsed: Any): String =
        json.encodeToString(JsonElement.serializer(), parsed as JsonElement)
}

@OptIn(ExperimentalSerializationApi::class)
class KotlinxDtoTarget(payloads: BenchPayloads) : BenchTarget {
    override val name = "kotlinx-dto"
    private val json = Json

    private val tinyDoc: TinyWebhookDto = json.decodeFromString(TinyWebhookDto.serializer(), payloads.tinyJson)
    private val mediumDoc: MediumApiResponseDto = json.decodeFromString(MediumApiResponseDto.serializer(), payloads.mediumJson)
    private val utf8Doc: Utf8MultilingualDto = json.decodeFromString(Utf8MultilingualDto.serializer(), payloads.utf8Json)
    private val largeDoc: TelemetryPayloadDto = json.decodeFromString(TelemetryPayloadDto.serializer(), payloads.largeJson)
    private val joinDb: JoinDbDto = json.decodeFromString(JoinDbDto.serializer(), payloads.joinJson)

    // Uses kotlinx.serialization's native UTF-8 encodeToStream API
    private fun <T> encodeBytes(serializer: SerializationStrategy<T>, value: T): ByteArray {
        val out = ByteArrayOutputStream()
        json.encodeToStream(serializer, value, out)
        return out.toByteArray()
    }

    // --- TINY ---
    override fun parseTinyString(raw: String): Any = json.decodeFromString(TinyWebhookDto.serializer(), raw)
    override fun parseTinyBytes(bytes: ByteArray): Any =
        json.decodeFromStream(TinyWebhookDto.serializer(), ByteArrayInputStream(bytes))
    override fun serializeTiny(): String = json.encodeToString(TinyWebhookDto.serializer(), tinyDoc)
    override fun serializeTinyBytes(): ByteArray = encodeBytes(TinyWebhookDto.serializer(), tinyDoc)

    // --- MEDIUM ---
    override fun parseMediumString(raw: String): Any = json.decodeFromString(MediumApiResponseDto.serializer(), raw)
    override fun parseMediumBytes(bytes: ByteArray): Any =
        json.decodeFromStream(MediumApiResponseDto.serializer(), ByteArrayInputStream(bytes))
    override fun serializeMedium(): String = json.encodeToString(MediumApiResponseDto.serializer(), mediumDoc)
    override fun serializeMediumBytes(): ByteArray = encodeBytes(MediumApiResponseDto.serializer(), mediumDoc)

    // --- UTF-8 ---
    override fun parseUtf8String(raw: String): Any = json.decodeFromString(Utf8MultilingualDto.serializer(), raw)
    override fun parseUtf8Bytes(bytes: ByteArray): Any =
        json.decodeFromStream(Utf8MultilingualDto.serializer(), ByteArrayInputStream(bytes))
    override fun serializeUtf8(): String = json.encodeToString(Utf8MultilingualDto.serializer(), utf8Doc)
    override fun serializeUtf8Bytes(): ByteArray = encodeBytes(Utf8MultilingualDto.serializer(), utf8Doc)

    // --- LARGE ---
    override fun parseLargeString(raw: String): Any = json.decodeFromString(TelemetryPayloadDto.serializer(), raw)
    override fun parseLargeBytes(bytes: ByteArray): Any =
        json.decodeFromStream(TelemetryPayloadDto.serializer(), ByteArrayInputStream(bytes))
    override fun serializeLarge(): String = json.encodeToString(TelemetryPayloadDto.serializer(), largeDoc)
    override fun serializeLargeBytes(): ByteArray = encodeBytes(TelemetryPayloadDto.serializer(), largeDoc)

    override fun streamLargeToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        json.encodeToStream(TelemetryPayloadDto.serializer(), largeDoc, StringBuilderOutputStream(sink))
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

    override fun serializeParsed(parsed: Any): String = when (parsed) {
        is TinyWebhookDto -> json.encodeToString(TinyWebhookDto.serializer(), parsed)
        is MediumApiResponseDto -> json.encodeToString(MediumApiResponseDto.serializer(), parsed)
        is Utf8MultilingualDto -> json.encodeToString(Utf8MultilingualDto.serializer(), parsed)
        is TelemetryPayloadDto -> json.encodeToString(TelemetryPayloadDto.serializer(), parsed)
        else -> error("Unexpected DTO type: ${parsed::class.simpleName}")
    }
}

package jsonlite.benchmark

import com.google.gson.GsonBuilder
import com.google.gson.ToNumberPolicy
import com.google.gson.reflect.TypeToken
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

@Suppress("UNCHECKED_CAST")
class GsonMapTarget(payloads: BenchPayloads) : BenchTarget {
    override val name = "gson-map"
    private val gson = GsonBuilder()
        .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
        .disableHtmlEscaping()
        .serializeNulls()
        .create()
    private val mapType = object : TypeToken<LinkedHashMap<String, Any?>>() {}.type

    private val tinyDoc: LinkedHashMap<String, Any?> = gson.fromJson(payloads.tinyJson, mapType)
    private val mediumDoc: LinkedHashMap<String, Any?> = gson.fromJson(payloads.mediumJson, mapType)
    private val utf8Doc: LinkedHashMap<String, Any?> = gson.fromJson(payloads.utf8Json, mapType)
    private val largeDoc: LinkedHashMap<String, Any?> = gson.fromJson(payloads.largeJson, mapType)
    private val joinDb: LinkedHashMap<String, Any?> = gson.fromJson(payloads.joinJson, mapType)

    private fun parseUtf8(bytes: ByteArray): Any =
        InputStreamReader(ByteArrayInputStream(bytes), StandardCharsets.UTF_8).use { reader ->
            gson.fromJson(reader, mapType)
        }

    // Gson has no native UTF-8 ByteArray serializer; fall back to String -> UTF-8 bytes
    // --- TINY ---
    override fun parseTinyString(raw: String): Any = gson.fromJson(raw, mapType)
    override fun parseTinyBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeTiny(): String = gson.toJson(tinyDoc)
    override fun serializeTinyBytes(): ByteArray = gson.toJson(tinyDoc).toByteArray(StandardCharsets.UTF_8)

    // --- MEDIUM ---
    override fun parseMediumString(raw: String): Any = gson.fromJson(raw, mapType)
    override fun parseMediumBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeMedium(): String = gson.toJson(mediumDoc)
    override fun serializeMediumBytes(): ByteArray = gson.toJson(mediumDoc).toByteArray(StandardCharsets.UTF_8)

    // --- UTF-8 ---
    override fun parseUtf8String(raw: String): Any = gson.fromJson(raw, mapType)
    override fun parseUtf8Bytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeUtf8(): String = gson.toJson(utf8Doc)
    override fun serializeUtf8Bytes(): ByteArray = gson.toJson(utf8Doc).toByteArray(StandardCharsets.UTF_8)

    // --- LARGE ---
    override fun parseLargeString(raw: String): Any = gson.fromJson(raw, mapType)
    override fun parseLargeBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeLarge(): String = gson.toJson(largeDoc)
    override fun serializeLargeBytes(): ByteArray = gson.toJson(largeDoc).toByteArray(StandardCharsets.UTF_8)

    override fun streamLargeToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        gson.toJson(largeDoc, sink)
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
        val customers = (joinDb["customers"] as List<Map<String, Any?>>).associateBy { (it["id"] as Number).toInt() }
        val orders = joinDb["orders"] as List<Map<String, Any?>>
        val top5 = orders.asSequence()
            .mapNotNull { o ->
                val c = customers[(o["customerId"] as Number).toInt()] ?: return@mapNotNull null
                if (o["status"] == "paid" && c["tier"] == "enterprise") {
                    LinkedHashMap(o).apply { put("customer", c) }
                } else null
            }
            .take(5)
            .toList()
        return gson.toJson(top5)
    }

    override fun serializeParsed(parsed: Any): String = gson.toJson(parsed)
}

class OrgJsonTarget(payloads: BenchPayloads) : BenchTarget {
    override val name = "org-json"
    private val tinyDoc = JSONObject(payloads.tinyJson)
    private val mediumDoc = JSONObject(payloads.mediumJson)
    private val utf8Doc = JSONObject(payloads.utf8Json)
    private val largeDoc = JSONObject(payloads.largeJson)
    private val joinDb = JSONObject(payloads.joinJson)

    private fun parseUtf8(bytes: ByteArray): Any =
        InputStreamReader(ByteArrayInputStream(bytes), StandardCharsets.UTF_8).use { reader ->
            JSONObject(JSONTokener(reader))
        }

    // org.json has no native UTF-8 ByteArray serializer; fall back to String -> UTF-8 bytes
    // --- TINY ---
    override fun parseTinyString(raw: String): Any = JSONObject(raw)
    override fun parseTinyBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeTiny(): String = tinyDoc.toString()
    override fun serializeTinyBytes(): ByteArray = tinyDoc.toString().toByteArray(StandardCharsets.UTF_8)

    // --- MEDIUM ---
    override fun parseMediumString(raw: String): Any = JSONObject(raw)
    override fun parseMediumBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeMedium(): String = mediumDoc.toString()
    override fun serializeMediumBytes(): ByteArray = mediumDoc.toString().toByteArray(StandardCharsets.UTF_8)

    // --- UTF-8 ---
    override fun parseUtf8String(raw: String): Any = JSONObject(raw)
    override fun parseUtf8Bytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeUtf8(): String = utf8Doc.toString()
    override fun serializeUtf8Bytes(): ByteArray = utf8Doc.toString().toByteArray(StandardCharsets.UTF_8)

    // --- LARGE ---
    override fun parseLargeString(raw: String): Any = JSONObject(raw)
    override fun parseLargeBytes(bytes: ByteArray): Any = parseUtf8(bytes)
    override fun serializeLarge(): String = largeDoc.toString()
    override fun serializeLargeBytes(): ByteArray = largeDoc.toString().toByteArray(StandardCharsets.UTF_8)

    override fun streamLargeToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        largeDoc.write(StringBuilderWriter(sink))
        return sink.length
    }

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        val events = largeDoc.getJSONArray("events")
        for (i in 0 until events.length()) {
            val ev = events.getJSONObject(i)
            payloadBytes += ev.getString("message").length
            totalLatency += ev.getLong("latencyMs")
            services.add(ev.getString("service"))
        }
        return mapOf("payloadBytes" to payloadBytes, "totalLatency" to totalLatency, "services" to services.size)
    }

    override fun nestedAndWildcardPaths(): Long {
        var sum = 0L
        val events = largeDoc.getJSONArray("events")
        val statuses = ArrayList<Int>(events.length())
        for (i in 0 until events.length()) {
            val ev = events.getJSONObject(i)
            val geo = ev.getJSONObject("geo")
            sum += geo.getInt("datacenterId")
            sum += geo.getInt("rackId")
            sum += geo.getJSONArray("tags").getString(0).length
            statuses.add(ev.getInt("statusCode"))
        }
        for (s in statuses) sum += s
        return sum
    }

    override fun quotedPathLoop(): Long {
        var sum = 0L
        val events = largeDoc.getJSONArray("events")
        for (i in 0 until events.length()) {
            val geo = events.getJSONObject(i).getJSONObject("geo")
            sum += geo.getJSONArray("region.code").getInt(0)
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        val latencies = largeDoc.getJSONObject("metrics").getJSONArray("latencies")
        for (i in 0 until latencies.length()) {
            if (!latencies.isNull(i)) sum += latencies.getInt(i)
        }
        return sum
    }

    override fun lazyJoinTop5(): String {
        val custArr = joinDb.getJSONArray("customers")
        val customers = HashMap<Int, JSONObject>(custArr.length())
        for (i in 0 until custArr.length()) {
            val c = custArr.getJSONObject(i)
            customers[c.getInt("id")] = c
        }
        val orders = joinDb.getJSONArray("orders")
        val top5 = JSONArray()
        for (i in 0 until orders.length()) {
            val o = orders.getJSONObject(i)
            val c = customers[o.getInt("customerId")] ?: continue
            if (o.getString("status") == "paid" && c.getString("tier") == "enterprise") {
                val merged = JSONObject(o, *JSONObject.getNames(o))
                merged.put("customer", c)
                top5.put(merged)
                if (top5.length() == 5) break
            }
        }
        return top5.toString()
    }

    override fun serializeParsed(parsed: Any): String = parsed.toString()
}

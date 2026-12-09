package jsonlite.benchmark

import com.google.gson.GsonBuilder
import com.google.gson.ToNumberPolicy
import com.google.gson.reflect.TypeToken
import org.json.JSONArray
import org.json.JSONObject

@Suppress("UNCHECKED_CAST")
class GsonMapTarget(rawJson: String, joinJson: String) : BenchTarget {
    override val name = "gson-map"
    private val gson = GsonBuilder()
        .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
        .disableHtmlEscaping()
        .serializeNulls()
        .create()
    private val mapType = object : TypeToken<LinkedHashMap<String, Any?>>() {}.type
    private val doc: LinkedHashMap<String, Any?> = gson.fromJson(rawJson, mapType)
    private val joinDb: LinkedHashMap<String, Any?> = gson.fromJson(joinJson, mapType)

    override fun parseStandard(raw: String): Any = gson.fromJson(raw, mapType)
    override fun serialize(): String = gson.toJson(doc)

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
        gson.toJson(doc, sink)
        return sink.length
    }
}

class OrgJsonTarget(rawJson: String, joinJson: String) : BenchTarget {
    override val name = "org-json"
    private val doc = JSONObject(rawJson)
    private val joinDb = JSONObject(joinJson)

    override fun parseStandard(raw: String): Any = JSONObject(raw)
    override fun serialize(): String = doc.toString()

    override fun fullScanAndAggregate(): Any {
        var payloadBytes = 0L
        var totalLatency = 0L
        val services = HashSet<String>()
        val events = doc.getJSONArray("events")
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
        val events = doc.getJSONArray("events")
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

    override fun quotedPathLoop(): Long {
        var sum = 0L
        val events = doc.getJSONArray("events")
        for (i in 0 until events.length()) {
            val geo = events.getJSONObject(i).getJSONObject("geo")
            sum += geo.getJSONArray("region.code").getInt(0)
        }
        return sum
    }

    override fun typedScalarArraySum(): Long {
        var sum = 0L
        val latencies = doc.getJSONObject("metrics").getJSONArray("latencies")
        for (i in 0 until latencies.length()) {
            if (!latencies.isNull(i)) sum += latencies.getInt(i)
        }
        return sum
    }

    override fun streamToAppendable(sink: StringBuilder): Int {
        sink.setLength(0)
        doc.write(StringBuilderWriter(sink))
        return sink.length
    }
}

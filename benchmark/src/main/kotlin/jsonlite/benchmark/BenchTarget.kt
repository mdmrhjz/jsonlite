package jsonlite.benchmark

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.OutputStream
import java.io.Writer

interface BenchTarget {
    val name: String
    fun parseStandard(raw: String): Any
    fun serialize(): String
    fun fullScanAndAggregate(): Any
    fun nestedAndWildcardPaths(): Long
    fun exactModeReads(): Long? = null
    fun deepCopyAndMerge(): Any? = null
    fun lcsDiff(): Int? = null
    fun lazyJoinTop5(): String? = null
    fun quotedPathLoop(): Long
    fun typedScalarArraySum(): Long
    fun streamToAppendable(sink: StringBuilder): Int
}

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class TelemetryPayloadDto(
    val meta: MetaDto,
    val metrics: MetricsDto,
    val events: List<EventDto>
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class MetaDto(
    val pipeline: String,
    val schemaVersion: Int,
    val summary: SummaryDto
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class SummaryDto(
    val services: Int,
    val totalEvents: Int
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class MetricsDto(
    val latencies: List<Int?>
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class EventDto(
    val id: Int,
    val service: String,
    val statusCode: Int,
    val message: String,
    val latencyMs: Long,
    val bytesOut: Int,
    val cpuLoad: Double,
    val errorRate: Double,
    val shard: Int,
    val attempt: Int,
    val sampled: Boolean,
    val cacheHit: Boolean,
    val protocol: String,
    val geo: GeoDto
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class GeoDto(
    val region: String,
    @SerialName("region.code")
    @get:JsonProperty("region.code")
    @param:JsonProperty("region.code")
    val regionCode: List<Int>,
    val datacenterId: Int,
    val rackId: Int,
    val tags: List<String>
)

@Serializable
data class JoinDbDto(
    val customers: List<CustomerDto>,
    val orders: List<OrderDto>
)

@Serializable
data class CustomerDto(val id: Int, val name: String, val tier: String)

@Serializable
data class OrderDto(val id: Int, val customerId: Int, val status: String, val totalUsd: Double)

/** Direct [Writer] adapter over [StringBuilder] for genuine streaming in Jackson and org.json. */
internal class StringBuilderWriter(private val sb: StringBuilder) : Writer() {
    override fun write(c: Int) {
        sb.append(Char(c and 0xFFFF))
    }

    override fun write(cbuf: CharArray, off: Int, len: Int) {
        sb.append(cbuf, off, len)
    }

    override fun write(str: String) {
        sb.append(str)
    }

    override fun write(str: String, off: Int, len: Int) {
        sb.append(str, off, off + len)
    }

    override fun append(csq: CharSequence?): Writer {
        sb.append(csq)
        return this
    }

    override fun append(csq: CharSequence?, start: Int, end: Int): Writer {
        sb.append(csq, start, end)
        return this
    }

    override fun append(c: Char): Writer {
        sb.append(c)
        return this
    }

    override fun flush() {}

    override fun close() {}
}

/**
 * Zero-allocation UTF-8-safe [OutputStream] adapter over [StringBuilder] for `kotlinx.serialization`
 * `encodeToStream`, with a tight ASCII fast path and full multi-byte / surrogate-pair decoding.
 */
internal class StringBuilderOutputStream(private val sb: StringBuilder) : OutputStream() {
    private var codePoint = 0
    private var remaining = 0

    override fun write(b: Int) {
        val u = b and 0xFF
        if (remaining == 0) {
            when {
                u < 0x80 -> sb.append(Char(u))
                (u and 0xE0) == 0xC0 -> {
                    codePoint = u and 0x1F
                    remaining = 1
                }
                (u and 0xF0) == 0xE0 -> {
                    codePoint = u and 0x0F
                    remaining = 2
                }
                (u and 0xF8) == 0xF0 -> {
                    codePoint = u and 0x07
                    remaining = 3
                }
                else -> sb.append('\uFFFD')
            }
        } else {
            if ((u and 0xC0) == 0x80) {
                codePoint = (codePoint shl 6) or (u and 0x3F)
                if (--remaining == 0) emitCodePoint(codePoint)
            } else {
                sb.append('\uFFFD')
                remaining = 0
                write(b)
            }
        }
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var i = off
        val end = off + len
        if (remaining == 0) {
            while (i < end) {
                val v = b[i].toInt()
                if (v < 0) break
                sb.append(Char(v))
                i++
            }
        }
        while (i < end) {
            write(b[i].toInt())
            i++
        }
    }

    private fun emitCodePoint(cp: Int) {
        if (cp <= 0xFFFF) {
            sb.append(Char(cp))
        } else {
            val adjusted = cp - 0x10000
            sb.append(Char(0xD800 + (adjusted ushr 10)))
            sb.append(Char(0xDC00 + (adjusted and 0x3FF)))
        }
    }
}

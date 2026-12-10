package jsonlite.benchmark

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.OutputStream
import java.io.Writer

interface BenchTarget {
    val name: String
    val supportsJsonliteOnly: Boolean get() = false

    // --- TINY (~170 B) ---
    fun parseTinyString(raw: String): Any
    fun parseTinyBytes(bytes: ByteArray): Any
    fun serializeTiny(): String
    fun serializeTinyBytes(): ByteArray
    fun tinyDeepCopyAndMerge(): Any? = null
    fun tinyDiff(): Int? = null

    // --- MEDIUM (~14 KB) ---
    fun parseMediumString(raw: String): Any
    fun parseMediumBytes(bytes: ByteArray): Any
    fun serializeMedium(): String
    fun serializeMediumBytes(): ByteArray

    // --- UTF-8 MULTILINGUAL + ESCAPES (~25 KB) ---
    fun parseUtf8String(raw: String): Any
    fun parseUtf8Bytes(bytes: ByteArray): Any
    fun serializeUtf8(): String
    fun serializeUtf8Bytes(): ByteArray

    // --- LARGE (2.3 MB + 20k orders) ---
    fun parseLargeString(raw: String): Any
    fun parseLargeBytes(bytes: ByteArray): Any
    fun serializeLarge(): String
    fun serializeLargeBytes(): ByteArray
    fun streamLargeToAppendable(sink: StringBuilder): Int
    fun fullScanAndAggregate(): Any
    fun nestedAndWildcardPaths(): Long
    fun quotedPathLoop(): Long
    fun typedScalarArraySum(): Long
    fun lazyJoinTop5(): String? = null
    fun exactModeReads(): Long = Long.MIN_VALUE
    fun exactDecimalSum(): Any? = null
    fun largeDeepCopyAndMerge(): Any? = null
    fun largeLcsDiff(): Int? = null

    // --- Startup verification helper (not timed) ---
    fun serializeParsed(parsed: Any): String
}

// =============================================================================
// DTO Models (1-to-1 with PayloadGenerator across all 4 profiles)
// =============================================================================

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class TinyWebhookDto(
    val id: Int,
    val event: String,
    val ok: Boolean,
    val statusCode: Int,
    val latencyMs: Int,
    val amount: Double,
    val currency: String,
    val region: String,
    val traceId: String
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class MediumApiResponseDto(
    val requestId: String,
    val page: Int,
    val pageSize: Int,
    val hasMore: Boolean,
    val filters: MediumFiltersDto,
    val items: List<MediumItemDto>
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class MediumFiltersDto(
    val inStockOnly: Boolean,
    val minRating: Double,
    val maxPrice: Double,
    val note: String?
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class MediumItemDto(
    val sku: String,
    val name: String,
    val category: String,
    val price: Double,
    val discount: Double?,
    val inStock: Boolean,
    val rating: Double,
    val inventory: MediumInventoryDto,
    val tags: List<String>,
    val specs: MediumSpecsDto
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class MediumInventoryDto(
    val warehouse: String,
    val available: Int,
    val reserved: Int
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class MediumSpecsDto(
    val weightGrams: Int,
    val warrantyMonths: Int,
    val certified: Boolean
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class Utf8MultilingualDto(
    val batchId: String,
    val generatedBy: String,
    val entries: List<Utf8EntryDto>
)

@Serializable
@JsonIgnoreProperties(ignoreUnknown = true)
data class Utf8EntryDto(
    val id: Int,
    val locale: String,
    val title: String,
    val address: String,
    val note: String?,
    val score: Double,
    val verified: Boolean,
    val labels: List<String>
)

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

// =============================================================================
// Streaming Adapters (Writer & UTF-8-safe OutputStream over StringBuilder)
// =============================================================================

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
